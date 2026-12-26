package soc

import spinal.core._
import spinal.lib._

// The harvard memory layout (MemoryLayout.Harvard, the default): everything the core can fetch
// from, load from or store to, as in the course template. Implements the first address map of
// README.md, section "地址表":
//
//   instruction space (ibus)
//     0x0000_0000-0x0000_0FFF  IMEM, 1024 words holding the program
//   data space (dbus)
//     0x0000_0000-0x0000_0FFF  DMEM, 1024 words, all zero at start
//     0xFFFF_0000-0xFFFF_1FFF  VGA text memory, write only (see Peripherals and VgaText)
//     0xFFFF_F800-0xFFFF_F82C  LED, switch, display, UART, button, audio, VGA, keyboard and timer registers
//                              (see Peripherals)
//   Anything else reads as 0, and stores to it are ignored.
//
// Reads are combinational (the data comes back in the same cycle), stores take effect at the next
// rising clock edge and honour the byte mask. Decoding is exact: every address bit above the
// byte-in-word bits is compared, so nothing appears twice in the address space.
//
// The program is a constructor parameter: changing it never needs a change here.
// Separate from the core so the bus can be simulated on its own (MemoryMapSim).
case class MemoryMap(program: Seq[BigInt]) extends Component with MemoryPorts {
  import MemoryMap._

  val io = MemoryMapIo()

  // Word index inside a 4 KiB memory, and whether the address is inside it at all.
  private def wordIndex(addr: UInt): UInt = addr(11 downto 2)
  private def inLowMemory(addr: UInt): Bool = addr(31 downto 12) === 0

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

  dmem.write(
    address = wordIndex(addr),
    data = io.dbus.wdata,
    enable = io.dbus.write && hitDmem,
    mask = io.dbus.wmask
  )

  val peripherals =
    new Peripherals(
      io.dbus,
      io.sw,
      io.btn,
      io.uartTx,
      io.uartRx,
      io.restarted,
      io.audio,
      io.audioFree,
      io.vgaText,
      io.keys,
      io.keyLine,
      io.ms
    )

  io.dbus.rdata := peripherals.rdata
  when(hitDmem) { io.dbus.rdata := dmem.readAsync(wordIndex(addr), writeFirst) }

  io.led := peripherals.led
  io.seg := peripherals.seg
  io.vgaScroll := peripherals.vgaScroll
}

object MemoryMap {
  val imemWords = 1024
  val dmemWords = 1024
  val ledAddr = Peripherals.ledAddr
  val swAddr = Peripherals.swAddr
  val segAddr = Peripherals.segAddr

  // The IMEM contents for a program: its words from address 0, then zeros.
  def image(program: Seq[BigInt]): Seq[BigInt] = MemoryImage(program, imemWords, "instruction memory")
}
