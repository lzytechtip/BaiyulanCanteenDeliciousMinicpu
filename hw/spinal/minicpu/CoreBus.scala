package minicpu

import spinal.core._
import spinal.lib._

// The contract between the core (A line) and everything around it (B line).
// README.md, section "两条线的契约", describes the same thing in words; change both together.
//
// Both ports read combinationally: the memory answers in the same cycle the core asks.
// On the FPGA this means distributed (LUT) RAM, not block RAM, whose read data comes one cycle late.

object CoreBus {
  // PC after reset.
  val resetPc = 0x00000000L

  // Test programs end with `.word 0x00100073` (the encoding of ebreak). The core does not implement
  // ebreak: it executes this word as a no-op. Whoever runs the core (testbench or SoC) watches the
  // commit port and stops when this word commits.
  val haltWord = 0x00100073L
}

// Instruction fetch.
case class IBus() extends Bundle with IMasterSlave {
  val pc = UInt(32 bits) // byte address of the instruction to fetch
  val inst = Bits(32 bits) // the word at pc, valid in the same cycle

  override def asMaster(): Unit = {
    out(pc)
    in(inst)
  }
}

// Data loads and stores.
case class DBus() extends Bundle with IMasterSlave {
  val addr = UInt(32 bits) // byte address; lw and sw only use word-aligned addresses
  val read = Bool() // a load executes this cycle (for peripherals whose reads have side effects)
  val write = Bool() // a store executes this cycle; the memory writes at the next rising clock edge
  val wdata = Bits(32 bits) // store data, already placed on the byte lanes it goes to
  val wmask = Bits(4 bits) // byte write enables, bit i = byte i (little endian); 1111 for sw
  val rdata = Bits(32 bits) // the aligned word that contains addr, valid in the same cycle

  override def asMaster(): Unit = {
    out(addr, read, write, wdata, wmask)
    in(rdata)
  }
}

// What the core finished this cycle. Only for testbenches, halt detection and debug:
// nothing here changes how the core executes.
case class Commit() extends Bundle {
  val valid = Bool() // an instruction finished this cycle
  val pc = UInt(32 bits)
  val inst = Bits(32 bits)
  val rdWrite = Bool() // it wrote a register; never true for x0
  val rd = UInt(5 bits)
  val rdData = Bits(32 bits)
}

// The ports of Core, in one bundle so a stub or another core can implement the same interface.
case class CoreIo() extends Bundle {
  val ibus = master(IBus())
  val dbus = master(DBus())
  // High: the core does nothing this cycle. The PC and all registers hold, dbus.read and dbus.write
  // are low and commit.valid is low. The SoC uses it to freeze the core after the halt word.
  // While its reset is active the core behaves the same way, without the stall.
  val stall = in Bool ()
  val commit = out(Commit())
}
