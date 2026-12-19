# Music from the PC for the miniCPU on the EGo1 board: the PC streams 8-bit samples over the serial
# port (sw/host/play.py), and the program moves each one into the audio FIFO, which plays 8000 a
# second.
#
#   UART (115200 baud, 8N1)  <- samples, unsigned 8-bit, 0x80 = silence
#                            -> requests: each byte the board sends asks for that many samples (64)
#   audio jack               <- the samples
#   LEDs led[7:0]            <- the last sample (flickers with the music)
#   7-segment display        <- how many samples have arrived so far, in hex
#
# Flow control: the line carries about 11520 bytes a second, more than the 8000 the audio output
# plays, so the PC must not send freely: it sends exactly as many samples as the board asked for.
# The board asks for a chunk of 64 only when the audio FIFO has room for it on top of everything
# asked for and not yet arrived ("outstanding"), so no sample ever finds the FIFO full. Several
# chunks may be on their way at once, which hides the delay of the USB link.
#
# Requests sent while nothing listens on the PC (before play.py opens the port) are lost, and the
# board would wait for them forever. So when no byte has come for a long time (2^18 rounds of the
# loop, a fraction of a second) while some are outstanding, the board forgets them and asks again.
#
# The program never stops (no halt word on purpose). Only the 13 base instructions are used; there
# is no lui, so the timeout constant is built by doubling. Peripheral addresses (README, "地址表"):
#   -2048(x0) = 0xFFFF_F800  LED register
#   -2040(x0) = 0xFFFF_F808  display register
#   -2036(x0) = 0xFFFF_F80C  UART data: lw takes the oldest received byte, sw sends the low byte
#   -2032(x0) = 0xFFFF_F810  UART status: bit 0 = a received byte is waiting, bit 1 = room to send
#   -2024(x0) = 0xFFFF_F818  audio data: sw puts the low byte into the audio FIFO as one sample
#   -2020(x0) = 0xFFFF_F81C  audio free: how many more samples the FIFO can take
#
# Registers:
#   x1   UART status
#   x2   temporary
#   x3   the sample just received
#   x4   room in the FIFO not yet promised to a request
#   x5   outstanding: samples asked for and not yet arrived
#   x6   rounds of the loop since the last byte arrived
#   x7   samples received so far
#   x10  chunk: samples asked for by one request (64)
#   x11  timeout: 2^18 rounds

        addi x10, x0, 64            # chunk = 64
        addi x11, x0, 1024          # timeout = 2^10 ...
        add  x11, x11, x11          # 2^11
        add  x11, x11, x11          # 2^12
        add  x11, x11, x11          # 2^13
        add  x11, x11, x11          # 2^14
        add  x11, x11, x11          # 2^15
        add  x11, x11, x11          # 2^16
        add  x11, x11, x11          # 2^17
        add  x11, x11, x11          # ... 2^18
        addi x5, x0, 0              # outstanding = 0
        addi x6, x0, 0              # rounds = 0
        addi x7, x0, 0              # received = 0
        sw   x7, -2040(x0)          # display shows 0

loop:   lw   x1, -2032(x0)          # UART status
        andi x2, x1, 1              # a byte waiting?
        bne  x2, x0, receive

        # Nothing arrived: count the round, and give up on the outstanding samples after too many.
        addi x6, x6, 1              # rounds = rounds + 1
        slt  x2, x6, x11            # rounds < timeout?
        bne  x2, x0, request
        addi x5, x0, 0              # timeout: forget what is outstanding, ask again
        addi x6, x0, 0
        jal  x0, request

receive:
        lw   x3, -2036(x0)          # take the sample
        sw   x3, -2024(x0)          # into the audio FIFO
        sw   x3, -2048(x0)          # LEDs show it
        addi x6, x0, 0              # rounds = 0: the PC is there
        addi x7, x7, 1              # received = received + 1
        sw   x7, -2040(x0)          # display shows the count
        addi x5, x5, -1             # outstanding = outstanding - 1
        slti x2, x5, 0              # below 0? (only after a timeout, if the old samples came after all)
        bne  x2, x0, clear
        jal  x0, request
clear:  addi x5, x0, 0

        # Ask for another chunk if the FIFO has room for it on top of what is outstanding.
request:
        lw   x4, -2020(x0)          # room in the audio FIFO
        sub  x4, x4, x5             # minus what is already on its way
        slt  x2, x4, x10            # less than a chunk?
        bne  x2, x0, loop
        andi x2, x1, 2              # room to send? (still true: nothing was sent since x1 was read)
        bne  x2, x0, send
        jal  x0, loop
send:   sw   x10, -2036(x0)         # request: "send 64 samples"
        add  x5, x5, x10            # outstanding = outstanding + 64
        jal  x0, loop
