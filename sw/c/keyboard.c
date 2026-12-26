// The keyboard and the VGA screen: what is typed appears on the screen. The display shows the last four bytes
// the keyboard sent, the newest on the right, so it shows whether anything arrives at all. It never halts, so
// SocSim does not run it; BoardTopSim types on the PS/2 pins and reads the screen off the VGA pins. What
// it looks like on the board: README.md, "板上操作（keyboard 程序）".
#include "board.h"

static const char *const names[] = {"Up",  "Down",    "Left",      "Right",  "Home",
                                    "End", "Page Up", "Page Down", "Insert", "Delete"};

static void prompt(void) {
  vga_color(VGA_LIGHT_GRAY, VGA_BLACK);
  fprintf(vga, "> ");
  vga_color(VGA_LIGHT_GREEN, VGA_BLACK);
}

int main(void) {
  vga_clear();
  vga_color(VGA_WHITE, VGA_BLUE);
  fprintf(vga, "%-80s", " Baiyulan miniCPU: keyboard");
  vga_color(VGA_LIGHT_GRAY, VGA_BLACK);
  fprintf(vga, "\n\nPlug a USB keyboard into J4 and type.\n");
  prompt();

  uint32_t last = 0;
  for (;;) {
    uint32_t k = KEYBOARD;
    if (!(k & KEYBOARD_VALID)) continue;
    last = last << 8 | (k & 0xff);
    DISPLAY = last;

    int key = kbd_decode((uint8_t)k);
    if (key < 0) continue;
    LED = (uint32_t)key;
    if (key == '\n') {
      vga_putc('\n');
      prompt();
    } else if (key == '\b' || (key >= ' ' && key < 0x7f)) {
      vga_putc((char)key);
    } else { // keys without a character: their name, or ^A for Ctrl+A
      vga_color(VGA_YELLOW, VGA_BLACK);
      if (key >= KEY_F1) fprintf(vga, "<F%d>", key - KEY_F1 + 1);
      else if (key >= KEY_UP) fprintf(vga, "<%s>", names[key - KEY_UP]);
      else fprintf(vga, "^%c", key + '@');
      vga_color(VGA_LIGHT_GREEN, VGA_BLACK);
    }
  }
}
