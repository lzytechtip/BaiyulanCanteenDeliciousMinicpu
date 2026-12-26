package soc

import spinal.core._
import spinal.core.sim._

// Checks MsTimer every cycle: n cycles after the reset it shows n / cyclesPerMs. For the board's divider, and
// for small ones, a power of two among them. Then the step from 2^32 - 1 to 0.
object MsTimerSim extends App {
  val board = MsTimer.cyclesPerMs(BoardTop.socFrequency)
  assert(board == 25000, s"$board cycles per millisecond at 25 MHz")

  for (divider <- Seq(2, 7, 16, board))
    Config.sim
      .compile {
        val timer = MsTimer(divider)
        timer.ms.simPublic()
        timer
      }
      .doSim(seed = 42) { dut =>
        val cd = dut.clockDomain
        cd.forkStimulus(period = 10)
        cd.waitSampling() // the first edge after the reset: from here on it counts
        for (n <- 0 until 5 * divider + 3) {
          assert(dut.io.ms.toLong == n / divider, s"divider $divider, cycle $n: the timer shows ${dut.io.ms.toLong}")
          cd.waitSampling()
        }
        dut.ms #= 0xffffffffL
        cd.waitSampling(2)
        val last = dut.io.ms.toLong
        cd.waitSampling(divider)
        val next = dut.io.ms.toLong
        assert(Set((0xffffffffL, 0L), (0L, 1L)).contains((last, next)), s"divider $divider: $next after $last")
        println(s"MsTimerSim passed with $divider cycles per millisecond")
      }
  println("MsTimerSim passed")
}
