// Snake: on the VGA screen, with the keyboard. How to play: README.md, "板上操作（贪吃蛇）".
//
// The field is a grid of WIDTH x HEIGHT squares, the wall around it included. A square is two characters
// wide, which on the screen makes it square (16 x 16 pixels). Line 0 of the screen, above the field, shows the
// score and a message. Only the squares that change are drawn.
#include "snake.h"

#include <string.h>

#include "board.h"

enum { WIDTH = VGA_COLS / 2, HEIGHT = VGA_ROWS - 1, SQUARES = (WIDTH - 2) * (HEIGHT - 2) };

// What a square holds, and its colour on the screen.
enum square { FREE, WALL, BODY, HEAD, FOOD };
static const uint8_t square_color[] = {VGA_BLACK, VGA_DARK_GRAY, VGA_GREEN, VGA_YELLOW, VGA_LIGHT_RED};

// A square's number is y * STRIDE + x. A direction is what to add to it for the next square. STRIDE and RING are
// powers of two, larger than needed, because the core has no instructions to multiply and divide.
enum { STRIDE = 64, RING = 2048 };
enum { UP = -STRIDE, DOWN = STRIDE, LEFT = -1, RIGHT = 1 };

static uint8_t grid[STRIDE * HEIGHT];
static uint16_t body[RING]; // the snake's squares, a ring: from body[tail] to the head, `length` of them
static unsigned tail, length;

static int direction;          // of the last step
static int turns[2];           // the next ones, typed since: two, so that a quick U-turn is not lost
static unsigned turn_count;

static unsigned score, best;
static uint32_t random_state;

// ---- Drawing

static void set(unsigned square, enum square what) {
  grid[square] = what;
  volatile uint16_t *cell = &VGA_TEXT[square / STRIDE + 1][square % STRIDE * 2];
  cell[0] = cell[1] = VGA_CELL(' ', VGA_WHITE, square_color[what]);
}

static void show_status(const char *message) {
  char line[VGA_COLS + 1];
  int n = snprintf(line, sizeof line, " Snake   Score %u   Best %u", score, best);
  int gap = VGA_COLS - 1 - n - (int)strlen(message); // the message ends one column before the edge
  snprintf(line + n, sizeof line - n, "%*s%s ", gap, "", message);
  for (int i = 0; i < VGA_COLS; i++) VGA_TEXT[0][i] = VGA_CELL(line[i], VGA_WHITE, VGA_BLUE);

  uint32_t digits = 0; // the display shows hex digits: give it the decimal ones
  for (unsigned rest = score, shift = 0; rest; rest /= 10, shift += 4) digits |= rest % 10 << shift;
  DISPLAY = digits;
}

// ---- Sound that plays while the game goes on: `sound_run` must be called again before the audio FIFO is
// empty (64 ms). board.h's beep() would stop the game for as long as the tone.

static unsigned sound_hz, sound_left, sound_phase; // sound_left: samples still to come

static void sound_start(unsigned hz, unsigned ms) {
  sound_hz = hz;
  sound_left = ms * 8;
  sound_phase = 0;
}

static void sound_run(void) {
  while (sound_left && AUDIO_FREE) {
    sound_left--;
    AUDIO_DATA = !sound_left ? 0x80 : sound_phase < 4000 ? 0xa0 : 0x60; // it ends in the middle: silence
    sound_phase += sound_hz;
    if (sound_phase >= 8000) sound_phase -= 8000;
  }
}

// ---- The game

// A random number below n (xorshift32).
static unsigned random_below(unsigned n) {
  random_state ^= random_state << 13;
  random_state ^= random_state >> 17;
  random_state ^= random_state << 5;
  return random_state % n;
}

// Puts food on a random free square. There must be one.
static void place_food(void) {
  unsigned skip = random_below(SQUARES - length);
  for (unsigned y = 1;; y++)
    for (unsigned x = 1; x < WIDTH - 1; x++)
      if (grid[y * STRIDE + x] == FREE && skip-- == 0) {
        set(y * STRIDE + x, FOOD);
        return;
      }
}

