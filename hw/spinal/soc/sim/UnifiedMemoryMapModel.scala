package soc

// Reference model of UnifiedMemoryMap, the unified address map of README.md section "地址表", in
// plain Scala: one address map for both buses. Words are Longs holding unsigned 32-bit values.
class UnifiedMemoryMapModel(
    boot: Seq[BigInt],
    program: Seq[BigInt],
    romBytes: Int = UnifiedMemoryMap.defaultRomBytes,
    ramBytes: Int = UnifiedMemoryMap.defaultRamBytes
) {
  import UnifiedMemoryMap._
  checkSizes(romBytes, ramBytes)

  val romWords = romBytes / 4
  val ramWords = ramBytes / 4
  private val rom: IndexedSeq[Long] = MemoryImage(boot, romWords, "boot ROM").map(_.toLong).toIndexedSeq
  private val ram: Array[Long] = MemoryImage(program, ramWords, "RAM").map(_.toLong).toArray
  val peripherals = new PeripheralsModel

  def led: Long = peripherals.led
  def seg: Long = peripherals.seg

  def inRom(addr: Long): Boolean = addr < romBytes
  def inRam(addr: Long): Boolean = addr >= ramBase && addr < ramBase + ramBytes
  private def romIndex(addr: Long): Int = (addr >>> 2).toInt
  private def ramIndex(addr: Long): Int = ((addr - ramBase) >>> 2).toInt

  // The RAM word at ramBase + 4 * index.
  def ramWord(index: Int): Long = ram(index)

  // The boot ROM or RAM word that contains addr, 0 elsewhere: what a fetch reads.
  def fetch(pc: Long): Long =
    if (inRom(pc)) rom(romIndex(pc))
    else if (inRam(pc)) ram(ramIndex(pc))
    else 0

  // A load at addr, with the inputs of the peripheral registers as PeripheralsModel.read describes
  // them: the memories, and the peripheral registers too.
  def read(
      addr: Long,
      sw: Int,
      btn: Int,
      uart: UartView = UartView.idle,
      audioFree: Int = 0,
      key: Option[Int] = None,
      keyLine: Long = 0,
      ms: Long = 0
  ): Long =
    if (inRom(addr) || inRam(addr)) fetch(addr) else peripherals.read(addr, sw, btn, uart, audioFree, key, keyLine, ms)

  // Store at the clock edge: byte i of data is written when bit i of mask is set.
  // The boot ROM and unmapped addresses ignore it.
  def write(addr: Long, data: Long, mask: Int): Unit =
    if (inRam(addr)) ram(ramIndex(addr)) = PeripheralsModel.merge(ram(ramIndex(addr)), data, mask, 4)
    else peripherals.write(addr, data, mask)
}
