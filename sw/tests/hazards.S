# MEM must beat WB on x1. Both operands of add need the same bypass.
# expect: x1 = 7
# expect: x2 = 14
# expect: x3 = 14
# expect: x4 = 21
# expect: x5 = 21
# expect: x6 = 44
# expect: x7 = 51
# expect: x31 = 0
# expect: mem[0] = 14
# expect: mem[4] = 21
# expect: mem[8] = 0

        addi x1, x0, 3
        addi x1, x1, 4
        add  x2, x1, x1
        sw   x2, 0(x0)
        lw   x3, 0(x0)
        add  x4, x3, x1
        sw   x4, 4(x0)
        lw   x5, 4(x0)
        bne  x5, x0, taken
        sw   x5, 8(x0)
taken:  jal  x6, target
        addi x31, x0, 1
        sw   x6, 8(x0)
target: add  x7, x6, x1
        lw   x0, 4(x0)
        addi x0, x0, 1
        .word 0x00100073
        sw   x1, 8(x0)
        .word 0x00100073
