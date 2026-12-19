# Startup code for C programs (sw/c/) in the unified memory layout, linked by sw/link-unified.ld.
#
# The boot ROM jumps to the start of the RAM, where _start is. The program image is already in
# place (.text, .rodata, .data and .tdata are loaded where they are linked), so all that is left:
#   1. the stack pointer: the stack grows down from the end of the RAM;
#   2. tp: the thread pointer, at the TLS block (picolibc keeps errno there);
#   3. .tbss and .bss to zero. They are zero after a fresh load anyway, but not if the program is
#      started again without reloading it;
#   4. main().
# When main returns, or the program calls exit(), the core stops at the halt word with main's
# return value (exit's status) in a0 (x10): simulations check it with "// expect: x10 = ...".

        .section .text.start
        .globl _start
_start:
        la    sp, _stack_top
        la    tp, _tls_base

        la    t0, _bss_start
        la    t1, _bss_end
1:      bgeu  t0, t1, 2f
        sw    zero, 0(t0)
        addi  t0, t0, 4
        j     1b

2:      li    a0, 0             # argc
        li    a1, 0             # argv
        call  main

# exit() in picolibc ends here, after running the atexit handlers, with its status in a0.
        .globl _exit
_exit:
        .word 0x00100073        # halt word: the SoC stops here (Soc.halted)
3:      j     3b
