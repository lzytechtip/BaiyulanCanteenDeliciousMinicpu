package minicpu

import spinal.core._
import spinal.core.sim._

// Stage registers share a valid bit and instruction identity. Payload is don't-care
// in a bubble. Only valid instructions can redirect, forward or have side effects.
case class Slot() extends Bundle {
  val valid = Bool()
  val pc = UInt(32 bits)
  val inst = Bits(32 bits)
  def rd = inst(11 downto 7).asUInt
  def rs1 = inst(19 downto 15).asUInt
  def rs2 = inst(24 downto 20).asUInt
  def f3 = inst(14 downto 12)
}

case class PipelineCore(extended: Boolean = false, machine: Boolean = false) extends Component with CorePorts {
  require(!machine || extended, "A4 requires the RV32I datapath")
  val io = CoreIo()
  val irq = if (machine) in Bits (3 bits) else null
  val regFile = Mem(Bits(32 bits), 32)
  regFile.simPublic()
  val run = !io.stall && !ClockDomain.current.isResetActive
  val pc = Reg(UInt(32 bits)) init CoreBus.resetPc
  io.ibus.pc := pc

  def stage(): Slot = {
    val slot = Reg(Slot())
    slot.valid.init(False)
    slot
  }
  val id = stage()
  val ex = stage()
  val mem = stage()
  val wb = stage()

  val ctrl = Reg(Control())
  val exA, exB = Reg(Bits(32 bits))
  val memWriteRd, memLoad, memStore = Reg(Bool())
  val memResult, memData = Reg(Bits(32 bits))
  val wbWriteRd = Reg(Bool())
  val wbResult = Reg(Bits(32 bits))

  // WB. The explicit bypass below handles a simultaneous write and ID read.
  val write = wb.valid && wbWriteRd && wb.rd =/= 0
  regFile.write(wb.rd, wbResult, enable = run && write)
  io.commit.valid := run && wb.valid
  io.commit.pc := wb.pc
  io.commit.inst := wb.inst
  io.commit.rdWrite := run && write
  io.commit.rd := wb.rd
  io.commit.rdData := wbResult

  // ID. Freeze IF/ID and insert exactly one bubble behind a dependent load.
  val decode = new Decode(id.inst, extended, machine)
  val decoded = decode.c
  def read(rs: UInt): Bits = {
    val value = regFile.readAsync(rs, writeFirst)
    (rs === 0) ? B(0, 32 bits) | ((write && wb.rd === rs) ? wbResult | value)
  }
  val readA = read(id.rs1)
  val readB = read(id.rs2)
  val loadUse = id.valid && ex.valid && ctrl.load && ex.rd =/= 0 &&
    ((decoded.useRs1 && id.rs1 === ex.rd) || (decoded.useRs2 && id.rs2 === ex.rd))

  // EX. MEM is younger than WB. A load address is never forwarded as data.
  def forward(rs: UInt, saved: Bits): Bits = {
    val recent = mem.valid && memWriteRd && !memLoad && mem.rd =/= 0 && mem.rd === rs
    recent ? memResult | ((write && wb.rd === rs) ? wbResult | saved)
  }
  val a = forward(ex.rs1, exA)
  val b = forward(ex.rs2, exB)
  val alu = Alu(extended)
  alu.io.op := ctrl.op
  alu.io.a := a
  if (extended) {
    when(ctrl.left === LeftOperand.Pc) { alu.io.a := ex.pc.asBits }
    when(ctrl.left === LeftOperand.Zero) { alu.io.a := 0 }
  }
  alu.io.b := ctrl.immediate ? ctrl.imm | b

  val taken = if (extended) {
    // Bit 0 inverts EQ/LT/LTU for BNE/BGE/BGEU.
    val lt = ex.f3(1) ? (a.asUInt < b.asUInt) | (a.asSInt < b.asSInt)
    (ex.f3(2) ? lt | (a === b)) ^ ex.f3(0)
  } else a =/= b
  val indirect = ctrl.flow === Flow.Jalr
  val link = ctrl.flow === Flow.Jal || indirect
  val redirect = ex.valid && (link || (ctrl.flow === Flow.Branch && taken))
  val target = (indirect ? a.asUInt | ex.pc) + ctrl.imm.asUInt
  val fallThrough = ex.pc + 4

  // The halt marker is a serializing NOP. Refetch its successor so that no younger
  // MMIO access can occur before the host observes the marker at WB and asserts stall.
  val serialize = ex.valid && ex.inst === B(CoreBus.haltWord, 32 bits)
  val executeResult = Bits(32 bits)
  executeResult := link ? fallThrough.asBits | alu.io.result
  val nextPc = UInt(32 bits)
  nextPc := serialize ? fallThrough | (target & U(0xfffffffeL, 32 bits))
  val machineFlush, cancel, holdEx = Bool()
  if (machine) {
    val md = MulDiv()
    val isM = ex.valid && ex.inst(6 downto 0) === B"0110011" && ex.inst(31 downto 25) === B"0000001"
    val waiting = isM && !md.io.done
    val state = new MachineState(ex, a, irq, run, md.io.busy || md.io.done, waiting)
    md.io.enable := run
    md.io.start := isM && !state.trap && !md.io.busy && !md.io.done
    md.io.a := a
    md.io.b := b
    md.io.funct3 := ex.f3
    machineFlush := state.redirect
    cancel := state.trap
    holdEx := waiting && !state.trap
    when(isM) { executeResult := md.io.result }
    when(state.csr) { executeResult := state.old }
    when(state.redirect) { nextPc := state.target }
  } else {
    machineFlush := False
    cancel := False
    holdEx := False
  }
  val flush = redirect || serialize || machineFlush

  // MEM. Side effects occur once, one enabled edge before this instruction commits.
  io.dbus.addr := memResult.asUInt
  io.dbus.read := run && mem.valid && memLoad
  io.dbus.write := run && mem.valid && memStore
  val lanes = new LoadStore(io.dbus, mem.f3, memData, extended)

  // One global enable freezes all stages, including pending WB and bypass sources.
  when(run) {
    wb := mem
    wbWriteRd := memWriteRd
    wbResult := memLoad ? lanes.loaded | memResult

    // A local EX hold drains older operations exactly once. M operands
    // were latched on launch, so they no longer depend on live forwarding.
    mem.pc := ex.pc
    mem.inst := ex.inst
    mem.valid := ex.valid && !holdEx && !cancel
    memWriteRd := ctrl.writeRd
    memLoad := ctrl.load
    memStore := ctrl.store
    memResult := executeResult
    memData := b

    when(!holdEx) {
      ex.pc := id.pc
      ex.inst := id.inst
      ex.valid := id.valid && !flush && !loadUse
      ctrl := decoded
      exA := readA
      exB := readB

      when(flush) {
        id.valid := False
        pc := nextPc
      } elsewhen (!loadUse) {
        id.valid := True
        id.pc := pc
        id.inst := io.ibus.inst
        pc := pc + 4
      }
    }
  }
}

object MachineVerilog extends App {
  Config.spinal.generateVerilog {
    val core = PipelineCore(extended = true, machine = true)
    core.setDefinitionName("MachineCore")
    core
  }
}

object PipelineVerilog extends App {
  require(args.isEmpty || args.toList == List("rv32i"), "expected no arguments or rv32i")
  Config.spinal.generateVerilog {
    val core = PipelineCore(extended = args.nonEmpty)
    if (args.nonEmpty) core.setDefinitionName("PipelineCoreRv32i")
    core
  }
}
