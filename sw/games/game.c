#include "game.h"

#include "board.h"

static unsigned sound_hz, sound_left, sound_phase; // sound_left: samples still to come

void sound_start(unsigned hz, unsigned ms) {
  sound_hz = hz;
  sound_left = ms * 8;
  sound_phase = 0;
}

void sound_run(void) {
  while (sound_left && AUDIO_FREE) {
    sound_left--;
    AUDIO_DATA = !sound_left ? 0x80 : sound_phase < 4000 ? 0xa0 : 0x60; // it ends in the middle: silence
    sound_phase += sound_hz;
    if (sound_phase >= 8000) sound_phase -= 8000;
  }
}

void sound_stop(void) {
  sound_left = 0;
  AUDIO_DATA = 0x80;
}

static uint32_t random_state;

void random_start(void) { random_state = TIMER_MS | 1; }

unsigned random_below(unsigned n) { // xorshift32
  random_state ^= random_state << 13;
  random_state ^= random_state >> 17;
  random_state ^= random_state << 5;
  return random_state % n;
}

void display_decimal(unsigned n) {
  uint32_t digits = 0;
  for (unsigned shift = 0; n; n /= 10, shift += 4) digits |= n % 10 << shift;
  DISPLAY = digits;
}
