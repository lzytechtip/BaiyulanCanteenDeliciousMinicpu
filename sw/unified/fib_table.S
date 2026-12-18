# Unified layout, the default board program: reads n from the switches, shows n on the LEDs and
# fib(n) mod 2^32 on the display, forever (same behaviour as sw/programs/fib.S).
#
# It computes nothing at run time: fib(0..255) is a constant table in .rodata, which the
# assembler fills in. Looking it up needs lw on the program image, which only the unified layout
# allows.
#
# Peripheral addresses (README, "地址表"): -2048(x0) = 0xFFFF_F800 LED register,
# -2044(x0) = 0xFFFF_F804 switches, -2040(x0) = 0xFFFF_F808 display register.

        .text
        .globl _start
_start:
        lui   x5, %hi(fib_table)
        addi  x5, x5, %lo(fib_table) # x5 = &fib_table[0]
loop:   lw    x1, -2044(x0)         # x1 = n, from the switches
        sw    x1, -2048(x0)         # LEDs show n
        slli  x2, x1, 2
        add   x2, x2, x5            # x2 = &fib_table[n]
        lw    x3, 0(x2)
        sw    x3, -2040(x0)         # display shows fib(n)
        jal   x0, loop

        .section .rodata
        .p2align 2
fib_table:                          # fib(0), fib(1), ..., fib(255), each mod 2^32
        .set  fib_a, 0
        .set  fib_b, 1
        .rept 256
        .word fib_a
        .set  fib_next, (fib_a + fib_b) & 0xffffffff
        .set  fib_a, fib_b
        .set  fib_b, fib_next
        .endr
