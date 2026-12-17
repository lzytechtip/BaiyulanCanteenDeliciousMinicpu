package soc

// Reference model of MemoryMap, the address map of README.md section "地址表", in plain Scala.
// Words are Longs holding unsigned 32-bit values.
class MemoryMapModel(program: Seq[BigInt]) {
  import MemoryMap._

  private val imem: IndexedSeq[Long] = image(program).map(_.toLong).toIndexedSeq
  private val dmem = Array.fill[Long](dmemWords)(0)
  var led: Long = 0 // 16 bits
  var seg: Long = 0 // 32 bits

  private def inLowMemory(addr: Long): Boolean = (addr >>> 12) == 0
  private def wordIndex(addr: Long): Int = ((addr >>> 2) & 0x3ff).toInt
  private def isWord(addr: Long, base: Long): Boolean = (addr >>> 2) == (base >>> 2)

  // Instruction at byte address pc (instruction space).
  def fetch(pc: Long): Long = if (inLowMemory(pc)) imem(wordIndex(pc)) else 0

  // Word read from the data space at byte address addr, with the switches at sw.
  def read(addr: Long, sw: Int): Long =
    if (inLowMemory(addr)) dmem(wordIndex(addr))
    else if (isWord(addr, ledAddr)) led
    else if (isWord(addr, swAddr)) sw & 0xffL
    else if (isWord(addr, segAddr)) seg
    else 0

  // Store at the clock edge: byte i of data is written when bit i of mask is set.
  def write(addr: Long, data: Long, mask: Int): Unit = {
    def merge(old: Long, bytes: Int): Long =
      (0 until bytes).foldLeft(old) { (acc, i) =>
        val m = 0xffL << (8 * i)
        if ((mask >> i & 1) == 1) (acc & ~m) | (data & m) else acc
      }
    if (inLowMemory(addr)) dmem(wordIndex(addr)) = merge(dmem(wordIndex(addr)), 4)
    else if (isWord(addr, ledAddr)) led = merge(led, 2)
    else if (isWord(addr, segAddr)) seg = merge(seg, 4)
  }
}
