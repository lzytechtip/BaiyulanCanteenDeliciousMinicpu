// The VGA screen: the 16 colours, the 256 characters, then a terminal that shows what the PC sends
// over the serial port. It never halts, so SocSim does not run it; BoardTopSim reads the screen off
// the VGA pins. What it looks like on the board: README.md, "板上操作（vga 程序）".
#include "board.h"

static const char *const names[16] = {
    "black",     "blue",       "green",       "cyan",       "red",       "magenta",
    "brown",     "light gray", "dark gray",   "light blue", "light green", "light cyan",
    "light red", "light magenta", "yellow",   "white"};

int main(void) {
  vga_clear();
  vga_color(VGA_WHITE, VGA_BLUE);
  // As wide as the screen: on the monitor both ends of the bar must be visible.
  fprintf(vga, "%-80s", " Baiyulan miniCPU: VGA text, 80 x 30 characters, 16 colors");
  vga_color(VGA_LIGHT_GRAY, VGA_BLACK);

  // Lines 2 to 17. Left: each colour as a bar and as its name. Right: the character table. It goes
  // straight into the text memory, because some characters mean something to vga_putc.
  fprintf(vga, "\n");
  for (unsigned i = 0; i < 16; i++) {
    fprintf(vga, "\n %2u ", i);
    vga_color(VGA_BLACK, i);
    fprintf(vga, "%10s", "");
    vga_color(i, i == VGA_BLACK ? VGA_LIGHT_GRAY : VGA_BLACK);
    fprintf(vga, " %s", names[i]);
    vga_color(VGA_LIGHT_GRAY, VGA_BLACK);
    for (unsigned j = 0; j < 16; j++)
      VGA_TEXT[2 + i][44 + 2 * j] = VGA_CELL(16 * i + j, VGA_LIGHT_GRAY, VGA_BLACK);
  }

  fprintf(vga, "\n\nSerial port, 115200 baud: what you type appears here.\n> ");
  vga_color(VGA_LIGHT_GREEN, VGA_BLACK);
  for (unsigned count = 1;; count++) {
    char c = uart_getc();
    uart_putc(c);
    if (c == '\r') { // the Enter key
      uart_putc('\n');
      vga_color(VGA_LIGHT_GRAY, VGA_BLACK);
      fprintf(vga, "\n> ");
      vga_color(VGA_LIGHT_GREEN, VGA_BLACK);
    } else if (c == 0x7f) { // the Backspace key of most terminals
      vga_putc('\b');
    } else {
      vga_putc(c);
    }
    DISPLAY = count;
  }
}
