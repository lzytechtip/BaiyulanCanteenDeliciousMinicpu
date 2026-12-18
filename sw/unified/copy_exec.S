# Unified layout, program c: stores instructions into the RAM with sw, then jumps there and runs
# them. This is what a bootloader does with a program it receives.
#
#   1. Copies `payload` (instructions assembled into .rodata) word by word into `buffer` (.bss),
#      then calls buffer: x10 = 1, x11 = 0xc0de5000.
#   2. Rewrites the first instruction of buffer, which already ran in step 1, with `patch`. The
#      store is directly followed by the call, the tightest case for a pipelined core: the new
#      instruction must run, not the old one. x10 = 2, x11 = 0xbeef0000.
#
# RISC-V asks for fence.i between writing instructions and running them; the core executes it as
# a no-op (README, "程序和链接脚本"), so step 2 leaves it out on purpose.

# expect: x10 = 2
# expect: x11 = 0xbeef0000
# expect: x15 = 0xc0de5000
# expect: led = 2
# expect: seg = 0xbeef0000

        .text
        .globl _start
_start:
        addi  x10, x0, 0            # calls so far

        # 1. Copy the payload, then call it.
        lui   x5, %hi(payload)
        addi  x5, x5, %lo(payload)  # x5 = source
        lui   x6, %hi(payload_end)
        addi  x6, x6, %lo(payload_end)
        lui   x7, %hi(buffer)
        addi  x7, x7, %lo(buffer)   # x7 = &buffer
        addi  x8, x7, 0             # x8 = destination
copy:   lw    x9, 0(x5)
        sw    x9, 0(x8)
        addi  x5, x5, 4
        addi  x8, x8, 4
        bne   x5, x6, copy
        fence.i
        jalr  x1, 0(x7)             # x10 = 1, x11 = 0xc0de5000
        addi  x15, x11, 0           # keep the first result

        # 2. Patch the first instruction and call again right after the store.
        lui   x5, %hi(patch)
        lw    x9, %lo(patch)(x5)
        sw    x9, 0(x7)
        jalr  x1, 0(x7)             # x10 = 2, x11 = 0xbeef0000

        sw    x11, -2040(x0)        # display shows BEEF0000
        sw    x10, -2048(x0)        # LEDs show 2
        .word 0x00100073            # halt

        # Instructions kept as data: they only run once copied to buffer.
        .section .rodata
        .p2align 2
payload:
        lui   x11, 0xc0de5          # x11 = 0xc0de5000
        addi  x10, x10, 1           # one more call
        jalr  x0, 0(x1)             # return
payload_end:
patch:
        lui   x11, 0xbeef0          # x11 = 0xbeef0000

        .bss
        .p2align 2
buffer: .space 16
