// The command line: type commands on the keyboard, read the answers on the VGA screen. It never halts, so
// SocSim does not run it; BoardTopSim types on the PS/2 pins and reads the screen off the VGA pins. The
// commands and the editing keys: README.md, "板上操作（shell 程序：命令行）".
//
// A new command is a function and a line in `commands`.
#include <errno.h>
#include <stdlib.h>
#include <string.h>

#include "board.h"
#include "music.h"
#include "snake.h"
#include "tetris.h"

#define PROMPT "> "
// The longest line: with the prompt, and the cursor after the last character, it just fills a screen line.
#define LINE_MAX (VGA_COLS - 1 - (int)(sizeof PROMPT - 1))
#define HISTORY  8 // lines that Up brings back
#define WORDS    8 // words in a command, its name included; the last one takes the rest of the line

static enum vga_color text_fg = VGA_LIGHT_GRAY, text_bg = VGA_BLACK; // the colours of the answers

static void text_color(void) { vga_color(text_fg, text_bg); }

// ---- The line editor

static char history[HISTORY][LINE_MAX + 1]; // line number n is in history[n % HISTORY]
static unsigned history_count;              // lines ever stored

// Draws the prompt and the line over the current screen line, the character at `cursor` with its colours
// swapped. cursor < 0: no cursor.
static void draw(const char *line, int length, int cursor) {
  vga_putc('\r');
  vga_color(text_bg == VGA_LIGHT_GREEN ? text_fg : VGA_LIGHT_GREEN, text_bg);
  fprintf(vga, PROMPT);
  for (int i = 0; i <= LINE_MAX; i++) {
    if (i == cursor) vga_color(text_bg, text_fg);
    else text_color();
    vga_putc(i < length ? line[i] : ' ');
  }
  text_color();
}

// Reads a line from the keyboard into `line` (LINE_MAX + 1 bytes).
static void read_line(char *line) {
  int length = 0, cursor = 0;
  unsigned back = 0; // 0: a new line; n: showing the n-th last line of the history

  for (;;) {
    draw(line, length, cursor);
    int key = kbd_getc();
    unsigned show = back;
    switch (key) {
    case '\n':
      draw(line, length, -1);
      vga_putc('\n');
      line[length] = 0;
      return;
    case 0x1b: // Esc: start over with an empty line
      length = cursor = 0;
      back = show = 0;
      break;
    case 3: // Ctrl+C: leave the line on the screen, marked with ^C, but do not run it
      if (length == LINE_MAX) length--; // no room for the mark
      memcpy(line + length, "^C", 2);
      draw(line, length + 2, -1);
      vga_putc('\n');
      line[0] = 0;
      return;
    case KEY_LEFT:
      if (cursor > 0) cursor--;
      break;
    case KEY_RIGHT:
      if (cursor < length) cursor++;
      break;
    case KEY_HOME: cursor = 0; break;
    case KEY_END: cursor = length; break;
    case KEY_UP:
      if (back < history_count && back < HISTORY) show++;
      break;
    case KEY_DOWN:
      if (back > 0) show--;
      break;
    case '\b':
      if (cursor == 0) break;
      cursor--; // then as Delete
      // fall through
    case KEY_DELETE:
      if (cursor < length) memmove(line + cursor, line + cursor + 1, --length - cursor);
      break;
    default:
      if (key < ' ' || key > '~' || length == LINE_MAX) break;
      memmove(line + cursor + 1, line + cursor, length++ - cursor);
      line[cursor++] = (char)key;
    }
    if (show != back) {
      back = show;
      strcpy(line, back ? history[(history_count - back) % HISTORY] : "");
      cursor = length = strlen(line);
    }
  }
}

// Stores a line in the history, unless it is empty or the same as the last one.
static void remember(const char *line) {
  if (!*line || (history_count && !strcmp(line, history[(history_count - 1) % HISTORY]))) return;
  strcpy(history[history_count++ % HISTORY], line);
}

// ---- The commands. args[0] is the first word after the command's name, count how many there are.

// Reads a number, decimal or 0x hexadecimal, up to `max`. Says so and returns false if it is none.
static bool number(const char *word, unsigned max, unsigned *value) {
  char *end;
  errno = 0;
  *value = strtoul(word, &end, 0);
  if (end != word && !*end && !errno && *word != '-' && *value <= max) return true;
  fprintf(vga, "%s: not a number from 0 to %u (0x%x)\n", word, max, max);
  return false;
}

