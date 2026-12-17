package soc

import spinal.core._
import spinal.core.sim._

// Checks the seven-segment driver at its pins: the scan order and timing, that both groups select
// the same digit, and that decoding the segments gives back the value and the decimal points.
object SevenSegmentSim extends App {
  val scanBits = 5
  val digitCycles = 1 << (scanBits - 2) // cycles each digit position stays on

  Config.sim.compile(SevenSegment(scanBits)).doSim(seed = 42) { dut =>
    val cd = dut.clockDomain
    dut.io.value #= 0
    dut.io.dots #= 0
    cd.forkStimulus(period = 10)

    // During the reset every digit is off.
    sleep(50)
    assert(dut.io.an.toInt == 0 && dut.io.seg0.toInt == 0 && dut.io.seg1.toInt == 0, "outputs not off in reset")
    cd.waitSampling()

    val decode: Map[Int, Int] = SevenSegment.patterns.zipWithIndex.toMap

    // Watches the pins for one full scan (plus one digit, to see a complete run of each position).
    // Checks the scan and returns (value shown, decimal points shown).
    def readDisplay(): (Long, Int) = {
      val digit = Array.fill[Option[Int]](8)(None)
      val dot = Array.fill(8)(false)
      var lastPos = -1
      var run = 0
      var firstRun = true
      for (_ <- 0 until 5 * digitCycles) {
        cd.waitSampling()
        sleep(1)
        val an = dut.io.an.toInt
        val left = an & 0xf
        assert(left == (an >> 4), f"an=0x$an%02x: both groups must select the same digit")
        assert(Integer.bitCount(left) == 1, f"an=0x$an%02x: exactly one digit per group must be on")
        val pos = Integer.numberOfTrailingZeros(left)
        if (pos == lastPos) run += 1
        else {
          if (lastPos >= 0) {
            assert(pos == (lastPos + 1) % 4, s"scan went from digit $lastPos to digit $pos")
            if (!firstRun) assert(run == digitCycles, s"digit $lastPos stayed on $run cycles, expected $digitCycles")
            firstRun = false
          }
          lastPos = pos
          run = 1
        }
        for ((seg, group) <- Seq((dut.io.seg0.toInt, 0), (dut.io.seg1.toInt, 1))) {
          val d = decode.getOrElse(seg & 0x7f, sys.error(f"seg=0x$seg%02x is not a hex digit"))
          digit(group * 4 + pos) = Some(d)
          dot(group * 4 + pos) = (seg & 0x80) != 0
        }
      }
      assert(digit.forall(_.isDefined), "not every digit was shown during one scan")
      // digit(0) is the leftmost: the most significant hex digit, and dots bit 7.
      val value = digit.map(_.get).foldLeft(0L)((acc, d) => acc * 16 + d)
      val dots = dot.foldLeft(0)((acc, b) => acc * 2 + (if (b) 1 else 0))
      (value, dots)
    }

    def check(value: Long, dots: Int): Unit = {
      dut.io.value #= value
      dut.io.dots #= dots
      cd.waitSampling(2) // the outputs are registered
      val (shownValue, shownDots) = readDisplay()
      assert(shownValue == value, f"value 0x$value%08x: display shows 0x$shownValue%08x")
      assert(shownDots == dots, f"dots 0x$dots%02x: display shows 0x$shownDots%02x")
    }

    // Directed: every digit 0..F in every position, all segments, single decimal points.
    for (
      (v, d) <- Seq(
        (0x00000000L, 0x00),
        (0xffffffffL, 0xff),
        (0x01234567L, 0x01),
        (0x89abcdefL, 0x80),
        (0xfedcba98L, 0x10),
        (0x76543210L, 0x08),
        (0xb11924e1L, 0x5a)
      )
    ) check(v, d)

    // Random values.
    for (_ <- 0 until 200) check(simRandom.nextLong() & 0xffffffffL, simRandom.nextInt(256))

    println("SevenSegmentSim passed")
  }
}
