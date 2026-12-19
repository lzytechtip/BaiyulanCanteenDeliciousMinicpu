package soc

import scala.collection.mutable

// Cycle-accurate reference model of AudioPwm, in plain Scala.
//
// Each cycle: read the outputs (pwm, free, ready) as they are in the middle of the cycle, then call
// step with the sample offered in that cycle (samples.valid and payload); step does the clock edge.
//
// One detail of the hardware's FIFO (SpinalHDL's StreamFifo with a synchronous RAM read): a sample
// pushed in cycle t can be taken from cycle t + 2 on, while `free` counts it from cycle t + 1. It
// only matters for a sample pushed into an empty FIFO right before a period end.
//
// `elapsed` is the number of clock edges since the reset ended (the hardware's pwmCounter tells it),
// so that a simulation can start the model in step with the hardware.
class AudioPwmModel(sampleDivider: Int, depth: Int, elapsed: Int = 0) {
  import AudioPwm.pwmPeriod
  require(elapsed < pwmPeriod && elapsed < sampleDivider)

  private val fifo = mutable.Queue[(Int, Long)]() // (sample, cycle it was pushed in)
  private var cycle: Long = elapsed
  private var timer = elapsed
  private var counter = elapsed
  private var due = false
  // The pin shows the comparison of the cycle before (and is low during the reset).
  private var pwmReg = elapsed > 0 && elapsed - 1 < 0x80

  // The level being played.
  var level: Int = 0x80
  // Samples taken by the hardware, and samples lost because the FIFO was full.
  var played = 0L
  var dropped = 0L

  def pwm: Boolean = pwmReg
  def free: Int = depth - fifo.size
  def ready: Boolean = fifo.size < depth
  def queued: Int = fifo.size

  def step(offered: Option[Int]): Unit = {
    val canPush = ready
    val periodEnd = counter == pwmPeriod - 1
    pwmReg = counter < level

    if (periodEnd && due) {
      due = false
      if (fifo.headOption.exists(_._2 + 2 <= cycle)) {
        level = fifo.dequeue()._1
        played += 1
      }
    }
    if (timer == sampleDivider - 1) due = true

    offered.foreach { s =>
      if (canPush) fifo.enqueue((s, cycle)) else dropped += 1
    }

    timer = (timer + 1) % sampleDivider
    counter = (counter + 1) % pwmPeriod
    cycle += 1
  }
}