// Reads an address, which must be that of a word.
static bool address(const char *word, unsigned *value) {
  if (!number(word, 0xffffffff, value)) return false;
  if (*value % 4 == 0) return true;
  fprintf(vga, "%s: not a multiple of 4\n", word);
  return false;
}

static void clear(int count, char **args) {
  (void)count, (void)args;
  vga_clear();
}

static void echo(int count, char **args) {
  for (int i = 0; i < count; i++) fprintf(vga, i ? " %s" : "%s", args[i]);
  vga_putc('\n');
}

static void led(int count, char **args) {
  unsigned n;
  if (count == 0) fprintf(vga, "0x%04x\n", (unsigned)LED);
  else if (number(args[0], 0xffff, &n)) LED = n;
}

static void seg(int count, char **args) {
  unsigned n;
  if (count == 0) fprintf(vga, "0x%08x\n", (unsigned)DISPLAY);
  else if (number(args[0], 0xffffffff, &n)) DISPLAY = n;
}

static void sw(int count, char **args) {
  (void)count, (void)args;
  unsigned n = SWITCHES;
  fprintf(vga, "0x%02x (%u)\n", n, n);
}

static void btn(int count, char **args) {
  (void)count, (void)args;
  unsigned n = BUTTONS;
  if (n == 0) fprintf(vga, "none");
  for (int i = 0; i < 5; i++)
    if (n >> i & 1) fprintf(vga, "S%d ", i);
  vga_putc('\n');
}

static void fib(int count, char **args) {
  (void)count;
  unsigned n, a = 0, b = 1;
  if (!number(args[0], 47, &n)) return; // fib(48) needs more than 32 bits
  for (unsigned i = 0; i < n; i++) {
    unsigned next = a + b;
    a = b;
    b = next;
  }
  fprintf(vga, "%u\n", a);
}

static void color(int count, char **args) {
  unsigned fg, bg = text_bg;
  if (!number(args[0], 15, &fg) || (count > 1 && !number(args[1], 15, &bg))) return;
  if (fg == bg) {
    fprintf(vga, "text and background would be the same color\n");
    return;
  }
  text_fg = fg;
  text_bg = bg;
}

static void peek(int count, char **args) {
  unsigned from, words = 1;
  if (!address(args[0], &from) || (count > 1 && !number(args[1], 64, &words))) return;
  for (unsigned i = 0; i < words; i++) {
    if (i % 4 == 0) fprintf(vga, i ? "\n%08x:" : "%08x:", from + 4 * i);
    fprintf(vga, " %08x", (unsigned)BOARD_REG(from + 4 * i));
  }
  vga_putc('\n');
}

static void poke(int count, char **args) {
  (void)count;
  unsigned to, value;
  if (address(args[0], &to) && number(args[1], 0xffffffff, &value)) BOARD_REG(to) = value;
}

static void uptime(int count, char **args) {
  (void)count, (void)args;
  unsigned ms = TIMER_MS, s = ms / 1000, min = s / 60;
  fprintf(vga, "%u:%02u:%02u.%03u\n", min / 60, min % 60, s % 60, ms % 1000);
}

static void sleep(int count, char **args) {
  (void)count;
  unsigned ms;
  if (number(args[0], 60000, &ms)) sleep_ms(ms);
}

static void tone(int count, char **args) {
  unsigned hz = 1000, ms = 200;
  if (count > 0 && !number(args[0], 4000, &hz)) return;
  if (count > 1 && !number(args[1], 10000, &ms)) return;
  beep(hz, ms);
}

static void snake(int count, char **args) {
  (void)count, (void)args;
  snake_play();
  text_color();
  vga_clear();
}

static void tetris(int count, char **args) {
  (void)count, (void)args;
  tetris_play();
  text_color();
  vga_clear();
}

static void music(int count, char **args) {
  (void)count, (void)args;
  music_play();
  text_color();
  vga_clear();
}

