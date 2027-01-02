#include "stream.h"

#include "board.h"

enum {
  SILENCE = 0x80,
  RING_BLOCKS = 64,  // a power of two
  RING = RING_BLOCKS * BLOCK,
  KEEP = 3,          // blocks that stay after they were played: the audio FIFO (512) and 128 samples more
  AHEAD = 4,         // blocks asked for at a time: 92 ms on the line, more than the PC takes to answer
  START = 8,         // blocks needed to start playing
  TIMEOUT = 200,     // milliseconds without a byte until the blocks are asked for again
  AUDIO_FIFO = 512
};

static uint8_t ring[RING]; // block n is in ring[n % RING_BLOCKS * BLOCK]
static uint8_t loudness[256]; // what to play for a sample, at this volume

static unsigned song, length;    // length in blocks
static unsigned arrived, asked;  // the next block to arrive, and to ask for
static uint32_t start, played;   // samples: where it was opened, and the next one for the audio FIFO
static bool held, starved;
static uint32_t starved_since, last_heard_of; // the time of the last byte or request

// The answer that is arriving.
static uint32_t header, window; // the one that is wanted, and the last 4 bytes
static int count;               // bytes after the header, -1: looking for it
static uint8_t sum_a, sum_b;
static bool good;

static void want(unsigned block) {
  arrived = block;
  header = 'S' | song << 8 | block << 16;
  window = 0;
  count = -1;
}

void stream_open(unsigned new_song, unsigned first, unsigned blocks) {
  song = new_song;
  length = blocks;
  asked = first;
  start = played = first * BLOCK;
  want(first);
  starved = true;
  starved_since = TIMER_MS;
}

void stream_hold(bool hold) { held = hold; }

void stream_volume(unsigned volume) {
  int scaled = -128 * (int)volume + VOLUME_MAX / 2; // (sample - 128) * volume, and a half to round
  for (unsigned i = 0; i < 256; i++, scaled += volume) loudness[i] = SILENCE + (scaled >> 4); // / 16
}

static void take(uint8_t byte) {
  if (count < 0) {
    window = window >> 8 | (uint32_t)byte << 24;
    if (window == header) count = sum_a = sum_b = 0;
  } else if (count < BLOCK) {
    ring[arrived % RING_BLOCKS * BLOCK + count++] = byte;
    sum_a += byte;
    sum_b += sum_a;
  } else if (count == BLOCK) {
    good = byte == sum_a;
    count++;
  } else {
    want(good && byte == sum_b ? arrived + 1 : arrived);
  }
}

static void ask(void) {
  uint8_t request[4] = {'R', song, asked, asked >> 8}, sum = 0;
  for (int i = 0; i < 4; i++) {
    uart_putc(request[i]);
    sum += request[i];
  }
  uart_putc(~sum);
  asked++;
}

void stream_run(void) {
  for (;;) {
    if (UART_STATUS & UART_RX_VALID) { // first of all: nothing else can be lost
      take(UART_DATA);
      last_heard_of = TIMER_MS;
    } else if (!held && !starved && AUDIO_FREE) {
      if (played == arrived * BLOCK) {
        if (played == length * BLOCK) break;
        starved = true;
        starved_since = TIMER_MS;
        break;
      }
      AUDIO_DATA = loudness[ring[played++ % RING]];
    } else {
      break;
    }
  }
  if (starved && (arrived == length || arrived - played / BLOCK >= START)) starved = false;

  if (asked < length && asked - arrived < AHEAD && asked - played / BLOCK < RING_BLOCKS - KEEP) {
    ask(); // one at a time: the port's FIFO has room for three
    last_heard_of = TIMER_MS;
  } else if (asked != arrived && TIMER_MS - last_heard_of >= TIMEOUT) {
    asked = arrived;
    want(arrived);
  }
}

bool stream_loaded(void) { return arrived == length; }
bool stream_ended(void) { return played == length * BLOCK; }
uint32_t stream_starved(void) { return starved ? TIMER_MS - starved_since + 1 : 0; }

uint32_t stream_heard(void) {
  uint32_t waiting = AUDIO_FIFO - AUDIO_FREE;
  return played - start > waiting ? played - waiting : start;
}

uint8_t stream_sample(uint32_t n) {
  return n - start < arrived * BLOCK - start ? ring[n % RING] : SILENCE; // also if n is before start
}
