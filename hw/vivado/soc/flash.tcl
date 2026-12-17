# Writes build/BoardTop.bin into the EGo1's SPI flash, so the FPGA loads the design by itself at
# every power-up (program.tcl only loads the FPGA, which forgets it at power-off).
#   vivado -mode batch -source hw/vivado/soc/flash.tcl
#
# The flash is a Micron N25Q32 (32 Mbit) on the 3.3 V configuration bank (EGo1 user manual,
# section 5). BoardTop.bin comes from build.tcl, written for a one-bit-wide SPI interface (SPIx1).
#
# Vivado cannot write the flash directly over JTAG: it first loads a small helper design into the
# FPGA that passes the data on to the flash, then erases, writes and verifies the flash, and at the
# end restarts the FPGA so it boots from the flash right away.

set here [file dirname [file normalize [info script]]]
set bin  [file join $here build BoardTop.bin]
set part n25q32-3.3v-spi-x1_x2_x4

if {![file exists $bin]} {
    error "$bin not found: run build.tcl first"
}

open_hw_manager
connect_hw_server
open_hw_target
set dev [lindex [get_hw_devices xc7a35t*] 0]
current_hw_device $dev
refresh_hw_device -update_hw_probes false $dev

set flashPart [lindex [get_cfgmem_parts $part] 0]
if {$flashPart eq ""} {
    error "Vivado does not know the flash part $part"
}
create_hw_cfgmem -hw_device $dev $flashPart
set mem [get_property PROGRAM.HW_CFGMEM $dev]
set_property PROGRAM.ADDRESS_RANGE  {use_file} $mem
set_property PROGRAM.FILES          [list $bin] $mem
set_property PROGRAM.PRM_FILE       {} $mem
set_property PROGRAM.UNUSED_PIN_TERMINATION {pull-none} $mem
set_property PROGRAM.BLANK_CHECK    0 $mem
set_property PROGRAM.ERASE          1 $mem
set_property PROGRAM.CFG_PROGRAM    1 $mem
set_property PROGRAM.VERIFY         1 $mem
set_property PROGRAM.CHECKSUM       0 $mem

# Load the helper design, then write the flash through it.
create_hw_bitstream -hw_device $dev [get_property PROGRAM.HW_CFGMEM_BITFILE $dev]
program_hw_devices $dev
refresh_hw_device $dev
program_hw_cfgmem -hw_cfgmem $mem

# Restart the FPGA: it now configures itself from the flash, as it will at every power-up.
boot_hw_device $dev
close_hw_manager
puts "Wrote $bin to the $part flash"
