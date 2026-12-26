package soc

import spinal.core._
import spinal.core.sim._

import scala.collection.mutable

// Checks UartPort on its own: the test plays both the PC at the far end of the serial line
// (UartSerial) and the registers that push and pop the byte streams. The reference is a plain
// queue: bytes come out in the order they went in, none lost, none made up, except for the bytes
// that the port is documented to drop (offered while tx.ready is low, received while the RX FIFO
// is full). While bytes go over the line, whatever they are, lineBreak must stay low; a real break
// must raise it, once, and afterwards both directions work again.
//
// A small clockDivider keeps it fast; the baud rate does not change the logic. The board's divider
// is checked separately: UartPort.clockDivider must give 115200 baud within 1 % at 25 MHz.
object UartPortSim extends App {
  val boardDivider = UartPort.clockDivider(BoardTop.socFrequency)
  val boardBaud = BoardTop.socFrequency.toDouble / UartPort.cyclesPerBit(boardDivider)
  assert(math.abs(boardBaud / UartPort.baudrate - 1) < 0.01, s"board baud rate $boardBaud is more than 1 % off 115200")
  println(
    f"board: clockDivider $boardDivider, ${UartPort.cyclesPerBit(boardDivider)} cycles per bit, $boardBaud%.0f baud"
  )

  val divider = 2
  val depth = UartPort.defaultFifoDepth
  val period = 10
  val bitTime = UartPort.cyclesPerBit(divider).toLong * period

