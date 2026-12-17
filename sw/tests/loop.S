# Two small programs with counting loops:
#   1. sum = 1 + 2 + ... + 10, stored at mem[0x100]
#   2. the Fibonacci numbers fib(0) .. fib(11) stored at mem[0x200], mem[0x204], ...
#
# expect: x10 = 55
# expect: x11 = 11
# expect: mem[0x100] = 55
# expect: mem[0x200] = 0
# expect: mem[0x204] = 1
# expect: mem[0x208] = 1
# expect: mem[0x20c] = 2
# expect: mem[0x210] = 3
# expect: mem[0x214] = 5
# expect: mem[0x218] = 8
# expect: mem[0x21c] = 13
# expect: mem[0x220] = 21
# expect: mem[0x224] = 34
# expect: mem[0x228] = 55
# expect: mem[0x22c] = 89
# expect: mem[0x230] = 0
# expect: x1 = 144
# expect: x2 = 233
# expect: x3 = 0x230

# 1. sum of 1..10
        addi x10, x0, 0         # sum
        addi x11, x0, 1         # i
        addi x12, x0, 11        # stop when i reaches 11
sum:    add  x10, x10, x11      # sum = sum + i
        addi x11, x11, 1        # i = i + 1
        bne  x11, x12, sum
        sw   x10, 0x100(x0)

# 2. Fibonacci: x1 = fib(k), x2 = fib(k + 1), x3 points to where fib(k) goes
        addi x1, x0, 0
        addi x2, x0, 1
        addi x3, x0, 0x200
        addi x4, x0, 0x230      # stop after 12 words (0x200 + 12 * 4)
fib:    sw   x1, 0(x3)
        add  x5, x1, x2         # fib(k + 2)
        addi x1, x2, 0          # move one step on: x1 = fib(k + 1)
        addi x2, x5, 0          #                   x2 = fib(k + 2)
        addi x3, x3, 4
        bne  x3, x4, fib
        .word 0x00100073
