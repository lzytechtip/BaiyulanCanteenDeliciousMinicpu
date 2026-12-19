package soc

// Reference model of Peripherals: the LED, switch, display, UART and button registers, in plain Scala.
// Words are Longs holding unsigned 32-bit values.
//
// The UART behind the registers is not modelled here: each cycle the caller says what its two byte
// streams show (UartView), and the model says what the registers do with them (uartTx, uartRxReady).
class PeripheralsModel {
  import Peripherals._

  var led: Long = 0 // 16 bits
  var seg: Long = 0 // 32 bits

  private def isWord(addr: Long, base: Long): Boolean = (addr >>> 2) == (base >>> 2)

  def hit(addr: Long): Boolean = all.exists(isWord(addr, _))

  // Word read at byte address addr, with the switches at sw, the buttons at btn and the UART streams
  // as `uart` shows them; 0 if addr is none of the registers.
  def read(addr: Long, sw: Int, btn: Int, uart: UartView = UartView.idle): Long =
    if (isWord(addr, ledAddr)) led
    else if (isWord(addr, swAddr)) sw & 0xffL
    else if (isWord(addr, segAddr)) seg
    else if (isWord(addr, uartDataAddr)) uart.rx.getOrElse(0).toLong
    else if (isWord(addr, uartStatusAddr)) uart.status
    else if (isWord(addr, btnAddr)) btn & 0x1fL
    else 0

  // Store at the clock edge, byte i written when bit i of mask is set; ignored elsewhere.
  def write(addr: Long, data: Long, mask: Int): Unit =
    if (isWord(addr, ledAddr)) led = PeripheralsModel.merge(led, data, mask, 2)
    else if (isWord(addr, segAddr)) seg = PeripheralsModel.merge(seg, data, mask, 4)

  // The byte a cycle offers to send (uartTx.valid and uartTx.payload): a store to the UART data
  // register with byte 0 enabled. Whether it is taken depends on txReady.
  def uartTx(addr: Long, write: Boolean, data: Long, mask: Int): Option[Int] =
    if (write && isWord(addr, uartDataAddr) && (mask & 1) == 1) Some((data & 0xff).toInt) else None

  // Whether a cycle takes the waiting received byte (uartRx.ready): a load of the UART data register.
  def uartRxReady(addr: Long, read: Boolean): Boolean = read && isWord(addr, uartDataAddr)
}

// What the UART's byte streams show the registers in one cycle: the received byte waiting to be
// read (uartRx.valid and payload), and whether a byte to send would be taken (uartTx.ready).
case class UartView(rx: Option[Int] = None, txReady: Boolean = true) {
  import Peripherals._
  def status: Long = (if (rx.isDefined) 1L << rxValidBit else 0L) | (if (txReady) 1L << txReadyBit else 0L)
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
