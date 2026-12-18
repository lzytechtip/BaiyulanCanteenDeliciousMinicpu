# Unified layout, program b: loads constants from .rodata and reads and writes initialized
# variables in .data, which the harvard layout cannot do. The results go to the display and LEDs.
#
#   1. Adds up the 8 words of `digits` (.rodata): 0x12345678 -> display.
#   2. counter (.data, starts at 0x1230) += 4, stored and loaded back: 0x1234 -> LEDs.
#   3. Byte and halfword access: lbu from .rodata, sb and sh into a .data word, lh sign-extends.

# expect: x10 = 0x12345678
# expect: x11 = 0x1234
# expect: x12 = 0x000000c3
# expect: x13 = 0xbeefc344
# expect: x14 = 0xffffbeef
# expect: led = 0x1234
# expect: seg = 0x12345678

        .text
        .globl _start
_start:
        # 1. Sum of the table.
        lui   x5, %hi(digits)
        addi  x5, x5, %lo(digits)   # x5 = &digits[0]
        addi  x6, x5, 32            # x6 = one past the last entry
        addi  x10, x0, 0
sum:    lw    x7, 0(x5)
        add   x10, x10, x7
        addi  x5, x5, 4
        bne   x5, x6, sum
        sw    x10, -2040(x0)        # display shows 12345678

        # 2. A .data variable keeps its initial value until written.
        lui   x5, %hi(counter)
        lw    x11, %lo(counter)(x5) # x11 = 0x1230
        addi  x11, x11, 4
        sw    x11, %lo(counter)(x5)
        lw    x11, %lo(counter)(x5) # x11 = 0x1234, read back from the RAM
        sw    x11, -2048(x0)        # LEDs show 0x1234

        # 3. Bytes and halfwords. word starts at 0x11223344.
        lui   x5, %hi(bytes+2)
        lbu   x12, %lo(bytes+2)(x5) # x12 = 0xc3, zero-extended
        lui   x6, %hi(word)
        addi  x6, x6, %lo(word)     # x6 = &word
        sb    x12, 1(x6)            # word = 0x1122c344
        lui   x7, 0xc
        addi  x7, x7, -0x111        # x7 = 0xbeef
        sh    x7, 2(x6)             # word = 0xbeefc344
        lw    x13, 0(x6)            # x13 = 0xbeefc344
        lh    x14, 2(x6)            # x14 = 0xffffbeef, sign-extended

        .word 0x00100073            # halt

        .section .rodata
        .p2align 2
digits: .word 0x10000000, 0x02000000, 0x00300000, 0x00040000
        .word 0x00005000, 0x00000600, 0x00000070, 0x00000008
bytes:  .byte 0xa5, 0x5a, 0xc3, 0x3c

        .data
        .p2align 2
counter: .word 0x00001230
word:   .word 0x11223344
