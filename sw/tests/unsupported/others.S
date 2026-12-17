# Everything that is not one of the 13 instructions must execute as a no-op: no register
# write, no memory write, no jump, just pc + 4. This covers the other RV32I instructions and
# near misses of the 13 (the right opcode with a wrong funct3 or funct7), all assembled by GCC.
# Unlike the files in sw/tests/, this one uses instructions and .insn lines the course
# assembler does not know, so CoreSim runs it with the model's unsupportedAsNop option.
#
# expect: x1 = 0x55
# expect: x2 = -3
# expect: x3 = 0
# expect: x4 = 0
# expect: x5 = 0
# expect: x6 = 0
# expect: x10 = 0
# expect: x11 = 0
# expect: x15 = 0
# expect: x20 = 0
# expect: x25 = 0
# expect: x26 = 0
# expect: x27 = 27
# expect: x28 = 0x55
# expect: x31 = 0
# expect: mem[0x10] = 0x55
# expect: mem[0x20] = 0
# expect: mem[0x24] = 0
# expect: mem[0x28] = 0
# expect: mem[0x2c] = 0

        addi  x1, x0, 0x55
        addi  x2, x0, -3
        sw    x1, 0x10(x0)      # so a load that runs by mistake changes its rd

# The other RV32I instructions
        lui   x3, 0x12345
        auipc x4, 0x1
        jalr  x5, 0(x0)         # would jump back to address 0
        beq   x1, x1, wrong
        blt   x2, x1, wrong
        bge   x1, x2, wrong
        bltu  x1, x2, wrong
        bgeu  x2, x1, wrong
        lb    x6, 0x10(x0)
        lh    x7, 0x10(x0)
        lbu   x8, 0x10(x0)
        lhu   x9, 0x10(x0)
        sb    x1, 0x20(x0)
        sh    x1, 0x24(x0)
        sltiu x10, x0, 1
        xori  x11, x1, -1
        slli  x12, x1, 4
        srli  x13, x2, 4
        srai  x14, x2, 1
        sll   x15, x1, x1
        sltu  x16, x1, x2
        xor   x17, x1, x2
        srl   x18, x2, x1
        sra   x19, x2, x1
        fence
        ecall

# Near misses: an opcode of the 13 with a funct3 or funct7 that none of them uses
        .insn r 0x33, 0, 0x01, x20, x1, x1      # add with funct7 0000001 (mul in RV32M)
        .insn r 0x33, 0, 0x40, x21, x1, x1      # add with funct7 1000000
        .insn r 0x33, 7, 0x20, x22, x1, x1      # and with the funct7 of sub
        .insn r 0x33, 6, 0x20, x23, x1, x1      # or with the funct7 of sub
        .insn r 0x33, 2, 0x20, x24, x2, x1      # slt with the funct7 of sub
        .insn i 0x03, 3, x25, 0x10(x0)          # lw with funct3 011
        .insn i 0x03, 6, x26, 0x10(x0)          # lw with funct3 110
        .insn s 0x23, 3, x1, 0x28(x0)           # sw with funct3 011
        .insn s 0x23, 4, x1, 0x2c(x0)           # sw with funct3 100
        .insn b 0x63, 2, x1, x2, wrong          # bne with funct3 010
        .insn b 0x63, 3, x1, x2, wrong          # bne with funct3 011
        .insn j 0x6b, x29, wrong                # jal with one opcode bit wrong
        .word 0x00000000                        # all zeros
        .word 0xffffffff                        # all ones

# The 13 still work afterwards
        addi  x27, x0, 27
        lw    x28, 0x10(x0)
        .word 0x00100073

wrong:  addi  x31, x0, 99
        .word 0x00100073
