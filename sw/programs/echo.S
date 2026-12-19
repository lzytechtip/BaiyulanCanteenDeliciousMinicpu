# Serial echo for the miniCPU on the EGo1 board: every byte the PC sends is sent back unchanged.
#
#   UART (115200 baud, 8N1)  -> each byte received is sent back
#   LEDs led[7:0]            <- the last byte received
#   7-segment display        <- how many bytes have been received so far, in hex
#
# The program never stops (no halt word on purpose).
#
# Only the 13 base instructions are used, so there is no beq: "wait until bit set" is written as
# "if set, go on; otherwise jump back". Peripheral addresses (README, "地址表"):
#   -2048(x0) = 0xFFFF_F800  LED register
#   -2040(x0) = 0xFFFF_F808  display register
#   -2036(x0) = 0xFFFF_F80C  UART data: lw takes the oldest received byte, sw sends the low byte
#   -2032(x0) = 0xFFFF_F810  UART status: bit 0 = a received byte is waiting, bit 1 = room to send
#
# Registers:
#   x1  status bits, temporary
#   x2  the byte
#   x3  number of bytes received

        addi x3, x0, 0              # count = 0
        sw   x3, -2040(x0)          # display shows 0

wait_rx:
        lw   x1, -2032(x0)          # UART status
        andi x1, x1, 1              # bit 0: a byte is waiting?
        bne  x1, x0, receive
        jal  x0, wait_rx            # not yet: ask again

receive:
        lw   x2, -2036(x0)          # take the byte
        sw   x2, -2048(x0)          # LEDs show it
        addi x3, x3, 1              # count = count + 1
        sw   x3, -2040(x0)          # display shows the count

wait_tx:
        lw   x1, -2032(x0)          # UART status
        andi x1, x1, 2              # bit 1: room to send?
        bne  x1, x0, send
        jal  x0, wait_tx            # not yet: ask again

send:
        sw   x2, -2036(x0)          # send the byte back
        jal  x0, wait_rx
