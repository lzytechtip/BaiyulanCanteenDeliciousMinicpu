// The music player: the songs are on the PC, everything else is here. How to use it: README.md, "板上操作（音乐
// 播放器）".
//
// The serial port needs stream_run() at least every millisecond, so whatever draws does it in small pieces.
#include "music.h"

#include <string.h>

#include "board.h"
#include "spectrum.h"
#include "stream.h"

enum { SONGS = 12, TITLE = LIST_ENTRY - 2 };
enum { ESC = 0x1b, NONE = -1 };
enum { FRAME_TIME = 50 };                          // milliseconds from one picture to the next
enum { SEEK = 5 * SAMPLES_PER_SECOND / BLOCK };    // blocks, a little less than 5 seconds
enum { PATIENCE = 1000 };                          // milliseconds without music until it says that the PC is missing

// Where things are on the screen, in characters.
enum {
  LEFT = 8, WIDTH = VGA_COLS - 2 * LEFT,
  NOW_LINE = 2, BAR_LINE = 3, VOLUME_LEFT = LEFT + WIDTH - VOLUME_MAX,
  BANDS_LINE = 5, BANDS_HEIGHT = BAND_MAX / 2, BAND_WIDTH = WIDTH / BANDS, // two steps per character
  LIST_LINE = 15, KEYS_LINE = 28,
  BAR_LEFT = LEFT + 6, BAR_WIDTH = WIDTH - 12      // room for the times on both sides
};
enum { BLOCK_FULL = 0xdb, BLOCK_LOWER = 0xdc, BLOCK_LIGHT = 0xb0, NOTE = 0x0e }; // characters

static struct {
  unsigned blocks;
  char title[TITLE + 1];
} songs[SONGS];
static int count;          // how many there are, 0 until the list has come
static int chosen, playing; // the line with the bar in the list, and the song that plays, or NONE
static bool paused;
static unsigned volume = VOLUME_MAX / 2;

// ---- Drawing

static void show(int line, int column, int width, uint8_t color, const char *text) {
  for (int i = 0; i < width; i++) VGA_TEXT[line][column + i] = color << 8 | (*text ? (uint8_t)*text++ : ' ');
  stream_run();
}
enum { PLAIN = VGA_LIGHT_GRAY, BRIGHT = VGA_WHITE, DIM = VGA_DARK_GRAY, TITLE_BAR = VGA_WHITE | VGA_BLUE << 4,
       CHOSEN = VGA_BLACK | VGA_LIGHT_GRAY << 4, PLAYING = VGA_LIGHT_GREEN };

// m:ss
static void show_time(int line, int column, uint8_t color, unsigned seconds) {
  char text[7];
  snprintf(text, sizeof text, "%2u:%02u", seconds / 60 % 100, seconds % 60);
  show(line, column, 5, color, text);
}
static unsigned seconds_of(unsigned blocks) { return blocks * 4 / (SAMPLES_PER_SECOND / (BLOCK / 4)); }

static void show_status(void) {
  static const char *shown;
  const char *status = !count                          ? "Waiting for the PC"
                       : playing == NONE               ? "Choose a song"
                       : paused                        ? "Paused"
                       : stream_starved() > PATIENCE   ? "Waiting for the PC"
                                                       : "Playing";
  if (status == shown && count) return;
  shown = status;
  char text[21];
  snprintf(text, sizeof text, "%20s", status);
  show(0, VGA_COLS - 21, 20, TITLE_BAR, text);
}

static void show_song(int i) {
  uint8_t color = i == chosen ? CHOSEN : i == playing ? PLAYING : PLAIN;
  if (i >= count) color = PLAIN;
  show(LIST_LINE + i, LEFT, WIDTH, color, "");
  if (i >= count) return;
  show(LIST_LINE + i, LEFT + 3, TITLE, color, songs[i].title);
  show_time(LIST_LINE + i, LEFT + WIDTH - 6, color, seconds_of(songs[i].blocks));
  if (i == playing) VGA_TEXT[LIST_LINE + i][LEFT + 1] = color << 8 | NOTE;
}

static void choose(int i) {
  int before = chosen;
  chosen = i;
  show_song(before);
  show_song(chosen);
}

static void show_volume(void) {
  show(NOW_LINE, VOLUME_LEFT - 7, 6, DIM, "Volume");
  for (unsigned i = 0; i < VOLUME_MAX; i++)
    VGA_TEXT[NOW_LINE][VOLUME_LEFT + i] =
        i < volume ? VGA_CELL(BLOCK_LOWER, VGA_LIGHT_CYAN, VGA_BLACK) : VGA_CELL(BLOCK_LOWER, VGA_DARK_GRAY, VGA_BLACK);
}

// The time that has been played, on the screen and the eight digits (mmss of the song, mmss of its length).
static int progress_of; // the song whose progress the screen shows, or NONE
static void show_progress(void) {
  static unsigned shown_second, shown_cells;
  unsigned block = stream_heard() / BLOCK, blocks = songs[playing].blocks;
  unsigned second = seconds_of(block), cells = block * BAR_WIDTH / blocks;
  bool all = playing != progress_of;
  if (all || second != shown_second) {
    show_time(BAR_LINE, LEFT, BRIGHT, second);
    unsigned total = seconds_of(blocks);
    char digits[9];
    snprintf(digits, sizeof digits, "%02u%02u%02u%02u", second / 60 % 100, second % 60, total / 60 % 100, total % 60);
    uint32_t value = 0;
    for (int i = 0; i < 8; i++) value = value << 4 | (digits[i] & 0xf);
    DISPLAY = value;
    if (all) show_time(BAR_LINE, LEFT + WIDTH - 5, PLAIN, total);
    stream_run();
  }
  if (all || cells != shown_cells)
    for (unsigned i = 0; i < BAR_WIDTH; i++)
      VGA_TEXT[BAR_LINE][BAR_LEFT + i] =
          i <= cells ? VGA_CELL(BLOCK_FULL, VGA_LIGHT_GREEN, VGA_BLACK) : VGA_CELL(BLOCK_LIGHT, VGA_DARK_GRAY, VGA_BLACK);
  progress_of = playing;
  shown_second = second;
  shown_cells = cells;
  stream_run();
}

