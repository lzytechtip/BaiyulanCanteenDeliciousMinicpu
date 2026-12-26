// The VGA screen as a terminal: see board.h.
#include "board.h"

static unsigned top;               // text memory row at the top of the screen (VGA_SCROLL)
static unsigned line;              // screen line of the next character, 0 to 29
static unsigned column;            // and its column, 0 to 80: 80 means the line is full
static uint16_t blank = VGA_CELL(' ', VGA_LIGHT_GRAY, VGA_BLACK); // a space in the current colours

static void clear_row(unsigned row) {
  for (unsigned i = 0; i < VGA_COLS; i++) VGA_TEXT[row][i] = blank;
}

void vga_clear(void) {
  for (unsigned row = 0; row < VGA_TEXT_ROWS; row++) clear_row(row);
  top = line = column = 0;
  VGA_SCROLL = 0;
}

void vga_color(enum vga_color fg, enum vga_color bg) { blank = VGA_CELL(' ', fg, bg); }

static void new_line(void) {
  column = 0;
  if (line < VGA_ROWS - 1) {
    line++;
    return;
  }
  // The row that comes in at the bottom still holds old text. It is not on the screen yet, so it can
  // be cleared before the scroll shows it.
  clear_row((top + VGA_ROWS) % VGA_TEXT_ROWS);
  top = (top + 1) % VGA_TEXT_ROWS;
  VGA_SCROLL = top;
}

static void put(char c) {
  VGA_TEXT[(top + line) % VGA_TEXT_ROWS][column] = (uint16_t)((blank & 0xff00) | (uint8_t)c);
}

void vga_putc(char c) {
  if (c == '\n') {
    new_line();
  } else if (c == '\r') {
    column = 0;
  } else if (c == '\b') {
    if (column > 0) {
      column--;
      put(' ');
    }
  } else {
    if (column == VGA_COLS) new_line();
    put(c);
    column++;
  }
}

static int vga_stdio_putc(char c, FILE *file) {
  (void)file;
  vga_putc(c);
  return (unsigned char)c;
}

static FILE stdio_vga = FDEV_SETUP_STREAM(vga_stdio_putc, NULL, NULL, _FDEV_SETUP_WRITE);
FILE *const vga = &stdio_vga;
