package soc

import spinal.core.sim._

// The VGA side of a memory map's ports (MemoryMapIo.vgaText, vgaScroll), for the simulations that
// drive a memory map directly: MemoryMapSim and UnifiedMemoryMapSim. `check` compares what the
// display is told each cycle with the model.
object VgaStreams {
  // In the middle of a cycle whose bus access is (addr, write, data, mask).
  def check(
      io: MemoryMapIo,
      model: PeripheralsModel,
      addr: Long,
      write: Boolean,
      data: Long,
      mask: Int,
      where: String
  ): Unit = {
    val text = io.vgaText
    val stored =
      if (text.valid.toBoolean) Some((text.address.toInt, text.data.toLong, text.mask.toInt)) else None
    val expected = model.vgaTextWrite(addr, write, data, mask)
    assert(stored == expected, s"$where: the VGA text memory gets $stored, expected $expected (word, data, mask)")
    assert(
      io.vgaScroll.toInt == model.vgaScroll,
      s"$where: scroll is ${io.vgaScroll.toInt}, expected ${model.vgaScroll}"
    )
  }

  def randomTextAddr(): Long = Peripherals.vgaTextBase + 4 * simRandom.nextInt(VgaText.textWords)

  // Directed cases for the scroll register and the text memory. cycle(addr, write, data, mask) runs
  // one checked bus cycle (a load when write is false) and returns the read data.
  def directed(cycle: (Long, Boolean, Long, Int) => Long): Unit = {
    import Peripherals._
    def read(addr: Long): Long = cycle(addr, false, 0, 0)
    def write(addr: Long, data: Long, mask: Int = 0xf): Unit = { cycle(addr, true, data, mask) }

    // Scroll: the low 5 bits are kept; only byte 0 matters.
    for (v <- 0 until 32) {
      write(vgaScrollAddr, 0xffffffe0L | v)
      assert(read(vgaScrollAddr) == v, s"VGA scroll after storing $v")
    }
    for (mask <- 0 until 16) {
      write(vgaScrollAddr, 0x0a)
      write(vgaScrollAddr, 0x05050505L, mask)
      assert(read(vgaScrollAddr) == (if ((mask & 1) == 1) 0x05 else 0x0a), s"VGA scroll with byte mask $mask")
    }
    // Text memory: every word, then each mask. It reads 0.
    for (i <- 0 until VgaText.textWords) write(vgaTextBase + 4 * i, 0x9e3779b9L * i & 0xffffffffL)
    for (mask <- 0 until 16) write(vgaTextBase + 0x104, 0x1f421f41L, mask)
    val end = vgaTextBase + VgaText.textBytes
    for (a <- Seq(vgaTextBase, vgaTextBase + 0x104, end - 4))
      assert(read(a) == 0, "the VGA text memory does not read 0")
    // Just outside nothing is stored (the check in `cycle` sees it).
    for (a <- Seq(vgaTextBase - 4, end, end + VgaText.textBytes)) write(a, 0xffffffffL)
  }
}
