// The first C program: printf over the serial port, and the parts of C that need the runtime
// (sw/crt/) and the linker script to be right. SocSim runs it with the switches at 0x3c = 60.
//
//   1. A constant string (.rodata).
//   2. Multiplication and division, signed too: RV32I has no instructions for them, so GCC calls
//      libgcc (__mulsi3, __divsi3, ...).
//   3. An array in .bss, a variable with an initial value in .data, a recursive function (stack).
//   4. strtol overflows and sets errno, which picolibc keeps in thread-local storage: wrong if tp
//      is not set up.
//   5. printf's integer formats.
// Then the LEDs show counter, the display sw * sw, and main returns strlen(greeting).
//
// expect: uart = "Hello from C on miniCPU!\r\n"
// expect: uart = "sw=60 sw*sw=3600 1000/sw=16 1000%sw=40 -1000/sw=-16 -1000%sw=-40\r\n"
// expect: uart = "fib(12)=144 sum=140 counter=240\r\n"
// expect: uart = "strtol: 2147483647 errno=34\r\n"
// expect: uart = "hex: beef 00C0FFEE neg: -42\r\n"
// expect: led = 0xf0
// expect: seg = 0x00000e10
// expect: x10 = 12

#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "board.h"

static const char greeting[] = "Hello from C"; // .rodata
static int squares[8];                         // .bss
static int counter = 100;                      // .data

static int fib(int n) { return n < 2 ? n : fib(n - 1) + fib(n - 2); }

int main(void) {
  int sw = (int)SWITCHES; // 60 in SocSim

  // 1.
  printf("%s on miniCPU!\n", greeting);

  // 2. 1000 = 16 * 60 + 40; C rounds toward zero, so -1000 = -16 * 60 - 40.
  printf("sw=%d sw*sw=%d 1000/sw=%d 1000%%sw=%d -1000/sw=%d -1000%%sw=%d\n", sw, sw * sw, 1000 / sw,
         1000 % sw, -1000 / sw, -1000 % sw);

  // 3. 0 + 1 + 4 + 9 + 16 + 25 + 36 + 49 = 140; 100 + 140 = 240; fib(12) = 144.
  int sum = 0;
  for (int i = 0; i < 8; i++) squares[i] = i * i;
  for (int i = 0; i < 8; i++) sum += squares[i];
  counter += sum;
  printf("fib(%d)=%d sum=%d counter=%d\n", sw / 5, fib(sw / 5), sum, counter);

  // 4. Too big for a 32-bit long: LONG_MAX, and errno = ERANGE (34).
  errno = 0;
  long big = strtol("99999999999", NULL, 10);
  printf("strtol: %ld errno=%d\n", big, errno);

  // 5.
  printf("hex: %x %08X neg: %d\n", 0xbeef, 0xc0ffee, -42);

  LED = (uint32_t)counter;  // 240 = 0xf0
  DISPLAY = (uint32_t)(sw * sw); // 3600 = 0xe10
  return (int)strlen(greeting); // 12
}
