// Songs from the PC (sw/host/music.py) over the serial port, in blocks: asks for them, keeps about two seconds
// of them in RAM, and feeds the audio FIFO.
//
// The protocol. The PC only answers; it remembers nothing between two requests. Numbers are little endian.
//   request  'R', song, block (2 bytes), 255 - the sum of these four bytes (mod 256)
//   answer   'S', song, block (2 bytes), 256 bytes of data, a, b
// The data of block n of a song are its samples 256 n to 256 n + 255, unsigned, 8000 per second. The last block is
// filled up with silence (0x80). a and b check the data: both start at 0, and for every byte a += byte, b += a
// (mod 256). "Song" LIST is the list of songs: LIST_BLOCKS blocks of 32-byte entries, each the length of a song
// in blocks (2 bytes, 0: no such song) and its title, code page 437, filled up with zeros.
//
// The board asks for blocks in order, up to 4 ahead of what has arrived. A request or answer that is lost or
// damaged leaves a gap; the blocks after it are ignored, and when the line has been quiet for a while, the board
// asks again from the gap on. So the PC may start late, or stop and come back.
#ifndef STREAM_H
#define STREAM_H

#include <stdbool.h>
#include <stdint.h>

enum { BLOCK = 256, SAMPLES_PER_SECOND = 8000 };
enum { LIST = 0xff, LIST_BLOCKS = 2, LIST_ENTRY = 32 };

// Forgets the last song and starts to load this one, `blocks` long, from block `first` on. It plays when a
// quarter of a second has arrived, unless it is held.
void stream_open(unsigned song, unsigned first, unsigned blocks);
// Moves bytes from the serial port to the buffer, and samples from there to the audio FIFO. The port's FIFO holds
// 16 bytes, so this must be called at least once per millisecond, or bytes get lost.
void stream_run(void);

// Stops the sound, or lets it go on. Loading goes on until the buffer is full.
void stream_hold(bool hold);
// 0: silent, VOLUME_MAX: as loud as the samples are.
enum { VOLUME_MAX = 16 };
void stream_volume(unsigned volume);

// Whether every block, up to the end, has arrived; whether every sample has gone to the audio FIFO.
bool stream_loaded(void);
bool stream_ended(void);
// How long it has had nothing to play, in milliseconds. 0: it has.
uint32_t stream_starved(void);
// The number of the sample that is at the audio jack now.
uint32_t stream_heard(void);
// Sample number n, from 128 before stream_heard() up to the last one that has arrived. Those not loaded since
// stream_open read as silence.
uint8_t stream_sample(uint32_t n);

#endif
