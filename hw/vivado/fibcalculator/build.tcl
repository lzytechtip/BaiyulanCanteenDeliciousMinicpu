# Builds FibTop for the EGo1 board in Vivado non-project mode.
#
# First generate the Verilog:  sbt "fibcalculator/runMain fibcalculator.FibTopVerilog"
# Then, from any directory:     vivado -mode batch -source hw/vivado/fibcalculator/build.tcl
#
# Output in hw/vivado/fibcalculator/build/: FibTop.bit (JTAG), FibTop.bin (SPI flash),
# and the utilization and timing reports.

set here [file dirname [file normalize [info script]]]
set root [file normalize [file join $here .. .. ..]]
set out  [file join $here build]
set part xc7a35tcsg324-1
file mkdir $out

read_verilog [file join $root hw gen fibcalculator FibTop.v]
read_xdc     [file join $here FibTop.xdc]

synth_design -top FibTop -part $part
write_checkpoint -force [file join $out post_synth.dcp]
report_utilization -file [file join $out post_synth_util.rpt]

opt_design
place_design
route_design
write_checkpoint -force [file join $out post_route.dcp]
report_utilization     -file [file join $out util.rpt]
report_timing_summary  -file [file join $out timing.rpt]

set wns [get_property SLACK [get_timing_paths -max_paths 1 -nworst 1 -setup]]
puts "Worst negative slack (setup): $wns ns"
if {$wns < 0} {
    error "Timing not met: WNS = $wns ns. See [file join $out timing.rpt]"
}

write_bitstream -force [file join $out FibTop.bit]
write_cfgmem -force -format bin -interface SPIx1 \
    -loadbit "up 0x0 [file join $out FibTop.bit]" [file join $out FibTop.bin]

puts "Done: [file join $out FibTop.bit]"
