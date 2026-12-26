// The serial port with picolibc's standard streams on it, the timer and tones.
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

void sleep_ms(uint32_t ms) {
  uint32_t start = TIMER_MS;
  while (TIMER_MS - start <= ms) { // <=: the first millisecond may be almost over
  }
}

// Puts one sample into the audio FIFO, waiting until there is room.
static void audio_put(uint8_t sample) {
  while (!AUDIO_FREE) {
  }
  AUDIO_DATA = sample;
}

void beep(unsigned hz, unsigned ms) {
  enum { RATE = 8000, SILENCE = 0x80, VOLUME = 0x20 }; // samples per second; the loudest VOLUME is 0x7f
  unsigned phase = 0; // where in the wave the next sample is, from 0 to RATE - 1
  for (unsigned left = ms * (RATE / 1000); left; left--) {
    audio_put(!hz ? SILENCE : phase < RATE / 2 ? SILENCE + VOLUME : SILENCE - VOLUME);
    phase += hz;
    if (phase >= RATE) phase -= RATE;
  }
  audio_put(SILENCE);
}
