package soc

import minicpu.{DBus, IBus, Program}
import spinal.core._
import spinal.lib._

// The ports every memory map has: the slave side of the core's two buses, plus the board I/O of
// the peripheral registers, the byte streams to the UART and whether it restarted the program, the sample stream to the audio output, the
// text memory's write port and the scroll position for the VGA display, and the byte stream from the
// keyboard, and the timer (see Peripherals). Soc connects whichever memory map the layout builds.
case class MemoryMapIo() extends Bundle {
  val ibus = slave(IBus())
  val dbus = slave(DBus())
  val sw = in Bits (8 bits)
  val btn = in Bits (5 bits)
  val led = out Bits (16 bits)
  val seg = out Bits (32 bits)
  val uartTx = master(Stream(Bits(8 bits)))
  val uartRx = slave(Stream(Bits(8 bits)))
  val restarted = in Bool ()
  val audio = master(Stream(Bits(8 bits)))
  val audioFree = in UInt (AudioPwm.freeBits bits)
  val vgaText = master(Flow(VgaTextWrite()))
  val vgaScroll = out UInt (VgaText.rowBits bits)
  val keys = slave(Stream(Bits(8 bits)))
  val keyLine = in Bits (32 bits)
  val ms = in UInt (32 bits)
}

trait MemoryPorts { self: Component =>
  val io: MemoryMapIo
}

// The memory layouts the SoC can be built with (README.md, section "地址表"). `name` is how
// BoardTopVerilog's argument names a layout.
//
//   harvard  separate instruction and data memories, both from address 0, as in the course
//            template (MemoryMap). The default: the course's programs and acceptance tests rely on it.
//   unified  one address map seen by both buses: a boot ROM at 0, RAM at 0x0001_0000 holding the
//            program image (code and data), the peripherals (UnifiedMemoryMap)
sealed abstract class MemoryLayout(val name: String, val description: String) {
  // The program BoardTopVerilog puts on the board when no program is named.
  def defaultProgram: String
  def build(program: Seq[BigInt]): Component with MemoryPorts
}

object MemoryLayout {
  case object Harvard extends MemoryLayout("harvard", "separate IMEM and DMEM, both from address 0") {
    def defaultProgram = "programs/fib"
    def build(program: Seq[BigInt]) = MemoryMap(program)
  }

  // `boot` are the boot ROM's words, normally Program.build(UnifiedMemoryMap.bootProgram).
  case class Unified(
      boot: Seq[BigInt],
      romBytes: Int = UnifiedMemoryMap.defaultRomBytes,
      ramBytes: Int = UnifiedMemoryMap.defaultRamBytes
  ) extends MemoryLayout("unified", "boot ROM at 0, program image in RAM at 0x0001_0000") {
    def defaultProgram = "c/shell"
    def build(program: Seq[BigInt]) = UnifiedMemoryMap(boot, program, romBytes, ramBytes)
  }

  val default: MemoryLayout = Harvard
  val names: Seq[String] = Seq("harvard", "unified")

  // The unified layout with the boot code from sw/boot/ and the default sizes.
  def unified(): Unified = Unified(Program.build(UnifiedMemoryMap.bootProgram))

  // Assembles the boot code only when the unified layout is asked for.
  def byName(name: String): Option[MemoryLayout] = name match {
    case "harvard" => Some(Harvard)
    case "unified" => Some(unified())
    case _         => None
  }
}

object MemoryImage {
  // The initial contents of a memory of `words` words: `content` from its first word, then zeros.
  def apply(content: Seq[BigInt], words: Int, what: String): Seq[BigInt] = {
    require(content.size <= words, s"the $what image has ${content.size} words, but the $what holds only $words")
    for ((w, i) <- content.zipWithIndex)
      require(w >= 0 && w.bitLength <= 32, f"$what word $i (offset 0x${i * 4}%x) is not a 32-bit value: $w")
    content ++ Seq.fill(words - content.size)(BigInt(0))
  }
}
