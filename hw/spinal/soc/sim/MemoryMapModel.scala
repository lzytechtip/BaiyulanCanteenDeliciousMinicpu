package soc

// Reference model of MemoryMap, the harvard address map of README.md section "地址表", in plain
// Scala. Words are Longs holding unsigned 32-bit values.
class MemoryMapModel(program: Seq[BigInt]) {
  import MemoryMap._

  private val imem: IndexedSeq[Long] = image(program).map(_.toLong).toIndexedSeq
  private val dmem = Array.fill[Long](dmemWords)(0)
  val peripherals = new PeripheralsModel

  def led: Long = peripherals.led
  def seg: Long = peripherals.seg

  private def inLowMemory(addr: Long): Boolean = (addr >>> 12) == 0
  private def wordIndex(addr: Long): Int = ((addr >>> 2) & 0x3ff).toInt

  // Instruction at byte address pc (instruction space).
  def fetch(pc: Long): Long = if (inLowMemory(pc)) imem(wordIndex(pc)) else 0

  // Word read from the data space at byte address addr, with the inputs of the peripheral registers
  // as PeripheralsModel.read describes them.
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
    if (inLowMemory(addr)) dmem(wordIndex(addr)) else peripherals.read(addr, sw, btn, uart, audioFree, key, keyLine, ms)

  // Store at the clock edge: byte i of data is written when bit i of mask is set.
  def write(addr: Long, data: Long, mask: Int): Unit =
    if (inLowMemory(addr)) dmem(wordIndex(addr)) = PeripheralsModel.merge(dmem(wordIndex(addr)), data, mask, 4)
    else peripherals.write(addr, data, mask)
}
