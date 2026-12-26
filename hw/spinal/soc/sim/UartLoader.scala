package soc

import spinal.core._
import spinal.core.sim._

import java.util.zip.CRC32
import scala.collection.mutable

// The PC's side of the bootloader in simulation: what sw/host/load.py does, on the pins. The protocol is
// described in sw/boot/boot.S. Used by BootSim and BoardTopSim.
//
//   rxd       the board's uart_rxd, driven here
//   received  the bytes the board sends, filled by UartSerial.monitor; what this class expects is taken out
//   bitTime   one bit, in simulation time units
class UartLoader(rxd: Bool, received: mutable.Queue[Int], bitTime: Long, what: String) {

  // Holds the line low for `bits` bits, then lets it go.
  def sendBreak(bits: Double = 30): Unit = {
    rxd #= false
    sleep((bits * bitTime).toLong)
    rxd #= true
  }

  // Waits until the board has sent `expected`, skipping what an interrupted program may have sent before.
  def expect(expected: String, maxBits: Int = 2000): Unit = {
    var waited = 0
    def got = received.map(_.toChar).mkString
    while (!got.contains(expected)) {
      assert(waited < maxBits, s"""$what: the board sent "$got", expected "$expected"""")
      sleep(bitTime)
      waited += 1
    }
    received.remove(0, got.indexOf(expected) + expected.length)
  }

  def send(bytes: Seq[Int]): Unit = for (b <- bytes) UartSerial.send(rxd, b, bitTime)

  // Restarts the board with a break, loads the program and waits until the board has taken it.
  def load(program: Seq[BigInt]): Unit = {
    sendBreak()
    expect("BOOT")
    send(UartLoader.frame(program))
    expect("K")
  }
}

object UartLoader {
  def bytes(word: BigInt): Seq[Int] = (0 until 4).map(i => ((word >> (8 * i)) & 0xff).toInt)

  // The start byte, the length, the image and the CRC. `length` differs from the real one only in tests.
  def frame(program: Seq[BigInt], length: Option[BigInt] = None): Seq[Int] = {
    val body = bytes(length.getOrElse(BigInt(4 * program.size))) ++ program.flatMap(bytes)
    val crc = new CRC32
    crc.update(body.map(_.toByte).toArray)
    0x55 +: (body ++ bytes(crc.getValue))
  }
}
