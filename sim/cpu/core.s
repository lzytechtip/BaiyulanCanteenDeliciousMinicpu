addi x0, x0, 99
addi x31, x0, -2048
addi x1, x0, 2047
add x2, x31, x1
sub x3, x0, x2
and x4, x31, x1
or x5, x31, x1
slt x6, x31, x1
slti x7, x2, -1
andi x8, x2, -2048
ori x9, x1, -2048
addi x10, x0, 64
sw x31, -4(x10)
lw x11, -4(x10)
addi x12, x0, 3
loop: sub x12, x12, x3
bne x12, x0, loop
jal x13, forward
back: jal x0, done
forward: jal x14, back
done: sw x0, 0(x0)
sw x1, 4(x0)
sw x2, 8(x0)
sw x3, 12(x0)
sw x4, 16(x0)
sw x5, 20(x0)
sw x6, 24(x0)
sw x7, 28(x0)
sw x8, 32(x0)
sw x9, 36(x0)
sw x10, 40(x0)
sw x11, 44(x0)
sw x12, 48(x0)
sw x13, 52(x0)
sw x14, 56(x0)
.word 0x00100073
