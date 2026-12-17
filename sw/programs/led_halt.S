# Shows fixed values on the LEDs and the display, then halts. Used to test the halt logic:
# after the halt word the CPU is frozen and the outputs keep these values.
#
#   LEDs led[15:0]    <- 0x5555 (every other LED on)
#   7-segment display <- FFFFAAAA (stored to the data memory and loaded back on the way)
#
# Peripheral addresses (README, "地址表"): -2048(x0) = 0xFFFF_F800 LED register,
# -2040(x0) = 0xFFFF_F808 display register.

        addi x1, x0, 0x555          # x1 = 0x0555
        add  x1, x1, x1             # x1 = 0x0AAA   (x + x shifts left by one bit)
        add  x1, x1, x1             # x1 = 0x1554
        add  x1, x1, x1             # x1 = 0x2AA8
        add  x1, x1, x1             # x1 = 0x5550
        ori  x1, x1, 0x5            # x1 = 0x5555
        sw   x1, -2048(x0)          # LEDs show 0x5555

        addi x2, x0, -1             # x2 = 0xFFFFFFFF
        sub  x2, x2, x1             # x2 = 0xFFFFFFFF - 0x5555 = 0xFFFFAAAA
        sw   x2, 256(x0)            # data memory word at 0x100 = x2
        lw   x3, 256(x0)            # x3 = that word again
        sw   x3, -2040(x0)          # display shows FFFFAAAA

        .word 0x00100073            # halt: the SoC stops the CPU when this word commits
