// The board's peripheral registers, for C programs (sw/c/). Addresses and behavior: README.md,
// section "地址表". The serial port is also stdin, stdout and stderr (board.c), so printf writes to
// it and getchar reads from it.
#ifndef BOARD_H
#define BOARD_H

#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>

#define BOARD_REG(addr) (*(volatile uint32_t *)(addr))

#define LED          BOARD_REG(0xFFFFF800u) // write: the low 16 bits light led[15:0]
#define SWITCHES     BOARD_REG(0xFFFFF804u) // read only: sw[7:0]
#define DISPLAY      BOARD_REG(0xFFFFF808u) // write: shown in hex on the 8 digits
#define UART_DATA    BOARD_REG(0xFFFFF80Cu) // write: send a byte; read: take a received byte
#define UART_STATUS  BOARD_REG(0xFFFFF810u) // read only: UART_RX_VALID, UART_TX_READY, UART_RESTARTED
#define BUTTONS      BOARD_REG(0xFFFFF814u) // read only: btn[4:0], 1 while held
#define AUDIO_DATA   BOARD_REG(0xFFFFF818u) // write: one 8-bit sample into the audio FIFO
#define AUDIO_FREE   BOARD_REG(0xFFFFF81Cu) // read only: room left in the audio FIFO

#define VGA_SCROLL   BOARD_REG(0xFFFFF820u) // the text memory row at the top of the screen, 0 to 31

#define KEYBOARD     BOARD_REG(0xFFFFF824u) // read only: take a byte the keyboard sent, or 0 if none
#define KEYBOARD_LINE BOARD_REG(0xFFFFF828u) // read only: bits seen on the keyboard's wires, see README.md

#define TIMER_MS     BOARD_REG(0xFFFFF82Cu) // read only: milliseconds since the board was configured

#define UART_RX_VALID (1u << 0)
#define UART_TX_READY (1u << 1)
#define UART_RESTARTED (1u << 2) // the program was started by the bootloader, not by power-up
#define KEYBOARD_VALID (1u << 8) // the low 8 bits hold a byte (which may be 0)

// Sends one byte, waiting until the UART can take it.
void uart_putc(char c);
// Waits for a byte from the UART and returns it.
char uart_getc(void);

// Waits for at least `ms` milliseconds, less than one more. To do something meanwhile, compare times by their
// difference, which is right even when TIMER_MS starts over at 0:
//   uint32_t start = TIMER_MS;
//   while (TIMER_MS - start < 500) ...
void sleep_ms(uint32_t ms);
// Plays a tone of `hz` (up to 4000; 0: silence) for `ms` milliseconds on the audio jack. Returns when the last
// samples are in the audio FIFO, up to 64 ms before the end, so tones can follow each other without a gap.
void beep(unsigned hz, unsigned ms);

// The VGA screen: 80 x 30 characters. It shows part of a text memory of 32 rows with 128 cells each:
// screen line i is row (VGA_SCROLL + i) % 32, and columns 80 to 127 never show. The memory is write
// only: it reads 0. VGA_TEXT[row][column] = VGA_CELL(...) stores one cell.
#define VGA_COLS     80
#define VGA_ROWS     30
#define VGA_TEXT_ROWS 32
#define VGA_TEXT     ((volatile uint16_t(*)[128])0xFFFF0000u)
// Character c (code page 437) in colour fg on background bg.
#define VGA_CELL(c, fg, bg) ((uint16_t)((uint8_t)(c) | (fg) << 8 | (bg) << 12))

enum vga_color {
  VGA_BLACK, VGA_BLUE, VGA_GREEN, VGA_CYAN, VGA_RED, VGA_MAGENTA, VGA_BROWN, VGA_LIGHT_GRAY,
  VGA_DARK_GRAY, VGA_LIGHT_BLUE, VGA_LIGHT_GREEN, VGA_LIGHT_CYAN, VGA_LIGHT_RED, VGA_LIGHT_MAGENTA,
  VGA_YELLOW, VGA_WHITE
};

// The screen as a terminal (vga.c). Text goes on where the last one ended; when the screen is full
// it scrolls up. fprintf(vga, ...) prints there.
extern FILE *const vga;
// Empties the screen, in the current colours; the next character goes to the top left.
void vga_clear(void);
// The colours of the characters printed from now on. Before the first call: light gray on black.
void vga_color(enum vga_color fg, enum vga_color bg);
// Prints one character. '\n' starts a new line, '\r' goes back to the start of the line, '\b' goes
// back one character and erases it (not beyond the start of the line).
void vga_putc(char c);

// The keyboard (keyboard.c), US layout. Keys that make a character give that character: Enter '\n',
// Backspace '\b', Tab '\t', Esc 0x1B, Ctrl+A to Ctrl+Z 1 to 26 (but see
// keyboard.c: Ctrl may never arrive). Shift and Caps Lock work. These keys have
// no character and give a number above 255; the rest (Alt, Num Lock, ...) give nothing.
enum key {
  KEY_UP = 256, KEY_DOWN, KEY_LEFT, KEY_RIGHT, KEY_HOME, KEY_END, KEY_PAGE_UP, KEY_PAGE_DOWN,
  KEY_INSERT, KEY_DELETE,
  KEY_F1, KEY_F2, KEY_F3, KEY_F4, KEY_F5, KEY_F6, KEY_F7, KEY_F8, KEY_F9, KEY_F10, KEY_F11, KEY_F12
};
// The next key typed, or -1 if there is none yet. A key that is held repeats.
int kbd_poll(void);
// Waits for the next key.
int kbd_getc(void);
// For programs that read KEYBOARD themselves: takes one byte from it and returns the key that it
// completes, or -1. (kbd_poll does this with every byte that has arrived.)
int kbd_decode(uint8_t code);

#endif
