# Unified layout, program a: the boot ROM jumps here, to the start of the RAM; this shows fixed
# values and halts. Proves that the core runs from the RAM: the display shows the address of the
# first instruction.
#
#   display   <- 00010000, the address of _start
#   LEDs      <- 0x5555, stored to a .bss variable and loaded back on the way
#
# Peripheral addresses (README, "地址表"): -2048(x0) = 0xFFFF_F800 LED register,
# -2040(x0) = 0xFFFF_F808 display register.

# expect: x1 = 0x00010000
# expect: x2 = 0x5555
# expect: x4 = 0x5555
# expect: led = 0x5555
# expect: seg = 0x00010000

        .text
        .globl _start
_start:
        auipc x1, 0                 # x1 = the address of this instruction
        sw    x1, -2040(x0)         # display shows it

        lui   x2, 0x5               # x2 = 0x5000
        addi  x2, x2, 0x555         # x2 = 0x5555
        lui   x3, %hi(saved)
        sw    x2, %lo(saved)(x3)    # saved = x2
        lw    x4, %lo(saved)(x3)    # x4 = saved
        sw    x4, -2048(x0)         # LEDs show 0x5555

        .word 0x00100073            # halt

        .bss
saved:  .space 4