// The bars, and the LEDs as a level meter. They rise at once and fall step by step.
static void show_music(void) {
  static uint8_t height[BANDS];
  static unsigned lit;
  uint8_t band[BANDS] = {0};
  unsigned peak = 0;
  if (playing != NONE && !paused && !stream_starved()) peak = spectrum(stream_heard() - WINDOW, band);

  for (unsigned i = 0; i < BANDS; i++) {
    height[i] = band[i] >= height[i] ? band[i] : height[i] - 1;
    for (unsigned row = 0; row < BANDS_HEIGHT; row++) {
      unsigned under = 2 * (BANDS_HEIGHT - 1 - row); // steps below this row
      uint8_t c = height[i] > under + 1 ? BLOCK_FULL : height[i] > under ? BLOCK_LOWER : ' ';
      uint8_t color = row < 2 ? VGA_LIGHT_RED : row < 4 ? VGA_YELLOW : VGA_LIGHT_GREEN;
      for (unsigned x = 0; x < BAND_WIDTH - 1; x++)
        VGA_TEXT[BANDS_LINE + row][LEFT + i * BAND_WIDTH + x] = VGA_CELL(c, color, VGA_BLACK);
    }
    stream_run();
  }
  unsigned level = (peak + 7) / 8;
  lit = level >= lit ? level : lit - 1;
  LED = (1u << lit) - 1;
}

// ---- The songs

// Takes the list, once it has arrived.
static void read_list(void) {
  for (int i = 0; i < SONGS; i++) {
    uint8_t entry[LIST_ENTRY];
    for (int k = 0; k < LIST_ENTRY; k++) entry[k] = stream_sample(i * LIST_ENTRY + k);
    unsigned blocks = entry[0] | entry[1] << 8;
    if (!blocks) break;
    songs[i].blocks = blocks;
    memcpy(songs[i].title, entry + 2, TITLE);
    count = i + 1;
  }
  for (int i = 0; i < SONGS; i++) show_song(i);
}

static void play_from(unsigned block) {
  stream_open(playing, block, songs[playing].blocks);
  stream_hold(paused);
}

static void play(int song) {
  int before = playing;
  playing = song;
  paused = false;
  play_from(0);
  if (before != NONE) show_song(before);
  if (chosen == before) choose(song); // unless the bar has been moved away
  else show_song(song);
  show(NOW_LINE, LEFT, TITLE, VGA_YELLOW, songs[song].title);
}

static void seek(int blocks) {
  int to = (int)(stream_heard() / BLOCK) + blocks, end = songs[playing].blocks - 1;
  play_from(to < 0 ? 0 : to > end ? end : to);
}

static void press(int key) {
  switch (key) {
  case '+': case '=':
    if (volume < VOLUME_MAX) volume++;
    break;
  case '-': case '_':
    if (volume > 0) volume--;
    break;
  }
  stream_volume(volume);
  show_volume();
  if (!count) return;

  int last = count - 1;
  switch (key) {
  case KEY_UP: choose(chosen ? chosen - 1 : last); break;
  case KEY_DOWN: choose(chosen < last ? chosen + 1 : 0); break;
  case '\n': play(chosen); break;
  }
  if (playing == NONE) return;
  switch (key) {
  case ' ':
    paused = !paused;
    stream_hold(paused);
    break;
  case KEY_LEFT: seek(-SEEK); break;
  case KEY_RIGHT: seek(SEEK); break;
  case 'n': case 'N': play(playing < last ? playing + 1 : 0); break;
  case 'p': case 'P': play(playing ? playing - 1 : last); break;
  }
}

void music_play(void) {
  vga_clear(); // also sets the scroll position to 0
  count = chosen = 0;
  playing = progress_of = NONE;
  paused = false;
  stream_open(LIST, 0, LIST_BLOCKS);
  stream_hold(true); // it is not music
  stream_volume(volume);

  show(0, 0, VGA_COLS, TITLE_BAR, " Music");
  show(NOW_LINE, LEFT, TITLE, DIM, "No song");
  show_volume();
  show(LIST_LINE, LEFT, WIDTH, PLAIN, "On the PC, run:  python sw/host/music.py PORT SONG...");
  show(KEYS_LINE, LEFT, WIDTH, DIM, "Up, Down, Enter: choose   Space: pause   N, P: next, previous");
  show(KEYS_LINE + 1, LEFT, WIDTH, DIM, "Left, Right: 5 seconds    +, -: volume   Esc: leave");
  show_status();

  for (uint32_t last = TIMER_MS;;) {
    stream_run();
    int key = kbd_poll();
    if (key == ESC) break;
    if (key >= 0) press(key);

    if (!count && stream_loaded()) read_list();
    if (playing != NONE && stream_ended()) play(playing < count - 1 ? playing + 1 : 0);
    if (TIMER_MS - last >= FRAME_TIME) {
      last = TIMER_MS;
      show_status();
      if (playing != NONE) show_progress();
      show_music();
    }
  }
  while (!AUDIO_FREE) {
  }
  AUDIO_DATA = 0x80;
  LED = 0;
  DISPLAY = 0;
}
