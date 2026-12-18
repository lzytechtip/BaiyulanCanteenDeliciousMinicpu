# Boot code of the unified memory layout: the boot ROM at address 0, where the core starts after
# reset. For now it only jumps to the program image at the start of the RAM (0x0001_0000).
# A bootloader that loads programs over the UART will live here later.
#
# jal reaches +-1 MiB around the PC, so one jal gets from address 0 to the RAM.
# _ram_start comes from sw/link-boot.ld.

        .section .text.start
        .globl _start
_start:
        jal  x0, _ram_start
