package minicpu

import spinal.core._
import spinal.core.formal._

// Check the protocol against a countdown independent of the datapath.
// Include reset, launch, 32 (A4) or 16 (A5) enabled steps, done and acknowledgement.
object MulDivFormal extends App {
  val fast = args.toList == List("fast")
  val depth = if (fast) 20 else 36
  FormalConfig
    .withBMC(depth)
    .workspaceName(if (fast) "FastMulDivFormal" else "MulDivFormal")
    .doVerify(new Component {
      val unit: ArithmeticUnit = if (fast) FastMulDiv() else MulDiv()
      val dut = FormalDut(unit)
      val port = dut.io
      assumeInitial(clockDomain.isResetActive)
      anyseq(port.start)
      anyseq(port.enable)
      anyseq(port.a)
      anyseq(port.b)
      anyseq(port.funct3)
      val remaining = Reg(UInt(6 bits)) init 0
      when(port.enable) {
        when(remaining =/= 0) {
          remaining := remaining - 1
        } elsewhen (port.start) {
          if (fast) remaining := 17 else remaining := 33
        }
      }
      if (fast) {
        val division = RegInit(False)
        when(port.enable && port.start && remaining === 0) { division := port.funct3(2) }
        when(port.done && port.enable) { remaining := 0 }
        assert((port.busy || port.done) === (remaining =/= 0))
        assert(!(port.busy && port.done))
        when(remaining === 1) { assert(port.done) }
        when(port.done && remaining > 1) { assert(division && remaining === 17) }
      } else {
        assert(port.busy === (remaining > 1))
        assert(port.done === (remaining === 1))
      }
      when(pastValidAfterReset() && !clockDomain.isResetActive && past(port.done && !port.enable)) {
        assert(port.done)
        assert(port.result === past(port.result))
      }
    })
  println(s"MulDivFormal passed: enabled latency and response stability (BMC, $depth cycles)")
}
