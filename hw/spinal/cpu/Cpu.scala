package cpu

import spinal.core._

/** Single-cycle SI100B core. Both memory ports use byte addresses and combinational reads. */
class Cpu extends Component {
  val io = new Bundle {
    val pc = out UInt (32 bits)
    val instr = in Bits (32 bits)
    val dAddr = out UInt (32 bits)
    val dRead, dWrite = out Bool ()
    val dWdata = out Bits (32 bits)
    val dRdata = in Bits (32 bits)
    val illegal = out Bool ()
  }

  val pc = Reg(UInt(32 bits)) init 0
  val next = pc + 4
  pc := next
  io.pc := pc

  val inst = io.instr
  val opcode = inst(6 downto 0)
  val rd = inst(11 downto 7).asUInt
  val funct3 = inst(14 downto 12)
  val rs1 = inst(19 downto 15).asUInt
  val rs2 = inst(24 downto 20).asUInt
  val funct7 = inst(31 downto 25)

  // x0 is a constant. Only x1..x31 have storage.
  val regs = Vec(U(0, 32 bits) +: (1 to 31).map(_ => Reg(UInt(32 bits)) init 0))
  val a = regs(rs1)
  val b = regs(rs2)
  val writeBack = Bool()
  val result = UInt(32 bits)
  writeBack := False
  result := 0
  for (i <- 1 to 31) {
    when(writeBack && rd === i) { regs(i) := result }
  }

  def extend(x: Bits): UInt = x.asSInt.resize(32).asUInt
  val immI = extend(inst(31 downto 20))
  val immS = extend(inst(31 downto 25) ## inst(11 downto 7))
  val immB = extend(inst(31) ## inst(7) ## inst(30 downto 25) ## inst(11 downto 8) ## False)
  val immJ = extend(inst(31) ## inst(19 downto 12) ## inst(20) ## inst(30 downto 21) ## False)

  val store = opcode === B"0100011" && funct3 === B"010"
  val load = opcode === B"0000011" && funct3 === B"010"
  val branch = opcode === B"1100011" && funct3 === B"001"
  val jump = opcode === B"1101111"
  val active = !ClockDomain.current.isResetActive
  io.dAddr := a + Mux(store, immS, immI)
  io.dWdata := b.asBits
  io.dRead := active && load
  io.dWrite := active && store

  val regOp = opcode === B"0110011"
  val immOp = opcode === B"0010011"
  val rhs = Mux(immOp, immI, b)
  when(immOp || (regOp && funct7 === B"0000000")) {
    switch(funct3) {
      is(B"000") { writeBack := True; result := a + rhs }
      is(B"111") { writeBack := True; result := a & rhs }
      is(B"110") { writeBack := True; result := a | rhs }
      is(B"010") { writeBack := True; result := (a.asSInt < rhs.asSInt).asUInt.resize(32) }
    }
  } elsewhen (regOp && funct7 === B"0100000" && funct3 === B"000") {
    writeBack := True
    result := a - b
  } elsewhen (load) {
    writeBack := True
    result := io.dRdata.asUInt
  } elsewhen (jump) {
    writeBack := True
    result := next
    pc := pc + immJ
  } elsewhen (branch && a =/= b) {
    pc := pc + immB
  }

  // The harness intercepts the course stop marker before the clock edge.
  io.illegal := active && !(writeBack || store || branch || inst === B"32'h00100073")
}

object CpuVerilog extends App {
  SpinalConfig(targetDirectory = "target/cpu/rtl").generateVerilog(new Cpu)
}
