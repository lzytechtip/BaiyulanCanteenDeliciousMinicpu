package minicpu

import spinal.core._
import spinal.core.formal._

// Interface invariants with arbitrary instructions, data responses and backpressure.
object PipelineFormal extends App {
  val fast = args.toList == List("a5")
  FormalConfig
    .withBMC(9)
    .workspaceName(if (fast) "PerformanceFormal" else "PipelineFormal")
    .doVerify(new Component {
      val dut = FormalDut(PipelineCore(extended = true, fast = fast))
      val bus = dut.io.dbus
      val commit = dut.io.commit
      val reset = clockDomain.isResetActive
      assumeInitial(reset)
      anyseq(dut.io.ibus.inst)
      anyseq(dut.io.stall)
      anyseq(bus.rdata)

      assert(!(bus.read && bus.write))
      assert(bus.write === bus.wmask.orR)
      when(commit.rdWrite) { assert(commit.valid && commit.rd =/= 0) }
      when(reset || dut.io.stall) {
        assert(!commit.valid && !bus.read && !bus.write)
      }
      when(pastValidAfterReset() && !reset && past(dut.io.stall)) {
        assert(dut.io.ibus.pc === past(dut.io.ibus.pc))
      }
      when(commit.valid && commit.inst === B(CoreBus.haltWord, 32 bits)) {
        assert(!bus.read && !bus.write && !commit.rdWrite)
      }
    })
  println("PipelineFormal passed: bus, stall, halt and x0 invariants (BMC, 9 cycles)")
}
