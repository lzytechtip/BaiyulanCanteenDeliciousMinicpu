package soc

import spinal.core._
import spinal.core.sim._

import scala.collection.mutable

// Checks Ps2Port on its own, built as for the board: the test plays the keyboard on the two pins
// (Ps2Keyboard) and takes the bytes from the stream. The reference is a plain queue: every good frame comes
// out once, in order, and nothing else does.
//
// A real keyboard's clock period is 60 to 100 us, 1500 to 2500 cycles of the SoC clock. Most tests use a much
// faster keyboard to save time; the port only has to see each clock level for filterCycles cycles.
object Ps2PortSim extends App {
  val period = 10
  val socHz = BoardTop.socFrequency.toDouble
  val realBits = Seq(16700, 12500, 10000).map(hz => (socHz / hz).round) // cycles per bit
  val fastBit = 4L * Ps2Port.filterCycles

  // The filter must be well below the shortest clock level (30 us), the timeout well above the longest bit.
  assert(Ps2Port.filterCycles / socHz < 30e-6 / 4, "the glitch filter is too slow for a PS/2 clock")
  assert(Ps2Port.timeoutCycles / socHz > 2 * 100e-6, "the timeout is too short for a PS/2 clock")

  Config.sim.compile(Ps2Port()).doSim(seed = 42) { dut =>
    val cd = dut.clockDomain
    val pins = dut.io.ps2
    Ps2Keyboard.idle(pins)
    dut.io.keys.ready #= false
    cd.forkStimulus(period = period)
    cd.waitSampling(4)

    // Takes the bytes out of the port; `readChance` is how likely it is ready in a cycle, in percent.
    val received = mutable.ArrayBuffer[Int]()
    var readChance = 100
    cd.onSamplings {
      if (dut.io.keys.valid.toBoolean && dut.io.keys.ready.toBoolean) received += dut.io.keys.payload.toInt
      dut.io.keys.ready #= simRandom.nextInt(100) < readChance
    }

    def hex(bytes: Iterable[Int]) = bytes.map(b => f"$b%02x").mkString("[", " ", "]")
    // Checks what came out since the last check.
    def expect(bytes: Seq[Int], what: String): Unit = {
      cd.waitSampling(2 * Ps2Port.defaultFifoDepth)
      assert(received == bytes, s"$what: received ${hex(received)}, expected ${hex(bytes)}")
      received.clear()
    }
    def send(byte: Int, bitCycles: Long = fastBit): Unit = Ps2Keyboard.send(pins, byte, bitCycles * period)
    def waitTimeout(): Unit = cd.waitSampling(Ps2Port.timeoutCycles + 2 * Ps2Port.filterCycles)

    // What the port shows of its wires: the pulses since the start, and the last 11 bits.
    var pulses = 0
    def expectLine(newPulses: Int, frame: Int, what: String): Unit = {
      pulses = (pulses + newPulses) & 0xffff
      val line = dut.io.line.toLong
      val wanted = frame.toLong << 16 | pulses
      assert(line == wanted, f"$what: the line register shows 0x$line%08x, expected 0x$wanted%08x")
    }

    // 1. Every byte value, back to back.
    for (b <- 0 until 256) send(b)
    expect(0 until 256, "all byte values")
    // 0xFF: stop bit 1, parity 1, eight ones, start bit 0.
    expectLine(256 * 11, 0x7fe, "all byte values")
    // Frames that are dropped show too: 0x11 with parity 0 instead of 1, 0x12 with stop bit 0.
    Ps2Keyboard.send(pins, 0x11, fastBit * period, parityError = true)
    expect(Nil, "0x11 with a wrong parity bit")
    expectLine(11, 0x422, "0x11 with a wrong parity bit")
    Ps2Keyboard.send(pins, 0x12, fastBit * period, stopBit = false)
    expect(Nil, "0x12 with a wrong stop bit")
    expectLine(11, 0x224, "0x12 with a wrong stop bit")

    // 2. At the speeds of real keyboards.
    for (bit <- realBits) {
      val bytes = Seq(0x1c, 0xf0, 0x1c, 0x00, 0xff)
      bytes.foreach(send(_, bit))
      expect(bytes, s"$bit cycles per bit")
    }

    // 3. The FIFO: with nobody reading, the first `depth` bytes are kept and the rest are lost; afterwards
    //    the port works on.
    val depth = Ps2Port.defaultFifoDepth
    readChance = 0
    cd.waitSampling(2)
    for (i <- 0 until depth + 3) send(0x40 + i)
    expect(Nil, "nobody reading")
    readChance = 100
    expect((0 until depth).map(0x40 + _), "a full FIFO")
    send(0x99)
    expect(Seq(0x99), "after a full FIFO")

    // 4. Bad frames are dropped, and the next good one is received.
    for (b <- Seq(0x00, 0x1c, 0xf0, 0xff)) {
      Ps2Keyboard.send(pins, b, fastBit * period, parityError = true)
      expect(Nil, f"0x$b%02x with a wrong parity bit")
      send(b)
      expect(Seq(b), f"0x$b%02x after a wrong parity bit")
      Ps2Keyboard.send(pins, b, fastBit * period, stopBit = false)
      expect(Nil, f"0x$b%02x with a wrong stop bit")
      send(b)
      expect(Seq(b), f"0x$b%02x after a wrong stop bit")
    }

    // 5. A frame that breaks off after any number of bits is given up after the timeout.
    for (bits <- 1 to 10) {
      Ps2Keyboard.send(pins, 0x00, fastBit * period, bits = bits)
      waitTimeout()
      send(0x5a)
      expect(Seq(0x5a), s"after a frame of $bits bits")
    }
    // A clock pulse with the data high is no start bit: it changes nothing, even without a timeout.
    pins.clk #= false
    cd.waitSampling(2 * Ps2Port.filterCycles)
    pins.clk #= true
    cd.waitSampling(2 * Ps2Port.filterCycles)
    send(0x5a)
    expect(Seq(0x5a), "after a clock pulse without a start bit")
    // Long silences between frames are normal.
    waitTimeout()
    waitTimeout()
    send(0x29)
    expect(Seq(0x29), "after a long silence")

    // 6. Glitches on the clock, just too short to count, in the middle of every clock level.
    for (b <- Seq(0x55, 0xaa, 0x1c)) {
      Ps2Keyboard.send(pins, b, realBits.head * period, glitch = (Ps2Port.filterCycles - 1) * period)
      expect(Seq(b), f"0x$b%02x with clock glitches")
    }

    // 7. Random bytes at random speeds with random pauses, one in ten with a wrong parity bit, read at
    //    random times.
    readChance = 1
    val good = mutable.ArrayBuffer[Int]()
    for (_ <- 0 until 1000) {
      val b = simRandom.nextInt(256)
      val bad = simRandom.nextInt(10) == 0
      Ps2Keyboard.send(pins, b, (fastBit + simRandom.nextInt(200)) * period + simRandom.nextInt(period), bad)
      if (!bad) good += b
      if (simRandom.nextInt(4) == 0) sleep(simRandom.nextInt(5000) * period)
    }
    readChance = 100
    expect(good.toSeq, "random bytes")

    println(s"Ps2PortSim passed: ${good.size} good frames of 1000 random ones received in order")
  }
}
