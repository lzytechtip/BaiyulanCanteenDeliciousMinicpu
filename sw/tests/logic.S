# and, or, andi, ori. An I-type immediate is sign-extended before the operation,
# so a negative immediate has all of its upper 20 bits set.
#
# expect: x1 = 0x000005a5
# expect: x2 = 0xfffffa5a
# expect: x3 = 0
# expect: x4 = 0xffffffff
# expect: x5 = 0xfffffa5a
# expect: x6 = 0x0000025a
# expect: x7 = 0xfffff800
# expect: x8 = 0xfffffda5
# expect: x9 = 0x000007ff
# expect: x10 = 0x000005a5
# expect: x11 = 0x000005a5
# expect: x12 = 0
# expect: x13 = 0x000000a0
# expect: x14 = 0xfffff8a0

        addi x1, x0, 0x5a5      # 0x000005a5
        addi x2, x0, -0x5a6     # 0xfffffa5a, the bitwise complement of x1
        and  x3, x1, x2         # no bit is set in both: 0
        or   x4, x1, x2         # every bit is set in one of them: 0xffffffff
        andi x5, x2, -1         # -1 extends to 0xffffffff: x5 = x2
        andi x6, x2, 0x7ff      # 0xfffffa5a & 0x000007ff = 0x0000025a
        andi x7, x4, -2048      # 0xffffffff & 0xfffff800 = 0xfffff800
        ori  x8, x1, -2048      # 0x000005a5 | 0xfffff800 = 0xfffffda5
        ori  x9, x0, 2047       # 0x000007ff
        ori  x10, x1, 0         # unchanged: 0x000005a5
        and  x11, x4, x1        # 0xffffffff & 0x000005a5 = 0x000005a5
        or   x12, x0, x0        # 0
        andi x13, x1, 0x0f0     # 0x5a5 & 0x0f0 = 0x0a0
        ori  x14, x13, -0x800   # 0x000000a0 | 0xfffff800 = 0xfffff8a0
        .word 0x00100073
