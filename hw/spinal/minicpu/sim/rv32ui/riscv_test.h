// Minimal execution environment for the upstream unprivileged tests.
// Keep the failing test number in gp. Success is a distinct sentinel.
#pragma once
#define RVTEST_RV32U
#define RVTEST_CODE_BEGIN .text; .globl _start; _start:
#define RVTEST_CODE_END
#define RVTEST_DATA_BEGIN
#define RVTEST_DATA_END
#define TESTNUM x3
#define RVTEST_PASS addi x3,x0,-1; .word 0x00100073
#define RVTEST_FAIL .word 0x00100073
