# Fibonacci calculator for the miniCPU on the EGo1 board.
#
#   switches sw[7:0]  -> n (0..255)
#   LEDs led[15:0]    <- n
#   7-segment display <- fib(n) mod 2^32, in hex (fib(0) = 0, fib(1) = 1, fib(47) = B11924E1)
#
# The program never stops: it reads the switches, computes fib(n), shows it, and starts over.
# So when a switch moves, the display follows right away. (It has no halt word on purpose.)
#
# Only the 13 base instructions are used. There is no lui, so the peripherals sit at the top of
# the address space, where x0 plus a negative 12-bit offset reaches them (README, "地址表"):
#   -2048(x0) = 0xFFFF_F800  LED register: the low 16 bits light led[15:0]
#   -2044(x0) = 0xFFFF_F804  switches: sw[7:0] in the low 8 bits, the other bits read as 0
#   -2040(x0) = 0xFFFF_F808  display register: shown as 8 hex digits
#
# Registers:
#   x1  n, read from the switches
#   x2  a = fib(i)
#   x3  b = fib(i + 1)
#   x4  i, counts from 0 up to n
#   x5  t, temporary for a + b
#
# Additions wrap around at 32 bits, which is exactly "mod 2^32".

start:  lw   x1, -2044(x0)          # n = switches
        sw   x1, -2048(x0)          # LEDs show n
        addi x2, x0, 0              # a = fib(0) = 0
        addi x3, x0, 1              # b = fib(1) = 1
        addi x4, x0, 0              # i = 0
        jal  x0, check              # jump to the loop test first, so that n = 0 does no step

        # One step: (a, b) = (fib(i), fib(i+1)) becomes (fib(i+1), fib(i+2)).
step:   add  x5, x2, x3             # t = a + b = fib(i + 2)
        addi x2, x3, 0              # a = b     = fib(i + 1)
        addi x3, x5, 0              # b = t     = fib(i + 2)
        addi x4, x4, 1              # i = i + 1
check:  bne  x4, x1, step           # while i != n, take another step

        # Here i == n, so a = fib(n).
        sw   x2, -2040(x0)          # display shows fib(n)
        jal  x0, start              # read the switches again (jal with rd = x0 is a plain jump)
