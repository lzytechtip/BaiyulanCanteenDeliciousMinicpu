package fibcalculator

import spinal.core._
import spinal.core.sim._

// Checks the board wrapper: switch input, LEDs, the seven-segment scan and slow mode.
// FibCalculator itself is checked in FibCalculatorSim.
object FibTopSim extends App {
  val scanBits = 6
  val slowDiv = 16

  Config.sim.compile(FibTop(scanBits = scanBits, slowDiv = slowDiv)).doSim(seed = 42) { dut =>
    dut.io.sw #= 0
    dut.io.slow #= false
    dut.sysCd.forkStimulus(period = 10)

    val decode: Map[Int, Int] = FibTop.patterns.zipWithIndex.toMap

    // Watches one full scan and returns the 8 hex digits shown, as a number.
    def readDisplay(): BigInt = {
      val seen = Array.fill[Option[Int]](8)(None)
      for (_ <- 0 until (1 << scanBits) + 4) {
        dut.sysCd.waitSampling()
        val an = dut.io.an.toInt
        if (an != 0) {
          val left = an & 0xf
          assert(left == (an >> 4), f"an=0x$an%02x: both groups must select the same digit")
          assert(Integer.bitCount(left) == 1, f"an=0x$an%02x: more than one digit selected")
          val pos = Integer.numberOfTrailingZeros(left)
          for ((seg, group) <- Seq((dut.io.seg0.toInt, 0), (dut.io.seg1.toInt, 1))) {
            assert((seg & 0x80) == 0, "decimal point should be off")
            val d = decode.getOrElse(seg, sys.error(f"seg=0x$seg%02x is not a hex digit"))
            seen(group * 4 + pos) = Some(d)
          }
        }
      }
      assert(seen.forall(_.isDefined), "not every digit was shown during one scan")
      seen.map(_.get).foldLeft(BigInt(0))((acc, d) => acc * 16 + d)
    }

    def leds = dut.io.led.toInt
    def done = (leds >> 15) & 1

    // 1. Fast mode: the display shows fib(num) right away.
    for (n <- Seq(0, 1, 2, 10, 20, 47, 100, 255, 3)) {
      dut.io.sw #= n
      dut.sysCd.waitSampling(n + 10)
      assert((leds & 0xff) == n, s"num=$n: led[7:0]=${leds & 0xff}")
      assert(done == 1, s"num=$n: done LED off")
      val shown = readDisplay()
      assert(shown == FibModel.table(n), f"num=$n: display shows $shown%08x, expected ${FibModel.table(n)}%08x")
    }

    // 2. Slow mode: one step per slowDiv cycles, so 10 steps take about 10 * slowDiv cycles.
    dut.io.slow #= true
    dut.io.sw #= 0
    dut.sysCd.waitSampling(4 * slowDiv)
    assert(done == 1 && readDisplay() == 0, "slow mode: num=0 should show 0")
    dut.io.sw #= 10
    dut.sysCd.waitSampling(4) // through the switch synchronizer
    assert(done == 0, "slow mode: done should drop while counting")
    var cycles = 4
    while (done == 0) {
      dut.sysCd.waitSampling()
      cycles += 1
      assert(cycles < 20 * slowDiv, "slow mode: done never came")
    }
    assert(cycles >= 9 * slowDiv, s"slow mode: num=10 took only $cycles cycles")
    assert(readDisplay() == FibModel.table(10), "slow mode: wrong result")

    println("FibTopSim passed")
  }
}
