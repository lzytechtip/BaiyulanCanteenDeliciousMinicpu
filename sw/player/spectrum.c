#include "spectrum.h"

#include "stream.h"

enum { HALF = WINDOW / 2, QUARTER = WINDOW / 4 };

// 128 sin(2 pi k / WINDOW), up to a quarter turn.
static const uint8_t sines[QUARTER + 1] = {0,  6,  13, 19, 25,  31,  37,  43,  49,  55,  60,  66,  71,  76,  81,  86, 91,
                                           95, 99, 103, 106, 110, 113, 116, 118, 121, 122, 124, 126, 127, 127, 128, 128};

// Band i is the frequencies first[i] to first[i + 1] - 1, in steps of 62.5 Hz.
static const uint8_t first[BANDS + 1] = {1, 2, 3, 4, 5, 6, 7, 9, 11, 14, 18, 23, 29, 36, 44, 53, 64};

static int16_t re[WINDOW], im[WINDOW];

// value * factor / 128. The core has no multiplier. This takes one step per bit of the factor, at most 8; the
// compiler's own multiplication takes 32 if it happens to step through a negative value.
static int scale(int value, unsigned factor) {
  int product = 0;
  for (; factor; factor >>= 1, value <<= 1)
    if (factor & 1) product += value;
  return product >> 7;
}

static int magnitude(int x) { return x < 0 ? -x : x; }

// The transform in place. re and im must hold the samples in the order of their bit-reversed numbers.
static void transform(void) {
  for (unsigned half = 1, step = HALF; half < WINDOW; half *= 2, step /= 2) {
    for (unsigned j = 0, turn = 0; j < half; j++, turn += step) { // turn: the angle, WINDOW is a full one
      bool back = turn > QUARTER; // the cosine is negative
      unsigned sine = sines[back ? HALF - turn : turn];
      unsigned cosine = sines[back ? turn - QUARTER : QUARTER - turn];
      for (unsigned a = j; a < WINDOW; a += 2 * half) {
        unsigned b = a + half;
        int x = re[b], y = im[b];
        if (turn) {
          int cx = scale(x, cosine), cy = scale(y, cosine);
          int sx = scale(x, sine), sy = scale(y, sine);
          x = (back ? -cx : cx) + sy;
          y = (back ? -cy : cy) - sx;
        }
        re[b] = re[a] - x;
        im[b] = im[a] - y;
        re[a] += x;
        im[a] += y;
        if (b % 4 == 3) stream_run();
      }
      stream_run();
    }
  }
}

// Twice the logarithm to base 2, rounded down: 1.4 counts as the root of 2.
static int log_steps(unsigned x) {
  int n = 0;
  while (x >> (n + 1)) n++;
  return 2 * n + (5 * x >= 7u << n);
}

unsigned spectrum(uint32_t from, uint8_t band[BANDS]) {
  int peak = 0;
  unsigned reversed = 0;
  for (unsigned i = 0; i < WINDOW; i++) {
    int sample = stream_sample(from + i) - 0x80;
    if (magnitude(sample) > peak) peak = magnitude(sample);
    re[reversed] = (int16_t)sample;
    im[reversed] = 0;
    unsigned bit = HALF; // add 1 from the other end
    while (reversed & bit) {
      reversed ^= bit;
      bit >>= 1;
    }
    reversed |= bit;
    if (i % 32 == 0) stream_run();
  }
  transform();

  for (unsigned i = 0; i < BANDS; i++) {
    unsigned strongest = 1;
    for (unsigned k = first[i]; k < first[i + 1]; k++) {
      // A quarter of each neighbour taken away: as if the samples had been faded in and out (a Hann window), so
      // that a tone does not spill over the whole spectrum.
      int x = magnitude((2 * re[k] - re[k - 1] - re[k + 1]) >> 2);
      int y = magnitude((2 * im[k] - im[k - 1] - im[k + 1]) >> 2);
      unsigned size = x > y ? x + y / 2 : y + x / 2; // about the length of (x, y)
      if (size > strongest) strongest = size;
    }
    int steps = log_steps(strongest) - 8; // the loudest sine gives 64 * 127 / 2, almost 2^12
    band[i] = steps < 0 ? 0 : steps > BAND_MAX ? BAND_MAX : steps;
    stream_run();
  }
  return peak;
}
