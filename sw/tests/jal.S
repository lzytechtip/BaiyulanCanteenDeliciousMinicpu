# jal: rd gets the address of the next instruction (pc + 4), forward and backward jumps,
# a jump to the very next instruction, and rd = x0 (jump without saving a return address).
# The addresses in the comments are the byte addresses of the instructions.
#
# expect: x1 = 0x04
# expect: x2 = 0x20
# expect: x3 = 3
# expect: x4 = 0x10
# expect: x5 = 5
# expect: x6 = 0x30
# expect: x31 = 0

        jal  x1, fwd            # 0x00: x1 = 0x04, forward
        addi x31, x0, 1         # 0x04: skipped
back:   addi x3, x0, 3          # 0x08: reached by the backward jump
        jal  x4, end            # 0x0c: x4 = 0x10
        addi x31, x0, 3         # 0x10: skipped
fwd:    jal  x0, f2             # 0x14: rd = x0, no return address saved
        addi x31, x0, 2         # 0x18: skipped
f2:     jal  x2, back           # 0x1c: x2 = 0x20, backward
        addi x31, x0, 4         # 0x20: skipped
end:    addi x5, x0, 5          # 0x24
        addi x6, x0, 6          # 0x28
        jal  x6, last           # 0x2c: jumps to the next instruction, x6 = 0x30 replaces 6
last:   .word 0x00100073        # 0x30
