# bne: taken and not taken, forward and backward, and operands that differ only in their
# upper bits. A wrong decision ends up at "wrong", which sets x31 = 99.
#
# expect: x3 = 3
# expect: x4 = 4
# expect: x7 = 7
# expect: x8 = 0
# expect: x9 = 30
# expect: x10 = 0xfffff800
# expect: x11 = 0x00000800
# expect: x12 = 12
# expect: x31 = 0

        addi x1, x0, 1
        addi x2, x0, 2
        bne  x1, x2, fwd        # 1 != 2: taken, forward
        addi x31, x0, 1         # skipped
fwd:    addi x3, x0, 3
        bne  x1, x1, wrong      # equal: not taken
        addi x4, x0, 4
        bne  x0, x0, wrong      # equal: not taken
        addi x5, x0, -1
        addi x6, x0, -1
        bne  x5, x6, wrong      # both 0xffffffff: not taken
        addi x7, x0, 7

# Backward: count x8 down from 3 and add 10 to x9 each time
        addi x8, x0, 3
back:   addi x9, x9, 10
        addi x8, x8, -1
        bne  x8, x0, back       # taken backward twice, then falls through

# 0xfffff800 and 0x00000800 have the same lowest 12 bits
        addi x10, x0, -2048     # 0xfffff800
        addi x11, x0, 2047
        addi x11, x11, 1        # 0x00000800
        bne  x10, x11, upper    # taken
        addi x31, x0, 2         # skipped
upper:  addi x12, x0, 12
        .word 0x00100073

wrong:  addi x31, x0, 99
        .word 0x00100073
