# lw and sw: positive and negative offsets, a base register other than x0, loading back
# what was stored, overwriting a word, and both ends of DMEM (0x000 and 0xffc).
#
# expect: x1 = 0x100
# expect: x5 = 0xffffffff
# expect: x6 = 0x123
# expect: x7 = 0xfffff800
# expect: x8 = 0x123
# expect: x10 = 0x800
# expect: x11 = 0x123
# expect: x12 = 0xfffff800
# expect: x13 = 0x123
# expect: x14 = 0
# expect: x15 = 0
# expect: mem[0x000] = 0x123
# expect: mem[0x0fc] = 0xfffff800
# expect: mem[0x100] = 0x123
# expect: mem[0x104] = 0x123
# expect: mem[0x108] = 0xfffff800
# expect: mem[0xffc] = 0xfffff800

        addi x1, x0, 0x100      # base address 0x100
        addi x2, x0, -1         # 0xffffffff
        addi x3, x0, 0x123
        addi x4, x0, -2048      # 0xfffff800
        sw   x2, 0(x1)          # mem[0x100] = 0xffffffff
        sw   x3, 4(x1)          # mem[0x104] = 0x123
        sw   x4, -4(x1)         # mem[0x0fc] = 0xfffff800 (negative offset)
        lw   x5, 0(x1)          # 0xffffffff
        lw   x6, 4(x1)          # 0x123
        lw   x7, -4(x1)         # 0xfffff800
        lw   x8, 0x104(x0)      # the same word as 4(x1): 0x123
        sw   x7, 8(x1)          # mem[0x108] = 0xfffff800 (stores a loaded value)

# The two ends of DMEM, from base 0x800 with the extreme offsets -2048 and 2044
        addi x10, x0, 0x400
        add  x10, x10, x10      # 0x800
        sw   x3, -2048(x10)     # mem[0x000] = 0x123
        sw   x4, 2044(x10)      # mem[0xffc] = 0xfffff800
        lw   x11, 0(x0)         # 0x123
        lw   x12, 0x7fc(x10)    # mem[0xffc]: 0xfffff800
        lw   x15, -0x4(x10)     # mem[0x7fc] was never written: 0

        sw   x6, 0(x1)          # overwrite mem[0x100] with 0x123
        lw   x13, 0(x1)         # 0x123
        lw   x14, 0x200(x0)     # never written: 0
        .word 0x00100073
