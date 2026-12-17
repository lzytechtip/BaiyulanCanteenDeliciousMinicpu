package minicpu

import spinal.core._

// M-mode subset. The host supplies synchronous level interrupts: bit 2 external,
// bit 1 software, bit 0 timer. A source must stay pending until acknowledged.
// EX is the last cancellable stage. Older instructions drain, the interrupted
// instruction never enters MEM, and MRET refetches it from mepc.
class MachineState(ex: Slot, a: Bits, irq: Bits, run: Bool, inFlight: Bool, waiting: Bool) extends Area {
  val mieGlobal, previousIE = RegInit(False)
  val mie, mtvec, scratch, cause, tval = Reg(Bits(32 bits)) init 0
  val epc = Reg(UInt(32 bits)) init 0
  val cycles, retired = Reg(UInt(64 bits)) init 0
  val mip = Bits(32 bits)
  mip := 0
  mip(11) := irq(2)
  mip(3) := irq(1)
  mip(7) := irq(0)
  val enabled = mip & mie
  val irqCode = enabled(11) ? U(11, 4 bits) | (enabled(3) ? U(3, 4 bits) | U(7, 4 bits))
  val interrupt = ex.valid && !inFlight && mieGlobal && enabled.orR

  val address = ex.inst(31 downto 20)
  val csr = ex.inst(6 downto 0) === B"1110011" && ex.f3(1 downto 0) =/= 0
  val mret = ex.inst === B"32'h30200073"
  val ecall = ex.inst === B"32'h00000073"
  val src = ex.f3(2) ? ex.rs1.asBits.resize(32) | a
  val old = Bits(32 bits)
  val known = Bool()
  val status = Bits(32 bits)
  status := B"32'h00001800" // MPP is hardwired to machine mode
  status(3) := mieGlobal
  status(7) := previousIE
  known := True
  switch(address) {
    is(B"12'h300") { old := status }
    is(B"12'h304") { old := mie }
    is(B"12'h305") { old := mtvec }
    is(B"12'h340") { old := scratch }
    is(B"12'h341") { old := epc.asBits }
    is(B"12'h342") { old := cause }
    is(B"12'h343") { old := tval }
    is(B"12'h344") { old := mip }
    is(B"12'hb00", B"12'hc00") { old := cycles(31 downto 0).asBits }
    is(B"12'hb80", B"12'hc80") { old := cycles(63 downto 32).asBits }
    is(B"12'hb02", B"12'hc02") { old := retired(31 downto 0).asBits }
    is(B"12'hb82", B"12'hc82") { old := retired(63 downto 32).asBits }
    is(B"12'hf14") { old := 0 } // mhartid
    default { old := 0; known := False }
  }
  val replace = ex.f3(1 downto 0) === B"01"
  val wantsWrite = replace || ex.rs1 =/= 0
  val next = replace ? src | (ex.f3(0) ? (old & ~src) | (old | src))
  val illegal = csr && (!known || (address(11 downto 10) === B"11" && wantsWrite))
  val trap = interrupt || (ex.valid && (illegal || ecall))
  val redirect = trap || (ex.valid && mret)
  val base = (mtvec & B"32'hfffffffc").asUInt
  val vector = base + ((interrupt && mtvec(0)) ? (irqCode << 2).resize(32) | U(0, 32 bits))
  val target = trap ? vector | epc

  when(run) {
    cycles := cycles + 1
    when(trap) {
      epc := ex.pc
      cause := interrupt ? (True ## B(0, 27 bits) ## irqCode) | (illegal ? B(2, 32 bits) | B(11, 32 bits))
      tval := (illegal && !interrupt) ? ex.inst | B(0, 32 bits)
      previousIE := mieGlobal
      mieGlobal := False
    } elsewhen (ex.valid && !waiting) {
      // Architectural count at EX includes older instructions still in MEM/WB.
      retired := retired + 1
      when(mret) {
        mieGlobal := previousIE
        previousIE := True
      } elsewhen (csr && wantsWrite) {
        switch(address) {
          is(B"12'h300") { mieGlobal := next(3); previousIE := next(7) }
          is(B"12'h304") { mie := next & B"32'h00000888" }
          is(B"12'h305") { mtvec := next & B"32'hfffffffd" }
          is(B"12'h340") { scratch := next }
          is(B"12'h341") { epc := (next & B"32'hfffffffc").asUInt }
          is(B"12'h342") { cause := next }
          is(B"12'h343") { tval := next }
          // mip is driven by the external levels only.
          is(B"12'hb00") { cycles := (cycles(63 downto 32) ## next).asUInt }
          is(B"12'hb80") { cycles := (next ## cycles(31 downto 0)).asUInt }
          is(B"12'hb02") { retired := (retired(63 downto 32) ## next).asUInt }
          is(B"12'hb82") { retired := (next ## retired(31 downto 0)).asUInt }
        }
      }
    }
  }
}
