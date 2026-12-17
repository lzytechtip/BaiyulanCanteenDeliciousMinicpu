package minicpu

import spinal.core._
import spinal.core.formal._

// Check the protocol against a countdown independent of the datapath.
// 36 cycles include reset, launch, 32 enabled steps, done and acknowledgement.
object MulDivFormal extends App {
  FormalConfig
    .withBMC(36)
    .workspaceName("MulDivFormal")
    .doVerify(new Component {
      val dut = FormalDut(MulDiv())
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
          remaining := 33
        }
      }
      assert(port.busy === (remaining > 1))
      assert(port.done === (remaining === 1))
      when(pastValidAfterReset() && !clockDomain.isResetActive && past(port.done && !port.enable)) {
        assert(port.result === past(port.result))
      }
    })
  println("MulDivFormal passed: enabled latency and response stability (BMC, 36 cycles)")
}
