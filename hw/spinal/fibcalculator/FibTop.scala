package fibcalculator

import spinal.core._
import spinal.lib._

// Board top level for the EGo1 (xc7a35tcsg324-1). Pins are in hw/vivado/fibcalculator/FibTop.xdc.
//
//   sw[7:0]  slide switches -> num, bit order of the official EGo1.xdc (sw[0] = pin P5)
//   slow     DIP switch 1             -> when on, the calculator takes one step every slowDiv
//                                        cycles (4 per second at 100 MHz), so the counting is visible
//   led[7:0]                          <- num
//   led[15]                           <- done
//   8 seven-segment digits            <- fibresult in hex, most significant digit on the left
//
// There is no reset input: registers start from their init values when the FPGA is configured
// (BOOT reset), and the calculator restarts by itself whenever num goes down.
//
// scanBits and slowDiv only exist so the simulation can use small values.
case class FibTop(scanBits: Int = 18, slowDiv: Int = 25000000) extends Component {
  val io = new Bundle {
    val clk = in Bool ()
    val sw = in Bits (8 bits)
    val slow = in Bool ()
    val led = out Bits (16 bits)
    // Common cathode: a segment lights when its bit is high. Bit order {dp, g, f, e, d, c, b, a}.
    // seg0 drives the left group of 4 digits, seg1 the right group.
    val seg0, seg1 = out Bits (8 bits)
    // Digit select, high enables. an(0..3): left group K1..K4, an(4..7): right group K1..K4.
    val an = out Bits (8 bits)
  }
  noIoPrefix()

  val sysCd = ClockDomain(
    clock = io.clk,
    frequency = FixedFrequency(100 MHz),
    config = ClockDomainConfig(resetKind = BOOT)
  )

  val sys = new ClockingArea(sysCd) {
    // The switches are asynchronous to the clock: two flip-flops before use.
    val num = BufferCC(io.sw.asUInt, init = U(0, 8 bits))
    val slow = BufferCC(io.slow, init = False)

    val slowTick = Counter(slowDiv, inc = True)
    val step = !slow || slowTick.willOverflow

    // FibCalculator is unchanged: in slow mode its clock is gated by a clock enable.
    val calc = new ClockEnableArea(step) {
      val fib = FibCalculator()
    }
    calc.fib.io.num := num

    io.led := calc.fib.io.done ## B(0, 7 bits) ## num.asBits

    // Display scan: both groups show digit `pos` (0 = leftmost) at the same time,
    // 2^(scanBits-2) cycles per digit. With scanBits = 18 that is ~380 Hz per full scan.
    val scan = Reg(UInt(scanBits bits)) init 0
    scan := scan + 1
    val pos = scan(scanBits - 1 downto scanBits - 2)

    val result = calc.fib.io.fibresult
    def digitAt(v: UInt): UInt = Vec(v.subdivideIn(4 bits).reverse)(pos)

    val select = UIntToOh(pos, 4)
    io.an := RegNext(select ## select) init 0
    io.seg0 := RegNext(FibTop.segments(digitAt(result(31 downto 16)))) init 0
    io.seg1 := RegNext(FibTop.segments(digitAt(result(15 downto 0)))) init 0
  }
}

object FibTop {
  // Segment patterns {g, f, e, d, c, b, a} for hex digits 0..F (b and d in lower case).
  val patterns: Seq[Int] = Seq(
    0x3f, 0x06, 0x5b, 0x4f, 0x66, 0x6d, 0x7d, 0x07,
    0x7f, 0x6f, 0x77, 0x7c, 0x39, 0x5e, 0x79, 0x71
  )

  def segments(hex: UInt): Bits = {
    val table = Vec(patterns.map(p => B(p, 7 bits)))
    False ## table(hex) // decimal point off
  }
}

object FibTopVerilog extends App {
  Config.spinal.generateVerilog(FibTop())
}
