// The board's peripheral registers, for C programs (sw/c/). Addresses and behavior: README.md,
// section "地址表". The serial port is also stdin, stdout and stderr (board.c), so printf writes to
// it and getchar reads from it.
#ifndef BOARD_H
#define BOARD_H

#include <stdint.h>

#define BOARD_REG(addr) (*(volatile uint32_t *)(addr))

#define LED          BOARD_REG(0xFFFFF800u) // write: the low 16 bits light led[15:0]
#define SWITCHES     BOARD_REG(0xFFFFF804u) // read only: sw[7:0]
#define DISPLAY      BOARD_REG(0xFFFFF808u) // write: shown in hex on the 8 digits
#define UART_DATA    BOARD_REG(0xFFFFF80Cu) // write: send a byte; read: take a received byte
#define UART_STATUS  BOARD_REG(0xFFFFF810u) // read only: UART_RX_VALID, UART_TX_READY
#define BUTTONS      BOARD_REG(0xFFFFF814u) // read only: btn[4:0], 1 while held
#define AUDIO_DATA   BOARD_REG(0xFFFFF818u) // write: one 8-bit sample into the audio FIFO
#define AUDIO_FREE   BOARD_REG(0xFFFFF81Cu) // read only: room left in the audio FIFO

#define UART_RX_VALID (1u << 0)
#define UART_TX_READY (1u << 1)

// Sends one byte, waiting until the UART can take it.
void uart_putc(char c);
// Waits for a byte from the UART and returns it.
char uart_getc(void);

#endif
