package soc

import minicpu.{DBus, IBus}
import spinal.core._
import spinal.lib._

// Everything the core can fetch from, load from or store to: the slave side of its two buses.
// Implements the address map of README.md, section "地址表":
//
//   instruction space (ibus)
//     0x0000_0000-0x0000_0FFF  IMEM, 1024 words holding the program
//   data space (dbus)
//     0x0000_0000-0x0000_0FFF  DMEM, 1024 words, all zero at start
//     0xFFFF_F800              LED register: the low 16 bits drive led[15:0]; reads back those 16 bits
//     0xFFFF_F804              switches: read only, sw[7:0] in the low 8 bits
//     0xFFFF_F808              display register: 32 bits shown as 8 hex digits; reads back
//   Anything else reads as 0, and stores to it are ignored.
//
// Reads are combinational (the data comes back in the same cycle), stores take effect at the next
// rising clock edge and honour the byte mask. Decoding is exact: every address bit above the
// byte-in-word bits is compared, so nothing appears twice in the address space.
//
// The program is a constructor parameter: changing it never needs a change here.
// Separate from the core so the bus can be simulated on its own (MemoryMapSim).
case class MemoryMap(program: Seq[BigInt]) extends Component {
  import MemoryMap._

  val io = new Bundle {
    val ibus = slave(IBus())
    val dbus = slave(DBus())
    val sw = in Bits (8 bits)
    val led = out Bits (16 bits)
    val seg = out Bits (32 bits)
  }

  // Word index inside a 4 KiB memory, and whether the address is inside it at all.
  private def wordIndex(addr: UInt): UInt = addr(11 downto 2)
  private def inLowMemory(addr: UInt): Bool = addr(31 downto 12) === 0
  // A peripheral register is the aligned word at `base`.
  private def isWord(addr: UInt, base: Long): Bool = addr(31 downto 2) === U(base >> 2, 30 bits)

  // Instruction memory: a ROM made of LUTs. The single-cycle core needs the instruction in the
  // same cycle it asks for it, so this must be distributed memory with an asynchronous read
  // (block RAM only answers one cycle later).
  val imem = Mem(Bits(32 bits), imemWords) init image(program).map(w => B(w, 32 bits))
  imem.addAttribute("rom_style", "distributed")
  io.ibus.inst := inLowMemory(io.ibus.pc) ? imem.readAsync(wordIndex(io.ibus.pc), writeFirst) | B(0, 32 bits)

  // Data memory: LUT RAM, asynchronous read, byte-masked write at the clock edge.
  // (writeFirst on the reads: once a store has happened, reads see the new contents. That is what
  // an asynchronous read does anyway; saying so silences SpinalHDL's warning.)
  val dmem = Mem(Bits(32 bits), dmemWords) init Seq.fill(dmemWords)(B(0, 32 bits))
  dmem.addAttribute("ram_style", "distributed")

  val addr = io.dbus.addr
  val hitDmem = inLowMemory(addr)
  val hitLed = isWord(addr, ledAddr)
  val hitSw = isWord(addr, swAddr)
  val hitSeg = isWord(addr, segAddr)

  dmem.write(
    address = wordIndex(addr),
    data = io.dbus.wdata,
    enable = io.dbus.write && hitDmem,
    mask = io.dbus.wmask
  )

  val led = Reg(Bits(16 bits)) init 0
  val seg = Reg(Bits(32 bits)) init 0

  // Stores honour the byte mask on the registers too, so byte stores (sb, sh) will work later.
  private def store(reg: Bits, hit: Bool): Unit =
    for (i <- 0 until reg.getWidth / 8) {
      when(io.dbus.write && hit && io.dbus.wmask(i)) {
        reg(i * 8, 8 bits) := io.dbus.wdata(i * 8, 8 bits)
      }
    }
  store(led, hitLed)
  store(seg, hitSeg)

  io.dbus.rdata := B(0, 32 bits)
  when(hitDmem) { io.dbus.rdata := dmem.readAsync(wordIndex(addr), writeFirst) }
  when(hitLed) { io.dbus.rdata := led.resized }
  when(hitSw) { io.dbus.rdata := io.sw.resized }
  when(hitSeg) { io.dbus.rdata := seg }

  io.led := led
  io.seg := seg
}

object MemoryMap {
  val imemWords = 1024
  val dmemWords = 1024
  val ledAddr = 0xfffff800L
  val swAddr = 0xfffff804L
  val segAddr = 0xfffff808L

  // The IMEM contents for a program: its words from address 0, then zeros.
  def image(program: Seq[BigInt]): Seq[BigInt] = {
    require(
      program.size <= imemWords,
      s"the program has ${program.size} words, but the instruction memory holds only $imemWords"
    )
    for ((w, i) <- program.zipWithIndex)
      require(w >= 0 && w.bitLength <= 32, f"program word $i (address 0x${i * 4}%x) is not a 32-bit value: $w")
    program ++ Seq.fill(imemWords - program.size)(BigInt(0))
  }
}
