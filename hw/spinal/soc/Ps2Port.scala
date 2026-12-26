package soc

import spinal.core._
import spinal.lib._

// The two wires of a PS/2 device. The device drives both; it is the master of this bundle.
case class Ps2Pins() extends Bundle with IMasterSlave {
  val clk = Bool()
  val data = Bool()

  override def asMaster(): Unit = out(clk, data)
}

// The receiving side of a PS/2 keyboard port, with a byte FIFO. On the EGo1 a USB keyboard plugged
// into J4 arrives here as PS/2: a PIC24 on the board translates (user manual, section 10).
//
//   keys  the bytes received (scan codes), oldest first. A byte that arrives while the FIFO is full
//         is lost.
//   line  what came over the wires, bad frames too, to find out what a keyboard really sends: the low 16 bits
//         count the clock pulses (one per bit, wrapping), bits 26 to 16 are the last 11 bits, the oldest
//         in bit 16. After a whole frame that is the start bit, the data, the parity and the stop bit.
//   ps2   the two pins. They may change at any time: both go through BufferCC here.
//
// The keyboard sends each byte as a frame of 11 bits, and one clock pulse with each bit. It changes
// the data while the clock is high, so the data is read at the falling edge:
//
//   start bit (0), 8 data bits (least significant first), parity bit, stop bit (1)
//
// The parity is odd: the 8 data bits and the parity bit together hold an odd number of ones. A frame
// with a wrong parity or stop bit is dropped. Both wires are high when nothing is sent.
//
// The PS/2 clock (10 to 16.7 kHz) is far slower than the SoC clock, so it is not used as a clock: it is
// sampled like any other input.
//   filterCycles   a new clock level counts once it has lasted this many cycles, so that shorter
//                  glitches make no bits
//   timeoutCycles  a frame with no falling edge for this long is given up. Without this, one missed
//                  edge would shift every later byte.
//
// Receive only: the port never pulls the wires low, so it cannot send commands to the keyboard (which is
// how a PC switches its Caps Lock light).
case class Ps2Port(
    filterCycles: Int = Ps2Port.filterCycles,
    timeoutCycles: Int = Ps2Port.timeoutCycles,
    fifoDepth: Int = Ps2Port.defaultFifoDepth
) extends Component {
  require(filterCycles >= 2, s"filterCycles = $filterCycles must be at least 2")
  require(timeoutCycles > filterCycles, s"timeoutCycles = $timeoutCycles must be more than filterCycles")
  require(fifoDepth >= 1, s"fifoDepth = $fifoDepth must be at least 1")

  val io = new Bundle {
    val ps2 = slave(Ps2Pins())
    val keys = master(Stream(Bits(8 bits)))
    val line = out Bits (32 bits)
  }

  val clkNow = BufferCC(io.ps2.clk, init = True)
  val dataNow = BufferCC(io.ps2.data, init = True)

  // The clock without its glitches: follows clkNow once that has differed for filterCycles cycles.
  val clkLevel = RegInit(True)
  val differs = Reg(UInt(log2Up(filterCycles) bits)) init 0
  when(clkNow === clkLevel) {
    differs := 0
  } elsewhen (differs === filterCycles - 1) {
    clkLevel := clkNow
    differs := 0
  } otherwise {
    differs := differs + 1
  }
  val bitNow = clkLevel.fall(initAt = True) // one cycle per bit: dataNow is the bit

  val pulses = Reg(UInt(16 bits)) init 0
  val lastBits = Reg(Bits(11 bits)) init 0
  when(bitNow) {
    pulses := pulses + 1
    lastBits := dataNow ## lastBits(10 downto 1)
  }
  io.line := (lastBits ## pulses).resized

  // Bits of the current frame received so far: 0 = between frames, 10 = only the stop bit is missing.
  val count = Reg(UInt(4 bits)) init 0
  // The last 9 bits received. When the stop bit arrives: the parity bit, then the data.
  val shift = Reg(Bits(9 bits)) init 0
  val silence = Reg(UInt(log2Up(timeoutCycles) bits)) init 0

  val received = Flow(Bits(8 bits))
  received.valid := False
  received.payload := shift(7 downto 0)

  when(bitNow) {
    silence := 0
    when(count === 0) {
      when(!dataNow) { count := 1 } // anything but a start bit is ignored
    } elsewhen (count === 10) {
      count := 0
      received.valid := dataNow && shift.xorR
    } otherwise {
      count := count + 1
      shift := dataNow ## shift(8 downto 1)
    }
  } elsewhen (count =/= 0) {
    silence := silence + 1
    when(silence === timeoutCycles - 1) {
      count := 0
      silence := 0
    }
  }

  // toStream drops what the FIFO has no room for.
  received.toStream.queue(fifoDepth) >> io.keys
}

object Ps2Port {
  // The defaults, at the board's SoC clock: 1.28 us, short against the at least 30 us of each clock level,
  // and 1 ms, long against the at most 100 us between two bits.
  def filterCycles: Int = 32
  def timeoutCycles: Int = (BoardTop.socFrequency.toBigDecimal / 1000).toInt
  // One keystroke is 3 bytes (6 with Shift), so this is several keystrokes typed while the program is busy.
  val defaultFifoDepth = 32
}
