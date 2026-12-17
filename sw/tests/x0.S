# x0 always reads as 0, and every write to it is ignored: from the ALU, from lw and the
# return address of jal. Each read of x0 below would show a value that got in by mistake.
#
# expect: x0 = 0
# expect: x1 = 123
# expect: x2 = 0
# expect: x3 = 0
# expect: x4 = 123
# expect: x5 = 1
# expect: x6 = 0
# expect: x7 = 0
# expect: mem[0x40] = 123
# expect: mem[0x44] = 0

        addi x1, x0, 123
        sw   x1, 0x40(x0)       # mem[0x40] = 123
        sw   x1, 0x44(x0)       # mem[0x44] = 123, overwritten with x0 below
        addi x0, x0, 5          # ignored
        add  x0, x1, x1         # ignored
        ori  x0, x1, -1         # ignored
        lw   x0, 0x40(x0)       # the load happens, but x0 stays 0
        jal  x0, next           # jumps; the return address is thrown away
next:   add  x2, x0, x0         # 0 + 0
        addi x3, x0, 0          # 0
        sub  x4, x1, x0         # 123 - 0
        slt  x5, x0, x1         # 0 < 123: 1
        or   x6, x0, x0         # 0
        lw   x7, 0(x0)          # mem[0x0] was never written: 0
        sw   x0, 0x44(x0)       # stores 0
        .word 0x00100073
