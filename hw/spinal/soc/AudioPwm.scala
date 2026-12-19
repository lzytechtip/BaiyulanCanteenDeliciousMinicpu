package soc

import spinal.core._
import spinal.lib._

// Audio output: 8-bit samples played at a fixed sample rate as pulse-width modulation on one pin.
// The board's low-pass filter turns the pulses into the audio signal at the headphone jack.
//
//   samples  in: unsigned 8-bit samples, 0x80 is the middle (silence). Taken while the FIFO has room
//            (samples.ready); a sample offered while it is full is lost.
//   free     out: how many more samples the FIFO can take now (0 = full).
//   pwm      out: the pin. Each PWM period is `pwmPeriod` = 256 cycles long and starts high: it stays
//            high for `level` cycles, then low for the rest. So a level of 0 is always low, 255 is high
//            for all but one cycle, and the length of every high pulse is the level itself.
//
// Timing: every `sampleDivider` cycles a sample becomes due (the sample rate is clock /
// sampleDivider). The level changes only where a PWM period ends, so a period never mixes two
// levels: the due sample is taken from the FIFO at the end of the PWM period it fell in. On
// average one sample is played per sampleDivider cycles; each one lasts a whole number of PWM
// periods (sampleDivider / 256 rounded down or up). If the FIFO is empty when a sample is due,
// the level stays as it is (no click) and that sample time is skipped.
//
// The level starts at 0x80. Use AudioPwm.sampleDivider to get the divider from the clock frequency.
case class AudioPwm(sampleDivider: Int, fifoDepth: Int = AudioPwm.defaultFifoDepth) extends Component {
  import AudioPwm._
  require(sampleDivider >= pwmPeriod, s"sampleDivider = $sampleDivider must be at least one PWM period ($pwmPeriod)")
  require(fifoDepth >= 1 && fifoDepth < (1 << freeBits), s"fifoDepth = $fifoDepth must be 1 to ${(1 << freeBits) - 1}")

  val io = new Bundle {
    val samples = slave(Stream(Bits(8 bits)))
    val free = out UInt (freeBits bits)
    val pwm = out Bool ()
  }

  val fifo = StreamFifo(Bits(8 bits), fifoDepth)
  fifo.io.push << io.samples
  io.free := fifo.io.availability.resized

  // A sample is due every sampleDivider cycles. Because sampleDivider >= pwmPeriod, the due sample
  // is always taken (at the end of its PWM period) before the next one is due.
  val sampleTimer = Counter(sampleDivider)
  sampleTimer.increment()

  val pwmCounter = Reg(UInt(8 bits)) init 0
  pwmCounter := pwmCounter + 1
  val periodEnd = pwmCounter === pwmPeriod - 1

  val due = Reg(Bool()) init False
  val current = Reg(Bits(8 bits)) init B(0x80, 8 bits) // the level being played

  fifo.io.pop.ready := periodEnd && due
  when(periodEnd && due) {
    due := False
    when(fifo.io.pop.valid) { current := fifo.io.pop.payload }
  }
  when(sampleTimer.willOverflow) { due := True } // after the clear: a sample due right now stays due

  // A register on the pin, so it never glitches.
  io.pwm := RegNext(pwmCounter < current.asUInt) init False
}

object AudioPwm {
  val pwmPeriod = 256
  val sampleRate = 8000
  val defaultFifoDepth = 512
  val freeBits = 16

  // The sampleDivider for `rate` samples per second with a clock of `clock`, rounded to the
  // nearest whole value. 25 MHz, 8000 Hz: exactly 3125.
  def sampleDivider(clock: HertzNumber, rate: Int = sampleRate): Int = {
    val divider = (clock.toBigDecimal / rate).setScale(0, BigDecimal.RoundingMode.HALF_UP).toInt
    require(divider >= pwmPeriod, s"$clock is too slow for $rate samples per second")
    divider
  }
}
