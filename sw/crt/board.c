// The serial port, and picolibc's standard streams on it.
#include <stdio.h>

#include "board.h"

void uart_putc(char c) {
  while (!(UART_STATUS & UART_TX_READY)) {
  }
  UART_DATA = (uint8_t)c;
}

char uart_getc(void) {
  while (!(UART_STATUS & UART_RX_VALID)) {
  }
  return (char)UART_DATA;
}

// Terminals expect "\r\n" at the end of a line, C programs write "\n".
static int stdio_putc(char c, FILE *file) {
  (void)file;
  if (c == '\n') uart_putc('\r');
  uart_putc(c);
  return (unsigned char)c;
}

static int stdio_getc(FILE *file) {
  (void)file;
  return (unsigned char)uart_getc();
}

static FILE stdio_uart = FDEV_SETUP_STREAM(stdio_putc, stdio_getc, NULL, _FDEV_SETUP_RW);

FILE *const stdin = &stdio_uart;
FILE *const stdout = &stdio_uart;
FILE *const stderr = &stdio_uart;
