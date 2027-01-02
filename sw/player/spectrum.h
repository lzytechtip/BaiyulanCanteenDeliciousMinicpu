// How loud the music is at each pitch: a Fourier transform of 128 samples (16 ms).
#ifndef SPECTRUM_H
#define SPECTRUM_H

#include <stdint.h>

enum { WINDOW = 128, BANDS = 16, BAND_MAX = 16 };

// Looks at samples `from` to `from` + WINDOW - 1 of the stream (stream_sample). band[i] becomes the strongest
// frequency in band i, from 0 to BAND_MAX: two steps are twice as strong, BAND_MAX is a sine as loud as the samples
// can hold. The bands go from 62.5 Hz to 4000 Hz; the first six are 62.5 Hz wide, then they get wider. Returns the
// peak of the samples, 0 to 128. Calls stream_run() as it goes: it takes several milliseconds.
unsigned spectrum(uint32_t from, uint8_t band[BANDS]);

#endif
