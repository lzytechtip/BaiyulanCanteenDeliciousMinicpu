package soc

import spinal.core._
import spinal.core.sim._

import scala.collection.mutable

// The PC's end of a serial line in simulation, at the bit level: 8N1 frames, least significant
// bit first. Times are in simulation time units; `bitTime` is one bit
// (UartPort.cyclesPerBit(divider) * clock period). Used by UartPortSim and BoardTopSim.
object UartSerial {
  // Drives `pin` with one frame: start bit (low), 8 data bits, stop bit (high). `bitTime` may be
  // a little off the receiver's, as a real PC's baud rate is.
  def send(pin: Bool, byte: Int, bitTime: Long): Unit = {
    pin #= false
    sleep(bitTime)
    for (i <- 0 until 8) {
      pin #= ((byte >> i) & 1) == 1
      sleep(bitTime)
    }
    pin #= true
    sleep(bitTime)
  }

  // Watches `pin` for frames and puts each byte into `received`, in order. Checks the framing:
  // the start bit is still low in its middle, the stop bit high. Runs until the simulation ends.
  def monitor(pin: Bool, bitTime: Long, received: mutable.Queue[Int], name: String) = fork {
    waitUntil(pin.toBoolean)
    while (true) {
      waitUntil(!pin.toBoolean) // falling edge: start bit
      sleep(bitTime / 2)
      assert(!pin.toBoolean, s"$name: start bit not low in its middle (a glitch on the line)")
      var byte = 0
      for (i <- 0 until 8) {
        sleep(bitTime)
        if (pin.toBoolean) byte |= 1 << i
      }
      sleep(bitTime)
      assert(pin.toBoolean, f"$name: stop bit of 0x$byte%02x is not high")
      received.enqueue(byte)
      sleep(bitTime / 4) // stay inside the stop bit; the next start bit is a new falling edge
    }
  }
}
