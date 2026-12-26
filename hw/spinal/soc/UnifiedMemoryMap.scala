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
//   0x0001_0000-0x0001_FFFF  RAM, 64 KiB: fetch, load and byte-masked store. Starts with the
//                            program image (sw/unified/*.S linked by sw/link-unified.ld: code and
//                            data where they belong), zeros after it.
//   0xFFFF_0000-0xFFFF_1FFF  VGA text memory, write only (see Peripherals and VgaText)
//   0xFFFF_F800-0xFFFF_F82C  LED, switch, display, UART, button, audio, VGA, keyboard and timer registers (see
//                            Peripherals): dbus only, a fetch there reads 0
//   Anything else reads as 0 on both buses, and stores to it are ignored.
//
// To the core, reads look combinational on both buses and stores take effect at the next rising clock
// edge, as the core contract (README, "Core 接口") requires. A store is seen by a fetch of the same
// word from the next cycle on. Decoding is exact: nothing appears twice in the address space.
//
// The RAM is block RAM (BRAM) with two ports: dbus reads and writes through one, ibus reads through the
// other. Block RAM only answers at a clock edge, but the core wants the word in the same cycle. So the RAM
// works on the falling edge, in the middle of the cycle:
//
//   rising edge     the core puts out pc and dbus.addr, straight from registers in the pipelined cores
//   falling edge    the RAM takes the addresses and does the store
//   rising edge     the core takes inst and rdata
//
// Both halves of the way must fit in half a cycle, 20 ns at 25 MHz; Vivado's timing report checks that by
// itself. (The single-cycle core computes dbus.addr first, which may be too slow for this.) At the falling
// edge both ports read the old word, so also for a store and a fetch of the same word in one cycle the
// fetch gets the word from before the store.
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

  // writeFirst on the ROM's reads only silences SpinalHDL's warning: nothing writes it.
  val rom = Mem(Bits(32 bits), romWords) init MemoryImage(boot, romWords, "boot ROM").map(w => B(w, 32 bits))
  rom.addAttribute("rom_style", "distributed")

  val ram = Mem(Bits(32 bits), ramWords) init MemoryImage(program, ramWords, "RAM").map(w => B(w, 32 bits))
  ram.addAttribute("ram_style", "block")

  // The RAM's two ports, on the falling edge of the same clock (see the top).
  private val fallingEdge =
    ClockDomain.current.copy(config = ClockDomain.current.config.copy(clockEdge = FALLING))
  val ramPorts = new ClockingArea(fallingEdge) {
    // One address for the load and the store, so that they share a port of the block RAM.
    val dataIndex = ramIndex(io.dbus.addr)
    ram.write(
      address = dataIndex,
      data = io.dbus.wdata,
      enable = io.dbus.write && inRam(io.dbus.addr),
      mask = io.dbus.wmask
    )
    val data = ram.readSync(dataIndex, readUnderWrite = readFirst)
    val inst = ram.readSync(ramIndex(io.ibus.pc), readUnderWrite = readFirst)
  }

  // Instruction fetch: the boot ROM and the RAM, nothing else.
  val pc = io.ibus.pc
  io.ibus.inst := B(0, 32 bits)
  when(inRom(pc)) { io.ibus.inst := rom.readAsync(romIndex(pc), writeFirst) }
  when(inRam(pc)) { io.ibus.inst := ramPorts.inst }

  // Data: the boot ROM (read only), the RAM and the peripheral registers.
  val addr = io.dbus.addr
  val hitRom = inRom(addr)
  val hitRam = inRam(addr)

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
  when(hitRam) { io.dbus.rdata := ramPorts.data }

  io.led := peripherals.led
  io.seg := peripherals.seg
  io.vgaScroll := peripherals.vgaScroll
}

object UnifiedMemoryMap {
  val ramBase = 0x00010000L
  val defaultRomBytes = 1024
  val defaultRamBytes = 65536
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
