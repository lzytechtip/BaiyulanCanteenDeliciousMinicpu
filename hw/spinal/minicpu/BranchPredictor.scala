package minicpu

import spinal.core._

// 64 two-bit direction counters, initially weakly not taken. Compute the
// target from the fetched instruction so aliases can only affect direction.
class BranchPredictor(pc: UInt, inst: Bits, exPc: UInt, train: Bool, taken: Bool) extends Area {
  val table = Vec.fill(64)(Reg(UInt(2 bits)) init 1)
  val counter = table(exPc(7 downto 2))
  when(train) {
    when(taken && counter =/= 3) { counter := counter + 1 }
    when(!taken && counter =/= 0) { counter := counter - 1 }
  }
  val branch = inst(6 downto 0) === B"1100011" && (inst(14) || !inst(13))
  val offset = (inst(31) ## inst(7) ## inst(30 downto 25) ## inst(11 downto 8) ## False).asSInt
  val predict = branch && table(pc(7 downto 2)).msb
  val next = predict ? (pc + offset.resize(32).asUInt) | (pc + 4)
}
