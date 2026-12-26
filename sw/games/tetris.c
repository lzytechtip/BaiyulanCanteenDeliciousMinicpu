// Tetris: on the VGA screen, with the keyboard. How to play: README.md, "板上操作（俄罗斯方块）".
//
// The field is COLS x ROWS squares. A square is two characters wide, which on the screen makes it square
// (16 x 16 pixels). Only the squares that change are drawn.
#include "tetris.h"

#include <stdarg.h>
#include <string.h>

#include "board.h"
#include "game.h"

enum { COLS = 10, ROWS = 20 };
// Where things are on the screen, in characters: the field's top left square, the texts to its left and right,
// the line for messages.
enum { FIELD_LINE = 4, FIELD_COLUMN = 30, KEYS_COLUMN = 5, SCORE_COLUMN = 57, NEXT_LINE = 13, MESSAGE_LINE = 26 };

enum { ESC = 0x1b, FREE = VGA_BLACK };

// The seven pieces, turned 0 to 3 times to the right. A piece lies in a box of 4 x 4 squares: one hex digit per
// row from the top, its highest bit on the left.
enum { PIECES = 7 };
static const struct {
  uint8_t color;
  uint16_t shape[4];
} pieces[PIECES] = {
    {VGA_LIGHT_CYAN, {0x0f00, 0x2222, 0x00f0, 0x4444}},    // I
    {VGA_LIGHT_BLUE, {0x8e00, 0x6440, 0x0e20, 0x44c0}},    // J
    {VGA_BROWN, {0x2e00, 0x4460, 0x0e80, 0xc440}},         // L
    {VGA_YELLOW, {0x6600, 0x6600, 0x6600, 0x6600}},        // O
    {VGA_LIGHT_GREEN, {0x6c00, 0x4620, 0x06c0, 0x8c40}},   // S
    {VGA_LIGHT_MAGENTA, {0x4e00, 0x4640, 0x0e40, 0x4c40}}, // T
    {VGA_LIGHT_RED, {0xc600, 0x2640, 0x0c60, 0x4c80}},     // Z
};
// Runs the statement after it for every square of a shape, `i` being the square's number in the box.
#define FOR_SQUARES(i, shape) \
  for (int i = 0; i < 16; i++) \
    if ((shape) >> (15 - i) & 1)

static uint8_t grid[ROWS][COLS];   // the colour of what lies in each square, or FREE
static uint16_t shown[ROWS][COLS]; // the character cell that each square shows on the screen

// The falling piece: which one, how often turned, and where its box is. The box may stick out of the field.
struct piece {
  int kind, turned, x, y;
};
static struct piece now;
static bool falling; // false while there is no falling piece to draw

static int next;          // the kind of the next piece
static uint8_t bag[PIECES]; // the kinds still to come before all seven are put in again
static unsigned bag_count;

static unsigned score, lines, level, best;

// Milliseconds per row, for level 1 and up. The last one stays.
static const uint16_t fall_times[] = {800, 700, 600, 500, 420, 340, 270, 210, 160, 120, 90, 70};
enum { LEVELS = sizeof fall_times / sizeof fall_times[0] };
enum {
  DROP_TIME = 50,          // milliseconds per row while Down is held
  SLIDE_DELAY = 170,       // holding Left or Right: milliseconds until it goes on moving
  SLIDE_TIME = 50,         // and from then on per column
  REST_TIME = 500,         // how long a piece can still be moved after it has landed
  FLASH_TIME = 150         // how long full rows light up before they go
};

// ---- The keyboard
//
// Not kbd_poll(): the game needs to know which keys are held down. A key that is held sends its code again and
// again; those are left out, so that holding Space drops only one piece. P does the same with and without Shift.

enum { LEFT, RIGHT, DOWN, TURN, DROP, PAUSE, HELD_KEYS };
static const int held_keys[HELD_KEYS] = {KEY_LEFT, KEY_RIGHT, KEY_DOWN, KEY_UP, ' ', 'p'};
static uint8_t held[HELD_KEYS]; // the scan code of the key while it is held, else 0

