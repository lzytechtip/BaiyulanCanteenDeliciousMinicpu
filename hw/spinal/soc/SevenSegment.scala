package soc

import spinal.core._
import spinal.lib._

// Drives the EGo1's 8 seven-segment digits: shows `value` as 8 hex digits, the most significant on
// the left. Same scan as fibcalculator.FibTop, which runs on the board.
//
// The 8 digits are two groups of 4 common-cathode digits. A segment lights when its bit is high,
// and a digit is on when its select bit is high (EGo1 user manual). Each group has its own segment
// lines, so both groups show one digit each at a time: digit `pos` (0 = leftmost) of both groups,
// for 2^(scanBits-2) cycles, then the next. With scanBits = 16 at 25 MHz a full scan takes 2.6 ms
// (about 380 per second), fast enough that the eye sees all 8 digits lit.
//
//   seg0, seg1  segments of the left / right group, bit order {dp, g, f, e, d, c, b, a}
//   an(0..3)    select the left group's digits K1..K4 (left to right)
//   an(4..7)    select the right group's digits K1..K4
//   dots(k)     decimal point of the digit that shows value bits 4k+3..4k (dots(0) = rightmost)
//
// scanBits is a constructor parameter only so that the simulation can use a small value.
case class SevenSegment(scanBits: Int = 16) extends Component {
  require(scanBits >= 3, "scanBits must be at least 3")

  val io = new Bundle {
    val value = in Bits (32 bits)
    val dots = in Bits (8 bits)
    val seg0, seg1 = out Bits (8 bits)
    val an = out Bits (8 bits)
  }

  val scan = Reg(UInt(scanBits bits)) init 0
  scan := scan + 1
  val pos = scan(scanBits - 1 downto scanBits - 2)

  // Digit `pos` from the left of a 4-digit group, and its decimal point.
  def digitAt(group: Bits): UInt = Vec(group.subdivideIn(4 bits).reverse.map(_.asUInt))(pos)
  def dotAt(groupDots: Bits): Bool = Vec(groupDots.asBools.reverse)(pos)

  def pattern(group: Bits, groupDots: Bits): Bits =
    dotAt(groupDots) ## SevenSegment.segments(digitAt(group))

  val select = UIntToOh(pos, 4)
  // Registered outputs: no glitches on the pins while pos changes.
  io.an := RegNext(select ## select) init 0
  io.seg0 := RegNext(pattern(io.value(31 downto 16), io.dots(7 downto 4))) init 0
  io.seg1 := RegNext(pattern(io.value(15 downto 0), io.dots(3 downto 0))) init 0
}

object SevenSegment {
  // Segment patterns {g, f, e, d, c, b, a} for hex digits 0..F (b and d in lower case).
  val patterns: Seq[Int] = Seq(
    0x3f, 0x06, 0x5b, 0x4f, 0x66, 0x6d, 0x7d, 0x07, 0x7f, 0x6f, 0x77, 0x7c, 0x39, 0x5e, 0x79, 0x71
  )

  def segments(hex: UInt): Bits = Vec(patterns.map(p => B(p, 7 bits)))(hex)
}
