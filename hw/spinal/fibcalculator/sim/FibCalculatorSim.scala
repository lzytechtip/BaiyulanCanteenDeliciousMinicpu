package fibcalculator

import spinal.core._
import spinal.core.sim._

object FibCalculatorSim extends App {
  Config.sim.compile(FibCalculator()).doSim(seed = 42) { dut =>
    dut.io.num #= 0
    dut.clockDomain.forkStimulus(period = 10)
    dut.clockDomain.waitSampling()

    // Monitor: on every clock edge where done is high, the result must be fib(num).
    var checks = 0
    fork {
      while (true) {
        dut.clockDomain.waitSampling()
        if (dut.io.done.toBoolean) {
          val n = dut.io.num.toInt
          val got = dut.io.fibresult.toBigInt
          assert(got == FibModel.table(n), s"num=$n: got $got, expected ${FibModel.table(n)}")
          checks += 1
        }
      }
    }

    // Sets num, waits for done and returns the number of cycles it took.
    def computeAndWait(n: Int): Int = {
      dut.io.num #= n
      dut.clockDomain.waitSampling()
      var cycles = 0
      while (!dut.io.done.toBoolean) {
        dut.clockDomain.waitSampling()
        cycles += 1
        assert(cycles <= 300, s"num=$n: done never went high")
      }
      cycles
    }

    // 1. Each n from a fresh start (num = 0 first): n cycles to finish.
    for (n <- 0 to 255) {
      computeAndWait(0)
      val cycles = computeAndWait(n)
      assert(cycles == n, s"num=$n from 0: took $cycles cycles, expected $n")
    }

    // 2. Increasing num continues from where it was: only the difference is computed.
    computeAndWait(0)
    var prev = 0
    for (n <- Seq(1, 2, 5, 10, 20, 47)) {
      val cycles = computeAndWait(n)
      assert(cycles == n - prev, s"num $prev -> $n: took $cycles cycles, expected ${n - prev}")
      prev = n
    }

    // 3. Decreasing num restarts from 0: one cycle to clear, then n cycles.
    for (n <- Seq(30, 3, 0)) {
      val cycles = computeAndWait(n)
      assert(cycles == n + 1, s"num $prev -> $n: took $cycles cycles, expected ${n + 1}")
      prev = n
    }

    // 4. Random: num changes at random times, often before the previous result is done.
    //    The monitor checks every cycle where done is high.
    for (_ <- 0 until 2000) {
      dut.io.num #= simRandom.nextInt(256)
      dut.clockDomain.waitSampling(simRandom.nextInt(60) + 1)
    }
    computeAndWait(FibModel.lastExact)

    println(s"FibCalculatorSim passed: $checks results checked against the model")
  }
}