// The key that went down, or -1 if there is none. Of the keys in held_keys, `held` is up to date afterwards.
static int read_key(void) {
  static bool released; // 0xF0 came before the next byte
  uint32_t k;
  while ((k = KEYBOARD) & KEYBOARD_VALID) {
    uint8_t code = (uint8_t)k;
    int key = kbd_decode(code);
    if (key == 'P') key = 'p';
    if (code == 0xf0) {
      released = true;
      continue;
    }
    if (released) {
      released = false;
      for (int i = 0; i < HELD_KEYS; i++)
        if (held[i] == code) held[i] = 0;
      continue;
    }
    bool again = false;
    for (int i = 0; i < HELD_KEYS; i++)
      if (key == held_keys[i]) {
        again = held[i] != 0;
        held[i] = code;
      }
    if (key >= 0 && !again) return key;
  }
  return -1;
}

// Waits for one key, or for Esc, playing the rest of the sound. False if it was Esc.
static bool wait_for(int wanted) {
  for (;;) {
    sound_run();
    int key = read_key();
    if (key == ESC) return false;
    if (key == wanted) return true;
  }
}

// ---- Drawing

__attribute__((format(printf, 4, 5))) static void show_text(int line, int column, enum vga_color color,
                                                            const char *format, ...) {
  char text[VGA_COLS + 1];
  va_list args;
  va_start(args, format);
  vsnprintf(text, sizeof text, format, args);
  va_end(args);
  for (int i = 0; text[i]; i++) VGA_TEXT[line][column + i] = VGA_CELL(text[i], color, VGA_BLACK);
}

// Shows a message under the field, in the place of the last one.
static void show_message(const char *message) {
  int left = (VGA_COLS - (int)strlen(message)) / 2;
  show_text(MESSAGE_LINE, 0, VGA_WHITE, "%*s%-*s", left, "", VGA_COLS - left, message);
}

static void show_score(void) {
  show_text(FIELD_LINE, SCORE_COLUMN, VGA_WHITE, "Score  %-8u", score);
  show_text(FIELD_LINE + 2, SCORE_COLUMN, VGA_WHITE, "Best   %-8u", best);
  show_text(FIELD_LINE + 4, SCORE_COLUMN, VGA_WHITE, "Lines  %-8u", lines);
  show_text(FIELD_LINE + 6, SCORE_COLUMN, VGA_WHITE, "Level  %-8u", level);
  display_decimal(score);
}

// A square as two cells: they differ in the character only, so the first one says it all.
static uint16_t square_cell(int color) {
  return color == FREE ? VGA_CELL(' ', VGA_DARK_GRAY, VGA_BLACK) : VGA_CELL('[', VGA_BLACK, color);
}
static uint16_t ghost_cell(int color) { return VGA_CELL(0xb0, color, VGA_BLACK); } // a light dot pattern

static void show_square(int line, int column, uint16_t cell) {
  uint8_t c = (uint8_t)cell;
  uint8_t second = c == '[' ? ']' : c == ' ' ? 0xfa : c; // 0xfa: a small dot, to see the columns
  VGA_TEXT[line][column] = cell;
  VGA_TEXT[line][column + 1] = (uint16_t)((cell & 0xff00) | second);
}

static void show_next(void) {
  uint16_t shape = pieces[next].shape[0];
  for (int i = 0; i < 8; i++) // the upper two rows of the box: no piece starts with more
    for (int half = 0; half < 2; half++)
      VGA_TEXT[NEXT_LINE + 2 + i / 4][SCORE_COLUMN + i % 4 * 2 + half] =
          shape >> (15 - i) & 1 ? VGA_CELL("[]"[half], VGA_BLACK, pieces[next].color)
                                : VGA_CELL(' ', VGA_WHITE, VGA_BLACK);
}

static bool fits(struct piece p);

// Brings the field on the screen up to date.
static void show_field(void) {
  uint16_t cells[ROWS][COLS];
  for (int y = 0; y < ROWS; y++)
    for (int x = 0; x < COLS; x++) cells[y][x] = square_cell(grid[y][x]);
  if (falling) {
    uint16_t shape = pieces[now.kind].shape[now.turned];
    int color = pieces[now.kind].color;
    struct piece ghost = now; // where the piece would land
    for (struct piece below = now; below.y++, fits(below);) ghost = below;
    FOR_SQUARES(i, shape) if (ghost.y + i / 4 >= 0) cells[ghost.y + i / 4][ghost.x + i % 4] = ghost_cell(color);
    FOR_SQUARES(i, shape) if (now.y + i / 4 >= 0) cells[now.y + i / 4][now.x + i % 4] = square_cell(color);
  }
  for (int y = 0; y < ROWS; y++)
    for (int x = 0; x < COLS; x++)
      if (shown[y][x] != cells[y][x]) {
        shown[y][x] = cells[y][x];
        show_square(FIELD_LINE + y, FIELD_COLUMN + x * 2, cells[y][x]);
      }
}