  Config.sim.compile(UartPort(divider)).doSim(seed = 42) { dut =>
    val cd = dut.clockDomain
    dut.io.uart.rxd #= true // line idle
    dut.io.tx.valid #= false
    dut.io.tx.payload #= 0
    dut.io.rx.ready #= false
    cd.forkStimulus(period = period)
    cd.waitSampling(4)

    val sentOnLine = mutable.Queue[Int]() // what came out of txd, decoded
    UartSerial.monitor(dut.io.uart.txd, bitTime, sentOnLine, "txd")

    var breaks = 0 // times lineBreak went high
    var lineBreakBefore = false
    cd.onSamplings {
      val now = dut.io.lineBreak.toBoolean
      if (now && !lineBreakBefore) breaks += 1
      lineBreakBefore = now
    }

    // Offers `byte` on tx for one cycle; returns whether it was taken.
    def offer(byte: Int): Boolean = {
      dut.io.tx.valid #= true
      dut.io.tx.payload #= byte
      cd.waitSampling()
      val taken = dut.io.tx.ready.toBoolean
      dut.io.tx.valid #= false
      taken
    }
    // Pops the received bytes waiting in the RX FIFO, one per cycle, until it is empty.
    def drain(): Seq[Int] = {
      val out = mutable.ArrayBuffer[Int]()
      dut.io.rx.ready #= true
      cd.waitSampling()
      while (dut.io.rx.valid.toBoolean) {
        out += dut.io.rx.payload.toInt
        cd.waitSampling()
      }
      dut.io.rx.ready #= false
      out.toSeq
    }
    def waitBits(n: Int): Unit = cd.waitSampling((n * UartPort.cyclesPerBit(divider)))
    def hex(bytes: Iterable[Int]) = bytes.map(b => f"$b%02x").mkString(" ")

    // 1. Sending: edge values back to back, as fast as tx.ready allows. The line idles high.
    assert(dut.io.uart.txd.toBoolean, "txd must idle high")
    val edge = Seq(0x00, 0xff, 0x55, 0xaa, 0x01, 0x80, 0x7f, 0xfe)
    for (b <- edge) while (!offer(b)) {}
    waitBits(10 * (edge.size + 2))
    assert(sentOnLine.toSeq == edge, s"sent ${hex(edge)}, the line carried ${hex(sentOnLine)}")
    sentOnLine.clear()

    // 2. The TX FIFO: offer bytes every cycle while one is being sent. Up to the FIFO depth are
    //    taken, then tx.ready drops and further bytes are not taken; the taken ones all go out.
    val taken = mutable.ArrayBuffer[Int]()
    for (i <- 0 until 3 * depth) if (offer(0x30 + i)) taken += 0x30 + i
    assert(taken.size >= depth && taken.size <= depth + 2, s"${taken.size} bytes taken with a FIFO of $depth")
    assert(taken == (0x30 until 0x30 + taken.size), s"taken out of order: ${hex(taken)}")
    waitBits(10 * (taken.size + 2))
    assert(sentOnLine.toSeq == taken, s"the line carried ${hex(sentOnLine)}, expected ${hex(taken)}")
    sentOnLine.clear()

    // 3. Receiving: edge values, each read before the next arrives.
    for (b <- edge) {
      UartSerial.send(dut.io.uart.rxd, b, bitTime)
      waitBits(1)
      val got = drain()
      assert(got == Seq(b), f"sent 0x$b%02x on rxd, received ${hex(got)}")
    }

    // 4. The RX FIFO: depth + 4 bytes arrive while nothing reads. The first `depth` are kept,
    //    the rest are dropped; after reading, the port receives again.
    val flood = (0 until depth + 4).map(i => (0xc0 + i) & 0xff)
    for (b <- flood) UartSerial.send(dut.io.uart.rxd, b, bitTime)
    waitBits(1)
    val kept = drain()
    assert(kept == flood.take(depth), s"after a flood of ${flood.size}, read ${hex(kept)}, expected the first $depth")
    UartSerial.send(dut.io.uart.rxd, 0x99, bitTime)
    waitBits(1)
    assert(drain() == Seq(0x99), "no byte received after the RX FIFO was full")

    // 5. Random traffic both ways at once: the PC sends random bytes with random gaps, at a baud
    //    rate up to 2 % off; the registers side pops at random and offers random bytes at random.
    //    The PC never sends more than the FIFO can hold while it is not being read, so no byte
    //    may be lost.
    val toPc = mutable.ArrayBuffer[Int]()
    val fromPc = (0 until 300).map(_ => simRandom.nextInt(256))
    val receivedQ = mutable.ArrayBuffer[Int]()
    var pcDone = false
    val pc = fork {
      for (b <- fromPc) {
        val skew = 1.0 + (simRandom.nextDouble() * 0.04 - 0.02)
        UartSerial.send(dut.io.uart.rxd, b, (bitTime * skew).toLong)
        sleep(simRandom.nextInt(3) * bitTime)
      }
      pcDone = true
    }
    while (!pcDone || toPc.size < 200) {
      val wantByte = toPc.size < 200 && simRandom.nextInt(20) == 0
      val b = simRandom.nextInt(256)
      dut.io.tx.valid #= wantByte
      dut.io.tx.payload #= b
      // Read at least every few bits, so the RX FIFO cannot fill up.
      dut.io.rx.ready #= simRandom.nextInt(4) == 0
      cd.waitSampling()
      if (wantByte && dut.io.tx.ready.toBoolean) toPc += b
      if (dut.io.rx.ready.toBoolean && dut.io.rx.valid.toBoolean) receivedQ += dut.io.rx.payload.toInt
    }
    dut.io.tx.valid #= false
    waitBits(10 * (depth + 2))
    receivedQ ++= drain()
    assert(receivedQ == fromPc, s"received ${receivedQ.size} of ${fromPc.size} bytes, or out of order")
    assert(sentOnLine.toSeq == toPc, s"the line carried ${sentOnLine.size} of ${toPc.size} bytes, or out of order")

    // 6. Zeros back to back are no break. A line that is low for 14 bits or more is one, until it goes high.
    for (_ <- 0 until 10) UartSerial.send(dut.io.uart.rxd, 0x00, bitTime)
    waitBits(1)
    assert(drain() == Seq.fill(10)(0x00), "ten zero bytes not received")
    assert(breaks == 0, s"lineBreak went high $breaks times without a break")
    for ((bits, i) <- Seq(14, 15, 20, 40, 200).zipWithIndex) {
      dut.io.uart.rxd #= false
      waitBits(bits)
      assert(dut.io.lineBreak.toBoolean, s"no lineBreak after $bits low bits")
      dut.io.uart.rxd #= true
      waitBits(1)
      assert(!dut.io.lineBreak.toBoolean, "lineBreak still high after the break")
      assert(breaks == i + 1, s"$breaks breaks seen, expected ${i + 1}")
      waitBits(12)
      val rubbish = drain()
      assert(rubbish.size <= 2 && !rubbish.contains(0x55), s"a break of $bits bits left ${hex(rubbish)}")
      sentOnLine.clear()
      UartSerial.send(dut.io.uart.rxd, 0xa7, bitTime)
      while (!offer(0x3c)) {}
      waitBits(13)
      assert(drain() == Seq(0xa7) && sentOnLine.toSeq == Seq(0x3c), s"no traffic after a break of $bits bits")
    }

    println(s"UartPortSim passed: ${fromPc.size} bytes received and ${toPc.size} sent at random")
  }
}
