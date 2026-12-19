package soc

import spinal.core._
import spinal.core.sim._

import scala.collection.mutable

// Checks AudioPwm on its own. Every cycle the pin, `free` and `samples.ready` are compared with
// AudioPwmModel. Independently of the model, a monitor measures every high pulse on the pin: its
// length is the level being played, so the pulses show which samples came out and in what order.
//
//   1. Directed: a few samples pushed into the empty FIFO come out on the pin in order, each for a
//      whole number of PWM periods close to sampleDivider / 256, then the last one stays.
//   2. Full FIFO: the FIFO takes `depth` samples, refuses the rest, and plays the ones it took.
//   3. Random: pushes faster and slower than the sample rate, so the FIFO fills and runs empty.
//
// Runs with several sizes: one sample per PWM period (the fastest allowed), a divider that is no
// multiple of 256, and the board's values.
object AudioPwmSim extends App {
  import AudioPwm.pwmPeriod

  for ((divider, depth, randomCycles) <- Seq((256, 4, 50000), (700, 16, 200000), (3125, 512, 400000))) {
    val where = s"sampleDivider $divider, depth $depth"
    Config.sim
      .compile {
        val dut = AudioPwm(divider, depth)
        dut.pwmCounter.simPublic()
        dut
      }
      .doSim(seed = 42) { dut =>
        val cd = dut.clockDomain
        dut.io.samples.valid #= false
        dut.io.samples.payload #= 0
        cd.forkStimulus(period = 10)
        cd.waitSampling()
        sleep(1)
        val model = new AudioPwmModel(divider, depth, elapsed = dut.pwmCounter.toInt)

        // Lengths of the high pulses on the pin, oldest first.
        val pulses = mutable.ArrayBuffer[Int]()
        var high = 0

        // One clock cycle, offering `sample` (or nothing): checks the outputs in the middle of the
        // cycle, then does the clock edge in the DUT and in the model.
        def cycle(sample: Option[Int] = None): Unit = {
          dut.io.samples.valid #= sample.isDefined
          dut.io.samples.payload #= sample.fold(simRandom.nextInt(256): Int)(s => s) // don't-care when not valid
          sleep(1)
          val pwm = dut.io.pwm.toBoolean
          assert(pwm == model.pwm, s"$where: pin is $pwm, expected ${model.pwm}")
          assert(dut.io.free.toInt == model.free, s"$where: free = ${dut.io.free.toInt}, expected ${model.free}")
          assert(dut.io.samples.ready.toBoolean == model.ready, s"$where: samples.ready is wrong")
          if (pwm) high += 1
          else if (high > 0) { pulses += high; high = 0 }
          cd.waitSampling()
          model.step(sample)
        }
        def idle(cycles: Int): Unit = for (_ <- 0 until cycles) cycle()

        // The pulses since `from`, with repeats of one level folded into one entry with a count.
        def runs(from: Int): Seq[(Int, Int)] =
          pulses
            .drop(from)
            .foldLeft(List.empty[(Int, Int)]) {
              case ((v, n) :: rest, p) if v == p => (v, n + 1) :: rest
              case (acc, p)                      => (p, 1) :: acc
            }
            .reverse

        // A sample lasts sampleDivider / 256 periods, rounded down or up.
        val minPeriods = divider / pwmPeriod
        val maxPeriods = (divider + pwmPeriod - 1) / pwmPeriod

        // 1. Before any sample the level is 0x80. Then a few samples (no 0: a level of 0 makes no
        //    pulse; no two equal in a row, so each shows as its own run) come out in order.
        idle(4 * pwmPeriod)
        val start = pulses.size
        val samples = Seq(1, 2, 3, 0x7f, 0x81, 0xc8, 0xfe, 0xff, 0x40, 0x10).take(depth) // all fit in the FIFO
        // (The first pulse may have begun before the monitor did.)
        assert(model.level == 0x80 && pulses.drop(1).forall(_ == 0x80), s"$where: the level does not start at 0x80")
        for (s <- samples) cycle(Some(s))
        idle((samples.size + 3) * maxPeriods * pwmPeriod)
        val seen = runs(start)
        val values = seen.map(_._1).dropWhile(_ == 0x80)
        assert(values == samples, s"$where: pushed $samples, the pin played ${seen.map(_._1)}")
        // Each sample but the last lasts the whole number of periods from one due sample to the next.
        for (((v, n), i) <- seen.dropWhile(_._1 == 0x80).init.zipWithIndex)
          assert(
            n >= minPeriods && n <= maxPeriods,
            s"$where: sample $i (0x${v.toHexString}) lasted $n periods, expected $minPeriods to $maxPeriods"
          )
        // The last one stays: nothing more in the FIFO.
        assert(seen.last._1 == samples.last && seen.last._2 > maxPeriods, s"$where: the last sample did not stay")
        assert(model.queued == 0 && dut.io.free.toInt == depth, s"$where: the FIFO is not empty")

        // 2. A full FIFO: `depth` samples go in, the others are refused, and the ones taken play.
        val before = model.dropped
        val playedBefore = model.played
        for (i <- 0 until depth + 5) cycle(Some(0x20 + i % 0xc0))
        assert(model.dropped - before >= 4, s"$where: a full FIFO took more than $depth samples")
        assert(dut.io.free.toInt < 2, s"$where: the FIFO is not full after ${depth + 5} samples")
        idle((depth + 2) * divider)
        assert(model.queued == 0, s"$where: the FIFO did not play out")
        assert(
          model.played - playedBefore == depth + 5 - (model.dropped - before),
          s"$where: not every sample taken was played"
        )

        // 3. Random: phases that push faster than the sample rate and phases that push slower.
        var left = randomCycles
        while (left > 0) {
          val phase = 1000 + simRandom.nextInt(20000)
          val chance = Seq(divider / 4, divider, divider * 3)(simRandom.nextInt(3))
          for (_ <- 0 until phase)
            cycle(if (simRandom.nextInt(chance) == 0) Some(simRandom.nextInt(256)) else None)
          left -= phase
        }

        println(s"AudioPwmSim passed with $where: ${model.played} samples played, ${model.dropped} refused")
      }
  }
  println("AudioPwmSim passed")
}