// Draws what stays the same during the game.
static void show_frame(void) {
  vga_clear(); // also sets the scroll position to 0, which everything here relies on
  for (int line = FIELD_LINE; line <= FIELD_LINE + ROWS; line++)
    for (int column = FIELD_COLUMN - 2; column < FIELD_COLUMN + COLS * 2 + 2; column++)
      if (line == FIELD_LINE + ROWS || column < FIELD_COLUMN || column >= FIELD_COLUMN + COLS * 2)
        VGA_TEXT[line][column] = VGA_CELL(' ', VGA_WHITE, VGA_DARK_GRAY);
  memset(shown, 0, sizeof shown); // no square shows this cell, so all will be drawn
  show_text(1, 37, VGA_YELLOW, "TETRIS");
  static const char *const keys[] = {"Left, Right  move", "Up           turn", "Down         faster",
                                     "Space        drop", "P            pause", "Esc          leave"};
  for (unsigned i = 0; i < sizeof keys / sizeof keys[0]; i++)
    show_text(FIELD_LINE + 2 * i, KEYS_COLUMN, VGA_LIGHT_GRAY, "%s", keys[i]);
  show_text(NEXT_LINE, SCORE_COLUMN, VGA_WHITE, "Next");
}

// ---- The game

// Whether the piece lies within the field and on free squares. Above the field everything is free.
static bool fits(struct piece p) {
  FOR_SQUARES(i, pieces[p.kind].shape[p.turned]) {
    int x = p.x + i % 4, y = p.y + i / 4;
    if (x < 0 || x >= COLS || y >= ROWS || (y >= 0 && grid[y][x] != FREE)) return false;
  }
  return true;
}

static bool move(int dx, int dy) {
  struct piece to = now;
  to.x += dx;
  to.y += dy;
  if (!fits(to)) return false;
  now = to;
  return true;
}

// Turns the piece to the right. Where that does not fit, it is pushed off the wall, the floor or its neighbours.
static bool turn(void) {
  static const int8_t pushes[][2] = {{0, 0}, {-1, 0}, {1, 0}, {0, -1}, {-2, 0}, {2, 0}, {0, -2}};
  for (unsigned i = 0; i < sizeof pushes / sizeof pushes[0]; i++) {
    struct piece to = {now.kind, (now.turned + 1) % 4, now.x + pushes[i][0], now.y + pushes[i][1]};
    if (fits(to)) {
      now = to;
      return true;
    }
  }
  return false;
}

// Takes a kind out of the bag. So all seven come before one comes again.
static int take(void) {
  if (bag_count == 0)
    while (bag_count < PIECES) {
      bag[bag_count] = (uint8_t)bag_count;
      bag_count++;
    }
  unsigned i = random_below(bag_count);
  int kind = bag[i];
  bag[i] = bag[--bag_count];
  return kind;
}

// The next piece comes in at the top. False if there is no room for it.
static bool new_piece(void) {
  now = (struct piece){next, 0, (COLS - 4) / 2, 0};
  next = take();
  falling = true;
  show_next();
  show_field();
  return fits(now);
}

static void add_score(unsigned points) {
  score += points;
  if (score > best) best = score;
}

