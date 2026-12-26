package soc

import spinal.core.sim._

// The keyboard's end of the PS/2 wires in simulation. Times are in simulation time units; `bitTime` is
// one period of the PS/2 clock. Used by Ps2PortSim and BoardTopSim.
object Ps2Keyboard {
  // Nothing sent: both wires high.
  def idle(pins: Ps2Pins): Unit = {
    pins.clk #= true
    pins.data #= true
  }

  // Sends one byte. The other parameters make frames that a real keyboard does not send:
  //   parityError  the wrong parity bit
  //   stopBit      the level of the stop bit
  //   bits         stop after this many of the 11 bits
  //   glitch       a pulse of the opposite level, this long, in the middle of every clock level
  def send(
      pins: Ps2Pins,
      byte: Int,
      bitTime: Long,
      parityError: Boolean = false,
      stopBit: Boolean = true,
      bits: Int = 11,
      glitch: Long = 0
  ): Unit = {
    val parity = (Integer.bitCount(byte) % 2 == 0) != parityError // odd parity
    val frame = Seq(false) ++ (0 until 8).map(i => (byte >> i & 1) == 1) ++ Seq(parity, stopBit)
    // Holds the clock at `level` for `time`, with the glitch in the middle.
    def clock(level: Boolean, time: Long): Unit = {
      pins.clk #= level
      if (glitch == 0) sleep(time)
      else {
        sleep((time - glitch) / 2)
        pins.clk #= !level
        sleep(glitch)
        pins.clk #= level
        sleep(time - glitch - (time - glitch) / 2)
      }
    }
    for (bit <- frame.take(bits)) {
      pins.data #= bit // while the clock is high
      clock(true, bitTime / 4)
      clock(false, bitTime / 2)
      clock(true, bitTime / 4)
    }
    pins.data #= true
    sleep(bitTime)
  }

  // The scan codes of a US keyboard in scan code set 3, which is what the EGo1's PIC24
  // sends (seen on the board: Caps Lock 0x14, \ 0x5C, F1 0x07), row by row. Shift gives the second character.
  private val rows: Seq[(String, String, Seq[Int])] = Seq(
    (
      "`1234567890-=",
      "~!@#$%^&*()_+",
      Seq(0x0e, 0x16, 0x1e, 0x26, 0x25, 0x2e, 0x36, 0x3d, 0x3e, 0x46, 0x45, 0x4e, 0x55)
    ),
    (
      "qwertyuiop[]\\",
      "QWERTYUIOP{}|",
      Seq(0x15, 0x1d, 0x24, 0x2d, 0x2c, 0x35, 0x3c, 0x43, 0x44, 0x4d, 0x54, 0x5b, 0x5c)
    ),
    ("asdfghjkl;'", "ASDFGHJKL:\"", Seq(0x1c, 0x1b, 0x23, 0x2b, 0x34, 0x33, 0x3b, 0x42, 0x4b, 0x4c, 0x52)),
    ("zxcvbnm,./", "ZXCVBNM<>?", Seq(0x1a, 0x22, 0x21, 0x2a, 0x32, 0x31, 0x3a, 0x41, 0x49, 0x4a)),
    (" \n\b\t", "", Seq(0x29, 0x5a, 0x66, 0x0d))
  )
  // For each character: its key, and whether Shift is needed.
  val keyOf: Map[Char, (Int, Boolean)] = rows.flatMap { case (plain, shifted, codes) =>
    plain.zip(codes).map { case (c, code) => c -> (code, false) } ++
      shifted.zip(codes).map { case (c, code) => c -> (code, true) }
  }.toMap

  val leftShift = 0x12
  val rightShift = 0x59
  val capsLock = 0x14
  val leftCtrl = 0x11
  val rightCtrl = 0x58

  // The bytes a key sends when it goes down and when it is let go.
  def press(code: Int): Seq[Int] = Seq(code)
  def release(code: Int): Seq[Int] = Seq(0xf0, code)
  def tap(code: Int): Seq[Int] = press(code) ++ release(code)

  // The bytes of typing `text`, with the given Shift key where one is needed.
  def typing(text: String, shift: Int = leftShift): Seq[Int] = text.flatMap { c =>
    val (code, shifted) = keyOf(c)
    if (shifted) press(shift) ++ tap(code) ++ release(shift) else tap(code)
  }
}
