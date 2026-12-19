# Push buttons for the miniCPU on the EGo1 board: each LED shows whether its button is held down.
#
#   buttons S0..S4     -> the button register, bit i = S<i>, 1 while pressed
#   LEDs led[4:0]      <- the buttons: led[i] lights while S<i> is held
#   7-segment display  <- the button register in hex (e.g. 00000011 while S4 and S0 are held)
#
# On the board the buttons form a cross:
#
#          S4                    bit 4 = 0x10
#      S3  S2  S0         bit 3 = 0x08   bit 2 = 0x04   bit 0 = 0x01
#          S1                    bit 1 = 0x02
#
# The program never stops (no halt word on purpose). Only the 13 base instructions are used.
# Peripheral addresses (README, "地址表"):
#   -2048(x0) = 0xFFFF_F800  LED register
#   -2040(x0) = 0xFFFF_F808  display register
#   -2028(x0) = 0xFFFF_F814  buttons: btn[4:0] in the low 5 bits, the other bits read as 0
#
# Registers:
#   x1  the buttons

loop:   lw   x1, -2028(x0)          # read the buttons
        sw   x1, -2048(x0)          # LEDs show them
        sw   x1, -2040(x0)          # so does the display
        jal  x0, loop