// Takes the full rows out, after lighting them up. Returns how many.
static unsigned clear_rows(void) {
  unsigned full = 0;
  int to = ROWS - 1; // where the next row that stays goes, from the bottom up
  bool is_full[ROWS];
  for (int y = 0; y < ROWS; y++) {
    is_full[y] = true;
    for (int x = 0; x < COLS; x++) is_full[y] = is_full[y] && grid[y][x] != FREE;
    full += is_full[y];
  }
  if (!full) return 0;
  sound_start(full == 4 ? 1320 : 880, full == 4 ? 300 : 120);
  for (int y = 0; y < ROWS; y++)
    if (is_full[y])
      for (int x = 0; x < COLS; x++) grid[y][x] = VGA_WHITE;
  show_field();
  for (uint32_t start = TIMER_MS; TIMER_MS - start < FLASH_TIME;) sound_run();
  for (int y = ROWS - 1; y >= 0; y--)
    if (!is_full[y]) memmove(grid[to--], grid[y], COLS);
  while (to >= 0) memset(grid[to--], FREE, COLS);
  return full;
}

// The piece stays where it is, and the next one comes. False if the game is over.
static bool land(void) {
  static const uint16_t points[] = {0, 100, 300, 500, 800};
  bool above = false;
  FOR_SQUARES(i, pieces[now.kind].shape[now.turned]) {
    int x = now.x + i % 4, y = now.y + i / 4;
    if (y < 0) above = true;
    else grid[y][x] = pieces[now.kind].color;
  }
  falling = false;
  sound_start(200, 30);
  unsigned full = clear_rows();
  add_score(points[full] * level); // for the level in which they were cleared
  lines += full;
  if (level < LEVELS && lines >= level * 10) level++;
  show_score();
  if (above) {
    show_field();
    return false;
  }
  return new_piece();
}

// Plays one game. False if the player left with Esc.
static bool play(void) {
  memset(grid, FREE, sizeof grid);
  score = lines = bag_count = 0;
  level = 1;
  next = take();
  show_score();
  show_message("");
  new_piece();

  uint32_t last_fall = TIMER_MS;   // when the piece went down a row, or came in
  bool resting = false;            // it lies on something,
  uint32_t rest_start = last_fall; // since then
  int slide = LEFT;                // the key pressed last of LEFT and RIGHT,
  uint32_t slide_start = 0;        // when it moved the piece last,
  uint32_t slide_wait = 0;         // and how long until it does so again if it is held
  for (;;) {
    sound_run();
    int key = read_key();
    uint32_t time = TIMER_MS;
    bool changed = false, landed = false;
    switch (key) {
    case ESC: return false;
    case 'p':
      show_message("Paused.   P: go on   Esc: leave");
      if (!wait_for('p')) return false;
      show_message("");
      last_fall = rest_start = slide_start = TIMER_MS;
      continue;
    case KEY_LEFT:
    case KEY_RIGHT:
      slide = key == KEY_LEFT ? LEFT : RIGHT;
      changed = move(slide == LEFT ? -1 : 1, 0);
      slide_start = time;
      slide_wait = SLIDE_DELAY;
      break;
    case KEY_UP: changed = turn(); break;
    case ' ':
      while (move(0, 1)) add_score(2);
      landed = true;
      break;
    default:
      if (held[slide] && time - slide_start >= slide_wait) {
        changed = move(slide == LEFT ? -1 : 1, 0);
        slide_start = time;
        slide_wait = SLIDE_TIME;
      }
    }

    if (!landed) {
      struct piece below = now;
      below.y++;
      if (fits(below)) {
        resting = false;
        uint32_t fall_time = fall_times[level - 1];
        bool faster = held[DOWN] && fall_time > DROP_TIME;
        if (time - last_fall >= (faster ? DROP_TIME : fall_time)) {
          now = below;
          last_fall = time;
          changed = true;
          if (held[DOWN]) {
            add_score(1);
            show_score();
          }
        }
      } else if (!resting) {
        resting = true;
        rest_start = time;
      } else {
        landed = time - rest_start >= REST_TIME;
      }
    }
    if (landed) {
      if (!land()) return true;
      last_fall = TIMER_MS;
      resting = false;
    } else if (changed) {
      show_field();
    }
  }
}

void tetris_play(void) {
  memset(held, 0, sizeof held);
  show_frame();
  falling = false;
  memset(grid, FREE, sizeof grid);
  score = lines = 0;
  level = 1;
  show_score();
  show_field();
  show_message("Enter: start   Esc: leave");
  while (wait_for('\n')) {
    random_start();
    if (!play()) break;
    sound_start(160, 300);
    show_message("Game over.   Enter: again   Esc: leave");
  }
  sound_stop();
}
