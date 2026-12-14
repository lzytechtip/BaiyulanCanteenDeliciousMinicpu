# Loads build/FibTop.bit into the EGo1 FPGA over the USB-JTAG port (lost at power-off).
#   vivado -mode batch -source hw/vivado/fibcalculator/program.tcl

set here [file dirname [file normalize [info script]]]
set bit  [file join $here build FibTop.bit]

open_hw_manager
connect_hw_server
open_hw_target
set dev [lindex [get_hw_devices xc7a35t*] 0]
current_hw_device $dev
set_property PROGRAM.FILE $bit $dev
program_hw_devices $dev
close_hw_manager
puts "Programmed $bit"
