# Boot code of the unified memory layout: the boot ROM at address 0, where the core starts after
# reset.
#
#   After power-up it jumps straight to the program in the RAM, which came with the bitstream.
#   After a break on the serial line (the PC held it low; see Soc.scala) it is the bootloader: it
#   receives a program over the serial port, stores it in the RAM and jumps to it.
#
# The PC's side is sw/host/load.py. All words are sent low byte first:
#
#   board -> PC   "BOOT"          ready
#   PC -> board   0x55            start; everything before it is ignored (a break leaves rubbish bytes)
#                 length          a word: size of the image in bytes, a multiple of 4, 4 up to the RAM size
#                 image           goes to the RAM from its first address on
#                 CRC             a word: CRC-32 (as in zip files) of the length and the image
#   board -> PC   "K"             all well: the program starts now
#                 "L"             the length is wrong; nothing was stored
#                 "C"             the CRC is wrong: something got lost or changed on the way
#
# After "L" or "C" it does nothing more until the next break. It has no time limits either: when the PC
# stops halfway, the next break starts over.
#
# The program finds the machine as after power-up: the RAM after the image is zero, and so are the
# peripheral registers. (The VGA text memory keeps the old text, and the timer runs on.)
#
# The display shows B007nnnn while loading, nnnn = bytes stored so far (B0080000 when
# the image fills the whole RAM), and B007EEEE after an error.
#
# There is no stack, because the image may fill the whole RAM: everything is in registers.
#   s0  the CRC so far            s3  end of the image in the RAM
#   s1  where the next word goes  s4  the display's value for s1 = 0
#   s2  the image's length, later its CRC   t0-t2  temporary
#   a0  byte sent or received     a1  word received, a2 how many of its bytes are missing
#   ra  return address of get_byte and put_byte, t3 that of get_word

        .equ UART_DATA,   -2036     # 0xFFFF_F80C
        .equ UART_STATUS, -2032     # 0xFFFF_F810
        .equ RX_VALID,    1         # its bits
        .equ TX_READY,    2
        .equ RESTARTED,   4
        .equ DISPLAY,     -2040     # 0xFFFF_F808

        .section .text.start
        .globl _start
_start:
        lw    t0, UART_STATUS(zero)
        andi  t0, t0, RESTARTED
        bnez  t0, loader
        j     _ram_start            # jal reaches +-1 MiB around the PC, so it gets there from here

loader:
        la    s1, _ram_start
        li    s4, 0xB0060000        # + 0x0001_0000, the RAM's address, = B0070000
        add   t0, s4, s1
        sw    t0, DISPLAY(zero)

        # Throw away what was received before the break.
drain:  lw    t0, UART_DATA(zero)
        lw    t0, UART_STATUS(zero)
        andi  t0, t0, RX_VALID
        bnez  t0, drain

        li    a0, 0x544F4F42        # "BOOT", first letter in the low byte
greet:  jal   ra, put_byte
        srli  a0, a0, 8
        bnez  a0, greet

sync:   jal   ra, get_byte
        li    t0, 0x55
        bne   a0, t0, sync

        # The length.
        li    s0, -1                # a CRC-32 starts with all ones
        jal   t3, get_word
        mv    s2, a1
        li    a0, 'L'
        beqz  s2, error
        andi  t0, s2, 3
        bnez  t0, error
        la    t1, _ram_end
        sub   t0, t1, s1            # size of the RAM
        bgtu  s2, t0, error

        # The image.
        add   s3, s1, s2
store:  jal   t3, get_word
        sw    a1, 0(s1)
        addi  s1, s1, 4
        add   t0, s4, s1
        sw    t0, DISPLAY(zero)
        bne   s1, s3, store

        # The CRC. get_word goes on computing s0, so keep the value from before; it ends inverted.
        not   s2, s0
        jal   t3, get_word
        li    a0, 'C'
        bne   a1, s2, error

        li    a0, 'K'
        jal   ra, put_byte

        # The rest of the RAM.
        la    t1, _ram_end
clear:  bgeu  s1, t1, start
        sw    zero, 0(s1)
        addi  s1, s1, 4
        j     clear

start:  sw    zero, DISPLAY(zero)
        j     _ram_start

        # Sends the letter in a0 and waits for the next break.
error:  jal   ra, put_byte
        li    t0, 0xB007EEEE
        sw    t0, DISPLAY(zero)
stop:   j     stop

# Sends the low byte of a0, once there is room for it.
put_byte:
        lw    t0, UART_STATUS(zero)
        andi  t0, t0, TX_READY
        beqz  t0, put_byte
        sw    a0, UART_DATA(zero)
        ret

# Waits for a byte, returns it in a0 and takes it into the CRC in s0.
get_byte:
        lw    t0, UART_STATUS(zero)
        andi  t0, t0, RX_VALID
        beqz  t0, get_byte
        lw    a0, UART_DATA(zero)

        # CRC-32, one bit at a time: shift right, and if a 1 fell out, xor with the polynomial.
        xor   s0, s0, a0
        li    t1, 8
        li    t2, 0xEDB88320
crc:    andi  t0, s0, 1
        neg   t0, t0                # all ones if the bit is 1, else 0
        and   t0, t0, t2
        srli  s0, s0, 1
        xor   s0, s0, t0
        addi  t1, t1, -1
        bnez  t1, crc
        ret

# Waits for four bytes and returns them as a word in a1, first byte lowest. Return address in t3.
get_word:
        li    a2, 4
1:      jal   ra, get_byte
        srli  a1, a1, 8             # the byte before moves down, the new one comes in at the top
        slli  a0, a0, 24
        or    a1, a1, a0
        addi  a2, a2, -1
        bnez  a2, 1b
        jr    t3
