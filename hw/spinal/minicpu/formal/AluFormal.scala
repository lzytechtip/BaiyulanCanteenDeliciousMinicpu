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
      val dut = FormalDut(Alu(extended = true))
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

      val shift = b(4 downto 0).asUInt
      val wide = a.asUInt.resize(33) - b.asUInt.resize(33)
      when(dut.io.op === AluOp.SLTU) { assert(result === wide(32).asBits.resize(32)) }
      when(dut.io.op === AluOp.XOR) { assert(result === ((a | b) & ~(a & b))) }
      // Check each constant shift against a slice of a padded input.
      for (n <- 0 until 32) {
        when(shift === n) {
          when(dut.io.op === AluOp.SLL) { assert(result === (a ## B(0, 32 bits)) (32 - n, 32 bits)) }
          when(dut.io.op === AluOp.SRL) { assert(result === a.resize(64)(n, 32 bits)) }
          when(dut.io.op === AluOp.SRA) { assert(result === a.asSInt.resize(64).asBits(n, 32 bits)) }
        }
      }
      when(dut.io.op === AluOp.ADD) { assert(result === (a.asUInt + b.asUInt).asBits) }
      when(dut.io.op === AluOp.SUB) { assert(result === difference.asBits) }
      when(dut.io.op === AluOp.AND) { assert(result === ~(~a | ~b)) }
      when(dut.io.op === AluOp.OR) { assert(result === ~(~a & ~b)) }
      when(dut.io.op === AluOp.SLT) { assert(result === less.asBits.resize(32 bits)) }
    })
  println("AluFormal passed: the ALU matches its specification for all inputs (BMC, 2 cycles)")
}
