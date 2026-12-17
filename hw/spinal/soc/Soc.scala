package soc

import minicpu.{Core, CoreBus}
import spinal.core._

// The system on chip: the CPU core and everything it talks to (MemoryMap), with no board details.
// BoardTop adds the clock, the pins, the switch synchronizer and the display scan.
//
// `program` goes into the instruction memory (see MemoryMap), e.g. minicpu.Program.build("programs/fib").
//
// Halt: test programs end with the halt word (CoreBus.haltWord, `.word 0x00100073`). The core
// executes it as a no-op; when it commits, `halted` goes high for good and stalls the core, which
// then keeps its registers, its PC and the memories exactly as they are.
case class Soc(program: Seq[BigInt]) extends Component {
  val io = new Bundle {
    val sw = in Bits (8 bits)
    val led = out Bits (16 bits)
    val seg = out Bits (32 bits)
    val halted = out Bool ()
  }

  val core = Core()
  val memoryMap = MemoryMap(program)

  core.io.ibus <> memoryMap.io.ibus
  core.io.dbus <> memoryMap.io.dbus
  memoryMap.io.sw := io.sw
  io.led := memoryMap.io.led
  io.seg := memoryMap.io.seg

  val halted = Reg(Bool()) init False
  when(core.io.commit.valid && core.io.commit.inst === B(CoreBus.haltWord, 32 bits)) {
    halted := True
  }
  io.halted := halted

  // No stall is needed during the reset: the core does nothing while its reset is active
  // (CoreBus.scala), so nothing is written before the board's clock is stable (see BoardTop).
  core.io.stall := halted
}
