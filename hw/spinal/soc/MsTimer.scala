package soc

import spinal.core._

// The millisecond timer: counts from 0 when its reset ends, one more every cyclesPerMs clock cycles. After
// 2^32 - 1 (49.7 days) it goes on at 0, so programs compare times by their difference.
case class MsTimer(cyclesPerMs: Int) extends Component {
  require(cyclesPerMs >= 2, s"cyclesPerMs = $cyclesPerMs must be at least 2")

  val io = new Bundle {
    val ms = out UInt (32 bits)
  }

  val cycles = Reg(UInt(log2Up(cyclesPerMs) bits)) init 0
  val ms = Reg(UInt(32 bits)) init 0
  cycles := cycles + 1
  when(cycles === cyclesPerMs - 1) {
    cycles := 0
    ms := ms + 1
  }
  io.ms := ms
}

object MsTimer {
  // Clock cycles in a millisecond, which must be a whole number so that the timer does not drift.
  // 25 MHz: 25000.
  def cyclesPerMs(clock: HertzNumber): Int = {
    val cycles = clock.toBigDecimal / 1000
    require(cycles.isWhole, s"$clock has no whole number of cycles in a millisecond")
    cycles.toInt
  }
}
