# Builds BoardTop (the miniCPU SoC) for the EGo1 board in Vivado non-project mode.
#
# First generate the Verilog, with the program to run built into it:
#   sbt "soc/runMain soc.BoardTopVerilog"               sw/programs/fib.S on the default core (rv32i)
#   sbt "soc/runMain soc.BoardTopVerilog tests/alu"     or any other program
#   sbt "soc/runMain soc.BoardTopVerilog single"        or another core: single, pipeline, rv32i
# Then, from any directory:
#   vivado -mode batch -source hw/vivado/soc/build.tcl
#
# Output in hw/vivado/soc/build/: BoardTop.bit (JTAG, program.tcl), BoardTop.bin (SPI flash, flash.tcl),
# and the utilization, clock and timing reports.

set here [file dirname [file normalize [info script]]]
set root [file normalize [file join $here .. .. ..]]
set out  [file join $here build]
set part xc7a35tcsg324-1
set top  [file join $root hw gen soc BoardTop.v]
file mkdir $out

# The program and the zeroed data memory are written into BoardTop.v itself (inlineRom in
# hw/spinal/soc/Config.scala). A $readmem call would need extra files this script does not read.
set f [open $top r]
set verilog [read $f]
close $f
if {[string first {$readmem} $verilog] >= 0} {
    error "$top loads memory contents from separate files (\$readmem); regenerate it with soc.BoardTopVerilog"
}

read_verilog $top
read_xdc     [file join $here BoardTop.xdc]

synth_design -top BoardTop -part $part
write_checkpoint -force [file join $out post_synth.dcp]
report_utilization -file [file join $out post_synth_util.rpt]

opt_design
place_design
route_design
write_checkpoint -force [file join $out post_route.dcp]
report_utilization     -file [file join $out util.rpt]
report_clocks          -file [file join $out clocks.rpt]
report_timing_summary  -file [file join $out timing.rpt]

set wns [get_property SLACK [get_timing_paths -max_paths 1 -nworst 1 -setup]]
puts "Worst negative slack (setup): $wns ns"
if {$wns < 0} {
    error "Timing not met: WNS = $wns ns. See [file join $out timing.rpt]"
}

write_bitstream -force [file join $out BoardTop.bit]
write_cfgmem -force -format bin -interface SPIx1 \
    -loadbit "up 0x0 [file join $out BoardTop.bit]" [file join $out BoardTop.bin]

puts "Done: [file join $out BoardTop.bit]"
