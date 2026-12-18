package soc

// Reference model of Peripherals: the LED, switch and display registers, in plain Scala.
// Words are Longs holding unsigned 32-bit values.
class PeripheralsModel {
  import Peripherals._

  var led: Long = 0 // 16 bits
  var seg: Long = 0 // 32 bits

  private def isWord(addr: Long, base: Long): Boolean = (addr >>> 2) == (base >>> 2)

  def hit(addr: Long): Boolean = isWord(addr, ledAddr) || isWord(addr, swAddr) || isWord(addr, segAddr)

  // Word read at byte address addr, with the switches at sw; 0 if addr is none of the registers.
  def read(addr: Long, sw: Int): Long =
    if (isWord(addr, ledAddr)) led
    else if (isWord(addr, swAddr)) sw & 0xffL
    else if (isWord(addr, segAddr)) seg
    else 0

  // Store at the clock edge, byte i written when bit i of mask is set; ignored elsewhere.
  def write(addr: Long, data: Long, mask: Int): Unit =
    if (isWord(addr, ledAddr)) led = PeripheralsModel.merge(led, data, mask, 2)
    else if (isWord(addr, segAddr)) seg = PeripheralsModel.merge(seg, data, mask, 4)
}

object PeripheralsModel {
  // `old` with its low `bytes` bytes replaced by those of `data` where `mask` has a 1.
  def merge(old: Long, data: Long, mask: Int, bytes: Int): Long =
    (0 until bytes).foldLeft(old) { (acc, i) =>
      val m = 0xffL << (8 * i)
      if ((mask >> i & 1) == 1) (acc & ~m) | (data & m) else acc
    }
}
