package soc

import minicpu.Program
import spinal.core._
import spinal.core.sim._

// Runs programs on the whole board top level and watches only the pins, like a person at the
// board: set the switches, then read the LEDs and decode the seven-segment scan.
//   1. sw/programs/fib.S: for several switch settings n, the LEDs show n and the display fib(n).
//   2. sw/programs/led_halt.S: after the halt the display keeps FFFFAAAA with the rightmost
//      decimal point lit (the halt indicator), and the LEDs keep 0x5555.
// Needs the real core (with the placeholder core it fails on the timeout).
//
// The MMCM cannot be simulated, so the SoC runs directly on clk (useMmcm = false); the reset
// that waits for the MMCM is still there and releases two cycles after start.
object BoardTopSim extends App {
  val scanBits = 6
  val scanCycles = (1 << scanBits) + 4 // one full display scan, plus the output registers
  val maxCycles = 100000 // per check; fib(255) needs about 1300
  val coreHint = "Is the real core in hw/spinal/minicpu/Core.scala?"

  // fib(n) mod 2^32
  val fib: IndexedSeq[Long] = {
    val a = Array.fill(256)(0L)
    a(1) = 1
    for (k <- 2 until 256) a(k) = (a(k - 1) + a(k - 2)) & 0xffffffffL
    a.toIndexedSeq
  }
  assert(fib(47) == 0xb11924e1L)

  def compile(program: String) =
    Config.sim.compile(BoardTop(Program.build(program), useMmcm = false, scanBits = scanBits))

  // What a person sees on the board: (LEDs, display value, decimal points with bit 0 = rightmost).
  case class Seen(leds: Long, value: Long, dots: Int) {
    override def toString = f"LEDs 0x$leds%04x, display $value%08x, dots 0x$dots%02x"
  }

  // Watches one full scan of the display.
  def look(dut: BoardTop, cd: ClockDomain): Seen = {
    val decode: Map[Int, Int] = SevenSegment.patterns.zipWithIndex.toMap
    val digit = Array.fill[Option[Int]](8)(None)
    val dot = Array.fill(8)(false)
    for (_ <- 0 until scanCycles) {
      cd.waitSampling()
      val an = dut.io.an.toInt
      if (an != 0) {
        val left = an & 0xf
        assert(left == (an >> 4), f"an=0x$an%02x: both groups must select the same digit")
        assert(Integer.bitCount(left) == 1, f"an=0x$an%02x: more than one digit selected")
        val pos = Integer.numberOfTrailingZeros(left)
        for ((seg, group) <- Seq((dut.io.seg0.toInt, 0), (dut.io.seg1.toInt, 1))) {
          val d = decode.getOrElse(seg & 0x7f, sys.error(f"seg=0x$seg%02x is not a hex digit"))
          digit(group * 4 + pos) = Some(d)
          dot(group * 4 + pos) = (seg & 0x80) != 0
        }
      }
    }
    assert(digit.forall(_.isDefined), "not every digit was shown during one scan")
    Seen(
      leds = dut.io.led.toLong,
      value = digit.map(_.get).foldLeft(0L)((acc, d) => acc * 16 + d),
      dots = dot.foldLeft(0)((acc, b) => acc * 2 + (if (b) 1 else 0))
    )
  }

  // Looks at the board until it shows `expected`, then checks that it stays that way.
  // Returns the number of cycles it took.
  def waitFor(dut: BoardTop, cd: ClockDomain, expected: Seen, what: String): Int = {
    var seen = look(dut, cd)
    var waited = scanCycles
    while (seen != expected) {
      assert(waited < maxCycles, s"$what: after $waited cycles the board shows $seen, expected $expected. $coreHint")
      seen = look(dut, cd)
      waited += scanCycles
    }
    for (_ <- 0 until 3) {
      val again = look(dut, cd)
      assert(again == expected, s"$what: changed from $expected to $again")
    }
    waited
  }

  // 1. Fibonacci. 0 comes late: right after reset the board already shows 0, which proves nothing.
  compile("programs/fib").doSim(seed = 42) { dut =>
    val cd = ClockDomain(dut.io.clk)
    dut.io.sw #= 0
    cd.forkStimulus(period = 10)
    for (n <- Seq(1, 2, 10, 20, 47, 255, 0, 3)) {
      dut.io.sw #= n
      // fib.S never halts, so the halt dot stays off.
      val cycles = waitFor(dut, cd, Seen(leds = n, value = fib(n), dots = 0), s"fib, sw=$n")
      println(f"sw=$n%3d: LEDs $n%3d, display ${fib(n)}%08x within $cycles cycles")
    }
    println("BoardTopSim fib passed")
  }

  // 2. Halt: the values stay and the halt dot lights. The switches do not matter here.
  compile("programs/led_halt").doSim(seed = 42) { dut =>
    val cd = ClockDomain(dut.io.clk)
    dut.io.sw #= 0xff
    cd.forkStimulus(period = 10)
    val cycles = waitFor(dut, cd, Seen(leds = 0x5555, value = 0xffffaaaaL, dots = 0x01), "led_halt")
    println(s"led_halt: halted, display FFFFAAAA with the halt dot, within $cycles cycles")
    println("BoardTopSim led_halt passed")
  }

  println("BoardTopSim passed")
}
