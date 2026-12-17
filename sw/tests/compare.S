# slt, slti: signed comparison, with negative numbers, equal operands, and the most
# negative and most positive 32-bit numbers. An unsigned comparison, or one that only looks
# at the sign of rs1 - rs2 (which can overflow), gets some of these wrong.
#
# expect: x1 = -1
# expect: x2 = 1
# expect: x3 = 1
# expect: x4 = 0
# expect: x5 = 0
# expect: x6 = 1
# expect: x7 = 0
# expect: x8 = 0
# expect: x9 = 1
# expect: x10 = 0
# expect: x11 = -2048
# expect: x12 = 0
# expect: x13 = 1
# expect: x14 = 1
# expect: x15 = 1
# expect: x16 = 0
# expect: x17 = 1
# expect: x18 = 0
# expect: x19 = 0
# expect: x20 = 0x80000000
# expect: x21 = 0x7fffffff
# expect: x22 = 0

        addi x1, x0, -1         # 0xffffffff: -1 signed, the largest number unsigned
        addi x2, x0, 1
        slt  x3, x1, x2         # -1 < 1: 1 (an unsigned compare gives 0)
        slt  x4, x2, x1         # 1 < -1: 0
        slt  x5, x1, x1         # equal: 0
        slti x6, x1, 0          # -1 < 0: 1
        slti x7, x2, -1         # 1 < -1: 0
        slti x8, x0, 0          # 0 < 0: 0
        slti x9, x0, 1          # 0 < 1: 1
        slti x10, x2, -2048     # 1 < -2048: 0
        addi x11, x0, -2048
        slti x12, x11, -2048    # equal: 0
        slti x13, x11, 2047     # -2048 < 2047: 1
        slti x14, x11, -2047    # -2048 < -2047: 1

# x20 = 0x80000000 (most negative), x21 = 0x7fffffff (most positive)
        addi x20, x0, 1
        addi x22, x0, 31
dbl:    add  x20, x20, x20
        addi x22, x22, -1
        bne  x22, x0, dbl
        addi x21, x20, -1

        slt  x15, x20, x21      # most negative < most positive: 1 (x20 - x21 overflows to +1)
        slt  x16, x21, x20      # 0
        slt  x17, x20, x2       # 0x80000000 < 1: 1 (x20 - 1 overflows to 0x7fffffff)
        slti x18, x21, -1       # 0x7fffffff < -1: 0 (x21 + 1 overflows to 0x80000000)
        slt  x19, x20, x20      # equal: 0
        .word 0x00100073
