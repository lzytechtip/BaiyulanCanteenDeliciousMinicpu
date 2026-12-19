# A tone on the audio jack for the miniCPU on the EGo1 board: a sawtooth wave whose pitch is set by
# the switches.
#
#   switches sw[7:0]  -> step: the pitch is 62.5 Hz * step (sw = 7: 437.5 Hz, sw = 8: 500 Hz, 0: silence)
#   LEDs led[7:0]     <- the step
#   audio jack        <- the sawtooth, 8000 samples per second, at half the full volume
#
# How: a phase counter goes up by `step` for every sample. Its low 7 bits climb from 0 to 127 and
# wrap around: one period of the sawtooth every 128 / step samples, so 8000 * step / 128 times a
# second. Adding 64 centres the wave on 0x80 (silence), between 64 and 191.
#
# The audio output plays one sample every 1/8000 s from its FIFO, so the program only keeps the
# FIFO from running empty: whenever there is room, it writes the next sample. Nothing else times it.
#
# The program never stops (no halt word on purpose). Only the 13 base instructions are used.
# Peripheral addresses (README, "地址表"):
#   -2048(x0) = 0xFFFF_F800  LED register
#   -2044(x0) = 0xFFFF_F804  switches
#   -2024(x0) = 0xFFFF_F818  audio data: sw puts the low byte into the audio FIFO as one sample
#   -2020(x0) = 0xFFFF_F81C  audio free: how many more samples the FIFO can take (0 = full)
#
# Registers:
#   x1  room in the FIFO
#   x2  phase
#   x3  step, from the switches
#   x4  the sample

        addi x2, x0, 0              # phase = 0

wait:   lw   x1, -2020(x0)          # room in the audio FIFO?
        bne  x1, x0, put
        jal  x0, wait               # full: ask again

put:    lw   x3, -2044(x0)          # step = switches
        sw   x3, -2048(x0)          # LEDs show it
        add  x2, x2, x3             # phase = phase + step
        andi x4, x2, 127            # low 7 bits: 0..127
        addi x4, x4, 64             # centred on 0x80: 64..191
        sw   x4, -2024(x0)          # one sample into the FIFO
        jal  x0, wait
