package soc

import spinal.core._
import spinal.lib._
import spinal.lib.com.uart._

// The serial port: SpinalHDL's UartCtrl with a byte FIFO on each side. Fixed frame format 8N1
// (8 data bits, no parity, 1 stop bit); the baud rate is set when the hardware is built.
//
//   tx    bytes to send. Accepted while the TX FIFO has room (tx.ready); sent in order.
//   rx    bytes received, oldest first. A byte that arrives while the RX FIFO is full is lost.
//   uart  the two pins. rxd may change at any time: UartCtrl puts it through BufferCC itself.
//         txd is a register that is high (idle) during reset.
//
// UartCtrl samples each bit `samplesPerBit` times; between two samples it counts clockDivider + 1
// clock cycles, so one bit takes (clockDivider + 1) * samplesPerBit cycles. Use
// UartPort.clockDivider to get it from the clock frequency and the baud rate.
//
//   lineBreak  high while the other end sends a break: rxd low for more than 13 bits, which no byte does
//         (0x00 holds it low for 9). The first bits of a break look like bytes: up to two bytes of
//         rubbish go into the RX FIFO.
//
// While lineBreak is high, bytes from tx are thrown away. So rxd must idle high, as it does when the
// USB-UART chip is connected.
case class UartPort(clockDivider: Int, fifoDepth: Int = UartPort.defaultFifoDepth) extends Component {
  require(clockDivider >= 0, s"clockDivider = $clockDivider must not be negative")
  require(fifoDepth >= 1, s"fifoDepth = $fifoDepth must be at least 1")

  val io = new Bundle {
    val tx = slave(Stream(Bits(8 bits)))
    val rx = master(Stream(Bits(8 bits)))
    val uart = master(Uart())
    val lineBreak = out Bool ()
  }

  val ctrl = new UartCtrl(UartPort.generics)
  ctrl.io.config.clockDivider := clockDivider
  ctrl.io.config.frame.dataLength := 7 // 8 data bits
  ctrl.io.config.frame.parity := UartParityType.NONE
  ctrl.io.config.frame.stop := UartStopType.ONE
  ctrl.io.writeBreak := False
  ctrl.io.uart <> io.uart
  io.lineBreak := ctrl.io.readBreak

  io.tx.queue(fifoDepth) >> ctrl.io.write
  // ctrl.io.read does not wait for ready: each byte is valid for one cycle only. The FIFO takes it
  // when it has room; otherwise the byte is dropped.
  ctrl.io.read.queue(fifoDepth) >> io.rx
}

object UartPort {
  val baudrate = 115200
  val defaultFifoDepth = 16

  // UartCtrl's defaults: 1 + 5 + 2 = 8 samples per bit, the middle 5 decide by majority vote.
  val generics = UartCtrlGenerics()
  val samplesPerBit: Int = generics.rxSamplePerBit

  // The clockDivider that gives `baud` with a clock of `clock`, rounded to the nearest whole value.
  // 25 MHz, 115200 baud: 25e6 / 115200 / 8 = 27.13, so 27 cycles per sample, clockDivider = 26,
  // 216 cycles per bit = 115741 baud, 0.47 % fast. UART tolerates a few percent.
  def clockDivider(clock: HertzNumber, baud: Int = baudrate): Int = {
    val cyclesPerSample = (clock.toBigDecimal / baud / samplesPerBit).setScale(0, BigDecimal.RoundingMode.HALF_UP).toInt
    require(cyclesPerSample >= 1, s"$clock is too slow for $baud baud")
    cyclesPerSample - 1
  }

  // Clock cycles per bit for a clockDivider.
  def cyclesPerBit(clockDivider: Int): Int = (clockDivider + 1) * samplesPerBit
}