static unsigned head(void) { return body[(tail + length - 1) % RING]; }

static void grow_to(unsigned square) {
  if (length) set(head(), BODY);
  body[(tail + length++) % RING] = (uint16_t)square;
  set(square, HEAD);
}

static void new_game(void) {
  for (unsigned y = 0; y < HEIGHT; y++)
    for (unsigned x = 0; x < WIDTH; x++)
      set(y * STRIDE + x, x == 0 || x == WIDTH - 1 || y == 0 || y == HEIGHT - 1 ? WALL : FREE);
  tail = length = score = turn_count = 0;
  direction = RIGHT;
  for (unsigned x = 0; x < 4; x++) grow_to(HEIGHT / 2 * STRIDE + WIDTH / 2 - 4 + x);
  place_food();
}

// Takes the snake one square further. False if it ran into the wall or itself, or nothing is free any more.
static bool step(void) {
  if (turn_count) {
    direction = turns[0];
    turns[0] = turns[1];
    turn_count--;
  }
  unsigned next = head() + direction;
  if (grid[next] == FOOD) {
    grow_to(next);
    score++;
    if (score > best) best = score;
    show_status("");
    if (length == SQUARES) return false;
    sound_start(880, 60);
    place_food();
    return true;
  }
  // The tail goes first: the head may move to where it was.
  unsigned last = body[tail];
  set(last, FREE);
  tail = (tail + 1) % RING;
  length--;
  if (grid[next] != FREE) return false;
  grow_to(next);
  return true;
}

static int arrow(int key) {
  return key == KEY_UP ? UP : key == KEY_DOWN ? DOWN : key == KEY_LEFT ? LEFT : key == KEY_RIGHT ? RIGHT : 0;
}

// Remembers a turn. Going on straight or straight back is none.
static void turn(int to) {
  int from = turn_count ? turns[turn_count - 1] : direction;
  if (to && to != from && to != -from && turn_count < 2) turns[turn_count++] = to;
}

// Milliseconds from one step to the next.
static uint32_t step_time(void) { return score < 45 ? 150 - 2 * score : 60; }

// Waits for a key, playing the rest of the sound: an arrow key or the space bar, which it returns, or Esc.
static int wait_key(void) {
  for (;;) {
    sound_run();
    int key = kbd_poll();
    if (key == ' ' || key == 0x1b || arrow(key)) return key;
  }
}

// Plays one game. False if the player left with Esc.
static bool play(void) {
  new_game();
  show_status("Arrow keys: go   Space: pause   Esc: leave");
  int key = wait_key();
  for (;;) { // once at the start and after every pause
    if (key == 0x1b) return false;
    turn(arrow(key));
    show_status("");
    for (uint32_t last = TIMER_MS;;) {
      sound_run();
      key = kbd_poll();
      if (key == ' ' || key == 0x1b) break;
      turn(arrow(key));
      if (TIMER_MS - last >= step_time()) {
        last = TIMER_MS;
        if (!step()) return true;
      }
    }
    if (key == ' ') {
      show_status("Paused. Space: go on   Esc: leave");
      key = wait_key();
    }
  }
}

void snake_play(void) {
  vga_clear(); // also sets the scroll position to 0, which set() and show_status() rely on
  do {
    // The time of a key press is random enough for where the food goes.
    random_state = TIMER_MS | 1;
    if (!play()) break;
    if (length == SQUARES) {
      sound_start(1320, 400);
      show_status("You win!   Space: again   Esc: leave");
    } else {
      sound_start(160, 300);
      show_status("Game over.   Space: again   Esc: leave");
    }
    int key;
    while ((key = wait_key()) != ' ' && key != 0x1b) { // not an arrow key: the player may still be steering
    }
    if (key == 0x1b) break;
  } while (true);
  sound_left = 0;
  AUDIO_DATA = 0x80;
}
