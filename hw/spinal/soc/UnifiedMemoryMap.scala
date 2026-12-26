package soc

import spinal.core._
import spinal.lib._

// The unified memory layout (MemoryLayout.Unified): separate ports, one store, like a Cortex-M.
// Both buses see the same address map, so an address means the same thing on ibus and on dbus.
// Implements the second address map of README.md, section "地址表" (default sizes):
//
//   0x0000_0000-0x0000_03FF  boot ROM, 1 KiB: fetch and load; stores are ignored.
//                            Holds the boot code (sw/boot/boot.S): it jumps to the RAM, or after a
//                            break on the serial line loads a program from there into the RAM.
//   0x0001_0000-0x0001_3FFF  RAM, 16 KiB: fetch, load and byte-masked store. Starts with the
//                            program image (sw/unified/*.S linked by sw/link-unified.ld: code and
//                            data where they belong), zeros after it.
//   0xFFFF_0000-0xFFFF_1FFF  VGA text memory, write only (see Peripherals and VgaText)
//   0xFFFF_F800-0xFFFF_F82C  LED, switch, display, UART, button, audio, VGA, keyboard and timer registers (see
//                            Peripherals): dbus only, a fetch there reads 0
//   Anything else reads as 0 on both buses, and stores to it are ignored.
//
// Reads are combinational on both buses and stores take effect at the next rising clock edge,
// as the core contract (README, "Core 接口") requires. A store is seen by a fetch of the same
// word from the next cycle on. Decoding is exact: nothing appears twice in the address space.
//
// The RAM is distributed (LUT) RAM with two ports: dbus reads and writes through one (its read
// and write share dbus.addr), ibus reads through the other. That is what Xilinx's dual-port LUT
// RAM (RAM64X1D and its larger relatives) provides; it costs many LUTs, so ramBytes is kept small.
//
// Constructor parameters:
//   boot      words of the boot ROM, from address 0
//   program   words of the program image, from ramBase
//   romBytes  boot ROM size: a power of two, 64 bytes up to ramBase
//   ramBytes  RAM size: a power of two, 64 bytes up to 64 KiB (so the RAM stays aligned at ramBase)
case class UnifiedMemoryMap(
    boot: Seq[BigInt],
    program: Seq[BigInt],
    romBytes: Int = UnifiedMemoryMap.defaultRomBytes,
    ramBytes: Int = UnifiedMemoryMap.defaultRamBytes
) extends Component
    with MemoryPorts {
  import UnifiedMemoryMap._
  checkSizes(romBytes, ramBytes)

  val io = MemoryMapIo()

  val romWords = romBytes / 4
  val ramWords = ramBytes / 4
  private val romBits = log2Up(romBytes)
  private val ramBits = log2Up(ramBytes)

  private def inRom(addr: UInt): Bool = addr(31 downto romBits) === 0
  private def inRam(addr: UInt): Bool = addr(31 downto ramBits) === U(ramBase >> ramBits, (32 - ramBits) bits)
  private def romIndex(addr: UInt): UInt = addr(romBits - 1 downto 2)
  private def ramIndex(addr: UInt): UInt = addr(ramBits - 1 downto 2)

  // writeFirst on the reads only silences SpinalHDL's warning: an asynchronous read always shows
  // the current contents.
  val rom = Mem(Bits(32 bits), romWords) init MemoryImage(boot, romWords, "boot ROM").map(w => B(w, 32 bits))
  rom.addAttribute("rom_style", "distributed")

  val ram = Mem(Bits(32 bits), ramWords) init MemoryImage(program, ramWords, "RAM").map(w => B(w, 32 bits))
  ram.addAttribute("ram_style", "distributed")

  // Instruction fetch: the boot ROM and the RAM, nothing else.
  val pc = io.ibus.pc
  io.ibus.inst := B(0, 32 bits)
  when(inRom(pc)) { io.ibus.inst := rom.readAsync(romIndex(pc), writeFirst) }
  when(inRam(pc)) { io.ibus.inst := ram.readAsync(ramIndex(pc), writeFirst) }

  // Data: the boot ROM (read only), the RAM and the peripheral registers.
  val addr = io.dbus.addr
  val hitRom = inRom(addr)
  val hitRam = inRam(addr)

  ram.write(
    address = ramIndex(addr),
    data = io.dbus.wdata,
    enable = io.dbus.write && hitRam,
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
  when(hitRom) { io.dbus.rdata := rom.readAsync(romIndex(addr), writeFirst) }
  when(hitRam) { io.dbus.rdata := ram.readAsync(ramIndex(addr), writeFirst) }

  io.led := peripherals.led
  io.seg := peripherals.seg
  io.vgaScroll := peripherals.vgaScroll
}

object UnifiedMemoryMap {
  val ramBase = 0x00010000L
  val defaultRomBytes = 1024
  val defaultRamBytes = 16384
  // The boot code in the boot ROM: sw/boot/boot.S.
  val bootProgram = "boot/boot"

  def checkSizes(romBytes: Int, ramBytes: Int): Unit = {
    require(
      isPow2(romBytes) && romBytes >= 64 && romBytes <= ramBase,
      s"romBytes = $romBytes: must be a power of two from 64 to 0x${ramBase.toHexString}"
    )
    require(
      isPow2(ramBytes) && ramBytes >= 64 && ramBytes <= ramBase,
      s"ramBytes = $ramBytes: must be a power of two from 64 to 0x${ramBase.toHexString}"
    )
  }
}