// Shows the bytes the keyboard sends, to find out what a key does. The first ones are from letting go of Enter.
// Bits that came over the wires but made no byte, because the hardware dropped the frame, show as
// [how many, the last 11 of them in hex].
static void keys(int count, char **args) {
  (void)count, (void)args;
  enum { QUIET = 2000 }; // times round the loop, more than 1 ms: far longer than the time between two bits
  unsigned quiet = 0, bytes = 0; // bytes received since the wires were last quiet
  uint16_t pulses = (uint16_t)KEYBOARD_LINE, before = 0; // now, and when they were last quiet
  bool known = false; // whether `before` is set

  fprintf(vga, "Press any keys, Esc to stop.\n");
  for (int key = -1; key != 0x1b;) {
    uint32_t k = KEYBOARD, line = KEYBOARD_LINE;
    if (k & KEYBOARD_VALID) {
      fprintf(vga, "%02x ", (unsigned)(k & 0xff));
      key = kbd_decode((uint8_t)k); // also keeps track of Shift, Ctrl and Caps Lock
      bytes++;
      quiet = 0;
    } else if ((uint16_t)line != pulses) {
      pulses = (uint16_t)line;
      quiet = 0;
    } else if (quiet < QUIET && ++quiet == QUIET) {
      uint16_t lost = (uint16_t)(pulses - before - 11 * bytes);
      if (known && lost) fprintf(vga, "[%u, %03x] ", (unsigned)lost, (unsigned)(line >> 16));
      before = pulses;
      bytes = 0;
      known = true;
    }
  }
  vga_putc('\n');
}

static void help(int count, char **args);

static const struct command {
  const char *name, *args, *what;
  int least, most; // how many words may follow the name
  void (*run)(int count, char **args);
} commands[] = {
    {"help", "", "this list", 0, 0, help},
    {"clear", "", "empty the screen", 0, 0, clear},
    {"echo", "[text]", "print the text", 0, WORDS, echo},
    {"led", "[n]", "show n on the LEDs, or print what they show", 0, 1, led},
    {"seg", "[n]", "show n on the 8 digits, or print what they show", 0, 1, seg},
    {"sw", "", "print the switches", 0, 0, sw},
    {"btn", "", "print the buttons held down", 0, 0, btn},
    {"fib", "n", "the n-th Fibonacci number", 1, 1, fib},
    {"color", "text [back]", "colors 0 to 15 of the text and behind it", 1, 2, color},
    {"peek", "addr [n]", "print n words of memory", 1, 2, peek},
    {"poke", "addr value", "store a word in memory", 2, 2, poke},
    {"uptime", "", "time since power-up, h:mm:ss", 0, 0, uptime},
    {"sleep", "ms", "wait, up to 60000 ms", 1, 1, sleep},
    {"beep", "[hz [ms]]", "play a tone, 1000 Hz for 200 ms", 0, 2, tone},
    {"snake", "", "a game: arrow keys, Space, Esc to leave", 0, 0, snake},
    {"tetris", "", "a game: arrow keys, Space, P, Esc to leave", 0, 0, tetris},
    {"music", "", "play songs from the PC, Esc to leave", 0, 0, music},
    {"keys", "", "show the scan codes the keyboard sends", 0, 0, keys},
};
#define COMMANDS (sizeof commands / sizeof commands[0])

static void help(int count, char **args) {
  (void)count, (void)args;
  for (unsigned i = 0; i < COMMANDS; i++)
    fprintf(vga, "  %-6s%-12s %s\n", commands[i].name, commands[i].args, commands[i].what);
  fprintf(vga, "Numbers: 55 or 0x37. Up, Down: earlier lines. Esc: empty the line.\n");
}

// Splits the line into words, in place, and runs it.
static void run(char *line) {
  char *words[WORDS];
  int count = 0;
  for (char *p = line; count < WORDS;) {
    while (*p == ' ') p++;
    if (!*p) break;
    words[count++] = p;
    if (count == WORDS) break;
    while (*p && *p != ' ') p++;
    if (*p) *p++ = 0;
  }
  if (count == 0) return;

  for (unsigned i = 0; i < COMMANDS; i++) {
    const struct command *c = &commands[i];
    if (strcmp(words[0], c->name)) continue;
    if (count - 1 < c->least || count - 1 > c->most) fprintf(vga, "usage: %s %s\n", c->name, c->args);
    else c->run(count - 1, words + 1);
    return;
  }
  fprintf(vga, "%s: unknown command, try help\n", words[0]);
}

int main(void) {
  static char line[LINE_MAX + 1];
  vga_clear();
  vga_color(VGA_WHITE, VGA_BLUE);
  fprintf(vga, "%-80s", " Baiyulan shell v0.1");
  text_color();
  fprintf(vga, "\nType help for the commands.\n\n");
  for (;;) {
    read_line(line);
    remember(line);
    run(line);
    text_color(); // `color` may have changed it
  }
}
