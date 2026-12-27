package minicpu

import spinal.core._

// A2 keeps the original 13-instruction contract. A3 adds the course RV32I subset.
// This choice is made at elaboration, never by a run-time mode bit.
object Flow extends SpinalEnum {
  val Next, Branch, Jal, Jalr = newElement()
}
object LeftOperand extends SpinalEnum {
  val Reg, Pc, Zero = newElement()
}

case class Control() extends Bundle {
  val op = AluOp()
  val left = LeftOperand()
  val immediate, writeRd, load, store, useRs1, useRs2 = Bool()
  val flow = Flow()
  val imm = Bits(32 bits)
}

// Default to an inert instruction. Source-use flags describe actual dependencies,
// including store data, rather than treating immediate bits as register addresses.
class Decode(inst: Bits, extended: Boolean, machine: Boolean = false, fast: Boolean = false) extends Area {
  val c = Control()
  val op = inst(6 downto 0)
  val f3 = inst(14 downto 12)
  val f7 = inst(31 downto 25)
  val reg = op === B"0110011"
  val imm = op === B"0010011"
  val normal = f7 === B"0000000"
  val alternate = f7 === B"0100000"

  def sext(x: Bits): Bits = x.asSInt.resize(32).asBits
  val i = sext(inst(31 downto 20))
  val s = sext(inst(31 downto 25) ## inst(11 downto 7))
  val b = sext(inst(31) ## inst(7) ## inst(30 downto 25) ## inst(11 downto 8) ## False)
  val j = sext(inst(31) ## inst(19 downto 12) ## inst(20) ## inst(30 downto 21) ## False)

  c.op := AluOp.ADD
  c.left := LeftOperand.Reg
  c.immediate := False
  c.writeRd := False
  c.load := False
  c.store := False
  c.useRs1 := False
  c.useRs2 := False
  c.flow := Flow.Next
  c.imm := i

  def arithmetic(operation: AluOp.E): Unit = {
    c.op := operation
    c.writeRd := True
    c.useRs1 := True
    c.useRs2 := reg
    c.immediate := imm
  }
  when((reg && normal) || imm) {
    switch(f3) {
      is(B"000") { arithmetic(AluOp.ADD) }
      is(B"010") { arithmetic(AluOp.SLT) }
      is(B"110") { arithmetic(AluOp.OR) }
      is(B"111") { arithmetic(AluOp.AND) }
      if (extended) {
        is(B"011") { arithmetic(AluOp.SLTU) }
        is(B"100") { arithmetic(AluOp.XOR) }
        is(B"001") { when(normal) { arithmetic(AluOp.SLL) } }
        is(B"101") {
          when(normal) { arithmetic(AluOp.SRL) } elsewhen (alternate) { arithmetic(AluOp.SRA) }
        }
      }
    }
  } elsewhen (reg && alternate) {
    when(f3 === B"000") { arithmetic(AluOp.SUB) }
    if (extended) {
      when(f3 === B"101") { arithmetic(AluOp.SRA) }
    }
  }

  if (machine || fast) {
    when(reg && f7 === B"0000001") {
      c.writeRd := True
      c.useRs1 := True
      c.useRs2 := True
    }
  }
  if (machine) {
    when(op === B"1110011" && f3(1 downto 0) =/= 0) {
      c.writeRd := True
      c.useRs1 := !f3(2)
    }
  }

  val widthOk = if (extended) f3 === B"000" || f3 === B"001" || f3 === B"010" else f3 === B"010"
  val loadOk = if (extended) widthOk || f3 === B"100" || f3 === B"101" else widthOk
  val branchOk = if (extended) f3(2) || !f3(1) else f3 === B"001"
  when(op === B"0000011" && loadOk) {
    c.load := True
    c.writeRd := True
    c.useRs1 := True
    c.immediate := True
  }
  when(op === B"0100011" && widthOk) {
    c.store := True
    c.useRs1 := True
    c.useRs2 := True
    c.immediate := True
    c.imm := s
  }
  when(op === B"1100011" && branchOk) {
    c.flow := Flow.Branch
    c.useRs1 := True
    c.useRs2 := True
    c.imm := b
  }
  when(op === B"1101111") {
    c.flow := Flow.Jal
    c.writeRd := True
    c.imm := j
  }
  if (extended) {
    when(op === B"1100111" && f3 === B"000") {
      c.flow := Flow.Jalr
      c.writeRd := True
      c.useRs1 := True
    }
    when(op === B"0110111" || op === B"0010111") {
      c.left := op(5) ? LeftOperand.Zero | LeftOperand.Pc
      c.immediate := True
      c.writeRd := True
      c.imm := inst(31 downto 12) ## B(0, 12 bits)
    }
  }
}
