package soc

// Reference model of Peripherals: the LED, switch, display, UART, button, audio, VGA and
// keyboard registers, in plain Scala. Words are Longs holding unsigned 32-bit values.
//
// The UART, the audio output and the keyboard behind the registers are not modelled here: each cycle the
// caller says what their streams show (UartView, audioFree, key), and the model says what the registers do
// with them (uartTx, uartRxReady, audioSample, keyReady). The same goes for the VGA text memory (vgaTextWrite), which
// VgaTextModel models.
class PeripheralsModel {
  import Peripherals._

  var led: Long = 0 // 16 bits
  var seg: Long = 0 // 32 bits
  var vgaScroll: Int = 0 // 5 bits

  private def isWord(addr: Long, base: Long): Boolean = (addr >>> 2) == (base >>> 2)

  def hit(addr: Long): Boolean = all.exists(isWord(addr, _))

  // Word read at byte address addr, with the switches at sw, the buttons at btn, the UART streams
  // as `uart` shows them, room for audioFree samples in the audio FIFO and `key` waiting from the keyboard;
  // 0 if addr is none of the registers. `keyLine` is what the keyboard port shows of its wires, `ms` what the
  // timer shows.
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
    if (isWord(addr, ledAddr)) led
    else if (isWord(addr, swAddr)) sw & 0xffL
    else if (isWord(addr, segAddr)) seg
    else if (isWord(addr, uartDataAddr)) uart.rx.getOrElse(0).toLong
    else if (isWord(addr, uartStatusAddr)) uart.status
    else if (isWord(addr, btnAddr)) btn & 0x1fL
    else if (isWord(addr, audioFreeAddr)) audioFree.toLong
    else if (isWord(addr, vgaScrollAddr)) vgaScroll.toLong
    else if (isWord(addr, keyboardAddr)) key.fold(0L)(b => 0x100L | b)
    else if (isWord(addr, keyLineAddr)) keyLine
    else if (isWord(addr, timerAddr)) ms
    else 0

  // Store at the clock edge, byte i written when bit i of mask is set; ignored elsewhere.
  def write(addr: Long, data: Long, mask: Int): Unit =
    if (isWord(addr, ledAddr)) led = PeripheralsModel.merge(led, data, mask, 2)
    else if (isWord(addr, segAddr)) seg = PeripheralsModel.merge(seg, data, mask, 4)
    else if (isWord(addr, vgaScrollAddr)) vgaScroll = PeripheralsModel.merge(vgaScroll, data, mask, 1).toInt & 0x1f

  // The byte a cycle offers to send (uartTx.valid and uartTx.payload): a store to the UART data
  // register with byte 0 enabled. Whether it is taken depends on txReady.
  def uartTx(addr: Long, write: Boolean, data: Long, mask: Int): Option[Int] =
    if (write && isWord(addr, uartDataAddr) && (mask & 1) == 1) Some((data & 0xff).toInt) else None

  // Whether a cycle takes the waiting received byte (uartRx.ready): a load of the UART data register.
  def uartRxReady(addr: Long, read: Boolean): Boolean = read && isWord(addr, uartDataAddr)

  // Whether a cycle takes the waiting byte from the keyboard (keys.ready): a load of the keyboard register.
  def keyReady(addr: Long, read: Boolean): Boolean = read && isWord(addr, keyboardAddr)

  // The sample a cycle offers to the audio FIFO (audio.valid and audio.payload): a store to the audio
  // data register with byte 0 enabled. Whether it is taken depends on the room in the FIFO.
  def audioSample(addr: Long, write: Boolean, data: Long, mask: Int): Option[Int] =
    if (write && isWord(addr, audioDataAddr) && (mask & 1) == 1) Some((data & 0xff).toInt) else None

  // What a cycle stores into the VGA text memory (vgaText): word index, data and byte mask.
  def vgaTextWrite(addr: Long, write: Boolean, data: Long, mask: Int): Option[(Int, Long, Int)] =
    if (write && addr >= vgaTextBase && addr < vgaTextBase + 8192) Some((((addr - vgaTextBase) / 4).toInt, data, mask))
    else None
}

// What the UART's byte streams show the registers in one cycle: the received byte waiting to be
// read (uartRx.valid and payload), and whether a byte to send would be taken (uartTx.ready); and whether
// a break has restarted the program.
case class UartView(rx: Option[Int] = None, txReady: Boolean = true, restarted: Boolean = false) {
  import Peripherals._
  def status: Long =
    Seq(rx.isDefined -> rxValidBit, txReady -> txReadyBit, restarted -> restartedBit).collect { case (true, bit) =>
      1L << bit
    }.sum
}

object UartView {
  // Nothing received, room to send: what the registers see when no one uses the UART.
  val idle = UartView()
}

object PeripheralsModel {
  // `old` with its low `bytes` bytes replaced by those of `data` where `mask` has a 1.
  def merge(old: Long, data: Long, mask: Int, bytes: Int): Long =
    (0 until bytes).foldLeft(old) { (acc, i) =>
      val m = 0xffL << (8 * i)
      if ((mask >> i & 1) == 1) (acc & ~m) | (data & m) else acc
    }
}
