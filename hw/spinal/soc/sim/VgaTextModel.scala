package soc

// Reference model of the VGA text display, in plain Scala: the text memory and the picture it gives.
class VgaTextModel {
  import VgaText._

  // One 16-bit cell each, by row and column of the text memory.
  private val cells = Array.fill(memoryRows, memoryColumns)(0)

  def cell(row: Int, column: Int): Int = cells(row)(column)

  // A store to the text memory as the hardware sees it: word index, data, byte mask.
  def write(word: Int, data: Long, mask: Int): Unit =
    for (i <- 0 until 4 if (mask >> i & 1) == 1) {
      val byte = (data >> (8 * i) & 0xff).toInt
      val offset = word * 4 + i // in bytes
      val (row, column) = (offset / 256, offset % 256 / 2)
      val old = cells(row)(column)
      cells(row)(column) = if (offset % 2 == 0) (old & 0xff00) | byte else (old & 0x00ff) | (byte << 8)
    }

  // The colour (0xRGB) of the pixel at (x, y) of the picture.
  def pixel(x: Int, y: Int, scroll: Int): Int = {
    val c = cells((scroll + y / 16) % memoryRows)(x / 8)
    val lit = (VgaFont.rows((c & 0xff) * 16 + y % 16) >> (7 - x % 8) & 1) == 1
    VgaTextModel.color(if (lit) c >> 8 & 0xf else c >> 12 & 0xf)
  }

  // The whole picture, row after row from the top left.
  def picture(scroll: Int): Array[Int] =
    Array.tabulate(VgaMonitor.width * VgaMonitor.height)(i => pixel(i % VgaMonitor.width, i / VgaMonitor.width, scroll))
}

object VgaTextModel {
  // How the PC's colours are made, instead of the table in the hardware: bits 2, 1, 0 switch on red,
  // green and blue at 2/3, bit 3 adds 1/3 to all three. Colour 6 would be a dark yellow, but PC
  // monitors halved its green, which gives brown.
  def color(index: Int): Int =
    if (index == 6) 0xa50
    else {
      def level(bit: Int) = (if ((index >> bit & 1) == 1) 0xa else 0) + (if (index >= 8) 0x5 else 0)
      level(2) << 8 | level(1) << 4 | level(0)
    }
}
