# add, sub, addi: the extremes of the 12-bit immediate (2047 and -2048, sign-extended),
# negative hex immediates, and 32-bit wrap-around (overflow) of add and sub.
#
# expect: x1 = 2047
# expect: x2 = -2048
# expect: x3 = -256
# expect: x4 = -1
# expect: x5 = 4095
# expect: x6 = -4095
# expect: x7 = 1791
# expect: x8 = 0x80000000
# expect: x9 = 0x7fffffff
# expect: x10 = 0x80000000
# expect: x11 = 0
# expect: x12 = 0xffffffff
# expect: x13 = 0
# expect: x14 = 0x80000000
# expect: x15 = 0
# expect: x16 = 1

        addi x1, x0, 2047       # largest immediate: 0x000007ff
        addi x2, x0, -2048      # smallest immediate: sign-extended to 0xfffff800
        addi x3, x0, -0x100     # negative hex immediate: -256
        add  x4, x1, x2         # 2047 + (-2048) = -1
        sub  x5, x1, x2         # 2047 - (-2048) = 4095
        sub  x6, x2, x1         # -2048 - 2047 = -4095
        addi x7, x3, 0x7ff      # -256 + 2047 = 1791

# x8 = 1 doubled 31 times = 0x80000000 (x15 counts the rounds down to 0)
        addi x8, x0, 1
        addi x15, x0, 31
double: add  x8, x8, x8
        addi x15, x15, -1
        bne  x15, x0, double

        addi x9, x8, -1         # 0x80000000 - 1 = 0x7fffffff, the largest positive number
        addi x10, x9, 1         # 0x7fffffff + 1 overflows to 0x80000000
        add  x11, x8, x8        # 0x80000000 + 0x80000000 = 2^32, wraps to 0
        addi x16, x0, 1
        sub  x12, x0, x16       # 0 - 1 wraps to 0xffffffff
        add  x13, x12, x16      # 0xffffffff + 1 wraps to 0
        sub  x14, x0, x8        # 0 - 0x80000000 = 0x80000000 (has no positive counterpart)
        .word 0x00100073
