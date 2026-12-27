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

case class PipelineCore(extended: Boolean = false, machine: Boolean = false, fast: Boolean = false)
    extends Component
    with CorePorts {
  require(!machine || extended, "A4 requires the RV32I datapath")
  require(!fast || (extended && !machine), "A5 is a standalone RV32IM core")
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
  val decode = new Decode(id.inst, extended, machine, fast)
  val decoded = decode.c
  def read(rs: UInt): Bits = {
    val value = regFile.readAsync(rs, writeFirst)
    (rs === 0) ? B(0, 32 bits) | ((write && wb.rd === rs) ? wbResult | value)
  }
  val readA = read(id.rs1)
  val readB = read(id.rs2)
  // A store needs its base in EX, but can get the payload from WB in MEM.
  val needB = if (fast) decoded.useRs2 && !decoded.store else decoded.useRs2
  val loadUse = id.valid && ex.valid && ctrl.load && ex.rd =/= 0 &&
    ((decoded.useRs1 && id.rs1 === ex.rd) || (needB && id.rs2 === ex.rd))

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
  val branch = ex.valid && ctrl.flow === Flow.Branch
  val idPrediction, exPrediction = RegInit(False)
  val predictor = if (fast) new BranchPredictor(pc, io.ibus.inst, ex.pc, run && branch, taken) else null
  val prediction = if (fast) exPrediction else False
  val miss = branch && (taken =/= prediction)
  val redirect = (ex.valid && link) || miss
  val target = (indirect ? a.asUInt | ex.pc) + ctrl.imm.asUInt
  val fallThrough = ex.pc + 4

  // The halt marker is a serializing NOP. Refetch its successor so that no younger
  // MMIO access can occur before the host observes the marker at WB and asserts stall.
  // FENCE.I: the older store completes in MEM before the refetch.
  val fenceI = if (fast) ex.inst(6 downto 0) === B"0001111" && ex.f3 === B"001" else False
  val serialize = ex.valid && (ex.inst === B(CoreBus.haltWord, 32 bits) || fenceI)
  val executeResult = Bits(32 bits)
  executeResult := link ? fallThrough.asBits | alu.io.result
  val nextPc = UInt(32 bits)
  nextPc := (serialize || (prediction && miss)) ? fallThrough | (target & U(0xfffffffeL, 32 bits))
  val machineFlush, cancel, holdEx = Bool()
  if (machine || fast) {
    val md: ArithmeticUnit = if (fast) FastMulDiv() else MulDiv()
    val isM = ex.valid && ex.inst(6 downto 0) === B"0110011" && ex.inst(31 downto 25) === B"0000001"
    val waiting = isM && !md.io.done
    md.io.enable := run
    md.io.start := isM && !cancel && !md.io.busy && !md.io.done
    md.io.a := a
    md.io.b := b
    md.io.funct3 := ex.f3
    holdEx := waiting && !cancel
    when(isM) { executeResult := md.io.result }
    if (machine) {
      val state = new MachineState(ex, a, irq, run, md.io.busy || md.io.done, waiting)
      machineFlush := state.redirect
      cancel := state.trap
      when(state.csr) { executeResult := state.old }
      when(state.redirect) { nextPc := state.target }
    } else {
      machineFlush := False
      cancel := False
    }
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
  val storeBypass = if (fast) io.dbus.write && write && wb.rd === mem.rs2 else False
  val payload = storeBypass ? wbResult | memData
  val lanes = new LoadStore(io.dbus, mem.f3, payload, extended)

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
      if (fast) exPrediction := idPrediction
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
        if (fast) {
          idPrediction := predictor.predict
          pc := predictor.next
        } else pc := pc + 4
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

object PerformanceVerilog extends App {
  Config.spinal.generateVerilog {
    val core = PipelineCore(extended = true, fast = true)
    core.setDefinitionName("PerformanceCore")
    core
  }
}
