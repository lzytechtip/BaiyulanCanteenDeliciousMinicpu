package minicpu

import spinal.core._
import spinal.core.sim._

// Common observation points for CoreHarness. No extra hardware ports.
trait CorePorts { self: Component =>
  val io: CoreIo
  val regFile: Mem[Bits]
}

// Single-cycle RV32I core for the 13 base instructions:
//   add sub and or slt addi andi ori slti lw sw bne jal
// Every clock cycle executes one whole instruction: fetch, decode, register read, ALU, memory
// access and register write all happen in the same cycle, and the PC and the register file
// update at the rising clock edge that ends it. Ports: CoreBus.scala.
case class Core() extends Component with CorePorts {
  val io = CoreIo()

  // A stalled cycle does nothing: the PC and the registers hold, no memory access, no commit.
  // A cycle with the reset active does nothing either. The PC is held at the reset value then,
  // but the instruction there still decodes, and without this it would write its result on
  // every clock edge of the reset.
  val run = !io.stall && !ClockDomain.current.isResetActive

  // ---------------------------------------------------------------------------------- Fetch
  // The PC holds the address of the instruction executing in this cycle.
  val pc = Reg(UInt(32 bits)) init (CoreBus.resetPc)
  io.ibus.pc := pc
  val inst = io.ibus.inst

  // --------------------------------------------------------------------------------- Decode
  // Instruction fields. Each one sits at the same bit position in every format that has it.
  val opcode = inst(6 downto 0)
  val rd = inst(11 downto 7).asUInt
  val funct3 = inst(14 downto 12)
  val rs1 = inst(19 downto 15).asUInt
  val rs2 = inst(24 downto 20).asUInt
  val funct7 = inst(31 downto 25)

  // Which of the 13 instructions this is. Every field the encoding fixes is checked, so anything
  // else (another RV32I instruction, the halt word, garbage) matches none of these and executes
  // as a no-op: no register write, no memory access, PC + 4.
  val isAluReg = opcode === B"0110011" // R type: rd = rs1 op rs2
  val isAluImm = opcode === B"0010011" // I type: rd = rs1 op imm
  val isAdd = isAluReg && funct3 === B"000" && funct7 === B"0000000"
  val isSub = isAluReg && funct3 === B"000" && funct7 === B"0100000"
  val isAnd = isAluReg && funct3 === B"111" && funct7 === B"0000000"
  val isOr = isAluReg && funct3 === B"110" && funct7 === B"0000000"
  val isSlt = isAluReg && funct3 === B"010" && funct7 === B"0000000"
  val isAddi = isAluImm && funct3 === B"000"
  val isAndi = isAluImm && funct3 === B"111"
  val isOri = isAluImm && funct3 === B"110"
  val isSlti = isAluImm && funct3 === B"010"
  val isLw = opcode === B"0000011" && funct3 === B"010"
  val isSw = opcode === B"0100011" && funct3 === B"010"
  val isBne = opcode === B"1100011" && funct3 === B"001"
  val isJal = opcode === B"1101111"

  // Immediates. Each format scatters the immediate bits differently: put them back in order,
  // then sign-extend to 32 bits (bit 31 of the instruction is always the sign).
  // B and J immediates count bytes and their lowest bit is always 0, so it is not stored.
  val immI = inst(31 downto 20).asSInt.resize(32 bits)
  val immS = (inst(31 downto 25) ## inst(11 downto 7)).asSInt.resize(32 bits)
  val immB = (inst(31) ## inst(7) ## inst(30 downto 25) ## inst(11 downto 8) ## B"0").asSInt.resize(32 bits)
  val immJ = (inst(31) ## inst(19 downto 12) ## inst(20) ## inst(30 downto 21) ## B"0").asSInt.resize(32 bits)

  // Control signals.
  // regWrite: the instruction writes rd. Writes to x0 are dropped here, so x0 is never written.
  val writesRd = isAdd || isSub || isAnd || isOr || isSlt || isAddi || isAndi || isOri || isSlti || isLw || isJal
  val regWrite = writesRd && rd =/= 0 && run
  // aluUsesImm: the ALU's second operand is the immediate instead of rs2.
  val aluUsesImm = isAddi || isAndi || isOri || isSlti || isLw || isSw
  // aluOp: what the ALU computes. lw and sw use ADD to compute the address rs1 + imm.
  val aluOp = AluOp()
  aluOp := AluOp.ADD
  when(isSub) { aluOp := AluOp.SUB }
  when(isAnd || isAndi) { aluOp := AluOp.AND }
  when(isOr || isOri) { aluOp := AluOp.OR }
  when(isSlt || isSlti) { aluOp := AluOp.SLT }

  // -------------------------------------------------------------------------- Register file
  // 32 registers of 32 bits. Two read ports (rs1, rs2) answer in the same cycle; the write port
  // (rd) writes at the rising clock edge. There is no reset: after the FPGA is configured the
  // memory holds zeros. x0 is never written, and reading x0 gives 0 whatever the memory holds.
  // On the FPGA this becomes distributed (LUT) RAM. simPublic lets testbenches read it.
  // writeFirst: after a write at a clock edge, a read of that register shows the new value.
  // An asynchronous read always behaves like this; saying so avoids a SpinalHDL warning.
  val regFile = Mem(Bits(32 bits), 32)
  regFile.simPublic()
  val rs1Value = (rs1 === 0) ? B(0, 32 bits) | regFile.readAsync(rs1, writeFirst)
  val rs2Value = (rs2 === 0) ? B(0, 32 bits) | regFile.readAsync(rs2, writeFirst)

  // ------------------------------------------------------------------------------- Execute
  val imm = isSw ? immS | immI
  val alu = Alu()
  alu.io.op := aluOp
  alu.io.a := rs1Value
  alu.io.b := aluUsesImm ? imm.asBits | rs2Value

  // -------------------------------------------------------------------------------- Memory
  // lw reads and sw writes the word at rs1 + imm (computed by the ALU). sw stores all 4 bytes.
  io.dbus.addr := alu.io.result.asUInt
  io.dbus.read := isLw && run
  io.dbus.write := isSw && run
  io.dbus.wdata := rs2Value
  io.dbus.wmask := io.dbus.write ? B"1111" | B"0000"

  // ----------------------------------------------------------------------------- Write back
  // The value written to rd: the ALU result, the loaded word (lw) or the return address (jal).
  val pcPlus4 = pc + 4
  val writeData = Bits(32 bits)
  writeData := alu.io.result
  when(isLw) { writeData := io.dbus.rdata }
  when(isJal) { writeData := pcPlus4.asBits }
  regFile.write(address = rd, data = writeData, enable = regWrite)

  // ------------------------------------------------------------------------------- Next PC
  // jal always jumps, bne jumps when rs1 != rs2; both to their own PC + immediate.
  // Everything else (including a bne that is not taken) goes on to PC + 4.
  val branchTaken = isBne && rs1Value =/= rs2Value
  val jumpTarget = pc + (isJal ? immJ | immB).asUInt
  val nextPc = (isJal || branchTaken) ? jumpTarget | pcPlus4
  when(run) { pc := nextPc }

  // --------------------------------------------------------------------------------- Commit
  // Reports the instruction that finishes in this cycle (for testbenches and halt detection).
  io.commit.valid := run
  io.commit.pc := pc
  io.commit.inst := inst
  io.commit.rdWrite := regWrite
  io.commit.rd := rd
  io.commit.rdData := writeData
}

// Writes hw/gen/minicpu/Core.v.
object CoreVerilog extends App {
  Config.spinal.generateVerilog(Core())
}
