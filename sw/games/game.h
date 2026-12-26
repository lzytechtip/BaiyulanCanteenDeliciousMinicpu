// What the games of the shell share: sound that plays while the game goes on, random numbers, and the score on
// the seven-segment display.
#ifndef GAME_H
#define GAME_H

// Starts a tone, in place of the one that still plays. It sounds only as long as sound_run is called again before
// the audio FIFO is empty (64 ms). board.h's beep() would stop the game for as long as the tone.
void sound_start(unsigned hz, unsigned ms);
void sound_run(void);
void sound_stop(void);

// Starts a new series of random numbers from the time, which is random enough right after a key press.
void random_start(void);
// A random number below n.
unsigned random_below(unsigned n);

// Shows n in decimal on the display, which by itself shows hex digits.
void display_decimal(unsigned n);

#endif
