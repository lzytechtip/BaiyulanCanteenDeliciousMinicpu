package minicpu

import spinal.core._
import spinal.core.formal._

// Formal check of the ALU: for every possible a, b and op (anyseq), the result must match the
// specification. The ALU is combinational, so a short BMC already covers all inputs; it is
// still "holds in N cycles" (AGENTS.md: use BMC, not prove, on this machine).
// The specification is written differently from Alu.scala on purpose, so that the check does
// not just compare the implementation with a copy of itself.
//
// Run: sbt "minicpu/runMain minicpu.AluFormal" (needs sby and yosys on PATH).
// A counterexample, if any, ends up in simWorkspace/AluFormal/.
object AluFormal extends App {
  FormalConfig
    .withBMC(2)
    .workspaceName("AluFormal")
    .doVerify(new Component {
      val dut = FormalDut(Alu())
      anyseq(dut.io.op)
      anyseq(dut.io.a)
      anyseq(dut.io.b)

      val a = dut.io.a
      val b = dut.io.b
      val result = dut.io.result

      // Two's complement: a - b = a + ~b + 1.
      val difference = a.asUInt + (~b).asUInt + 1
      // a < b (signed): if the signs differ, a is less exactly when a is negative; if they are
      // the same, a - b cannot overflow and its sign bit tells.
      val less = (a(31) =/= b(31)) ? a(31) | difference(31)

      when(dut.io.op === AluOp.ADD) { assert(result === (a.asUInt + b.asUInt).asBits) }
      when(dut.io.op === AluOp.SUB) { assert(result === difference.asBits) }
      when(dut.io.op === AluOp.AND) { assert(result === ~(~a | ~b)) }
      when(dut.io.op === AluOp.OR) { assert(result === ~(~a & ~b)) }
      when(dut.io.op === AluOp.SLT) { assert(result === less.asBits.resize(32 bits)) }
    })
  println("AluFormal passed: the ALU matches its specification for all inputs (BMC, 2 cycles)")
}
