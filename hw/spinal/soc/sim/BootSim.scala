package soc

import minicpu.Program
import spinal.core._
import spinal.core.sim._

import scala.collection.mutable

// Checks the bootloader (sw/boot/boot.S) and the restart by a break (Soc) on the whole SoC, in the unified
// layout on the rv32i core. The test is the PC at the other end of the serial line (UartLoader), and also
// looks inside: where instructions run, and what the RAM holds.
//
//   1. After power-up the program from the bitstream runs, and nothing is sent.
//   2. Bytes on the line, 0x00 too, and a line low for 12 bits do not restart it.
//   3. Breaks of many lengths each bring up the bootloader once. The bytes received before do not disturb it.
//   4. A program that fills the RAM is stored word for word; after a short one the rest of the RAM is zero.
//   5. Wrong lengths and wrong CRCs are refused: the program does not run, and a wrong length stores nothing.
//   6. A transfer that stops halfway is given up at the next break.
// Bytes always come back to back, at 24 cycles per bit instead of the board's 216, so the bootloader has to
// be quicker here than on the board.
//
// Arguments pick parts, which can run at the same time in several processes: "breaks" (1 to 3), "images" (4)
// and "refused" (5 and 6). No arguments: everything.
object BootSim extends App {
  val partNames = Seq("breaks", "images", "refused")
  val parts = if (args.isEmpty) partNames else args.toSeq
  for (p <- parts) require(partNames.contains(p), s"unknown part $p, expected some of: ${partNames.mkString(", ")}")
  // A workspace of its own for each process, as in BoardTopSim.
  val workspace = if (args.isEmpty) "simWorkspace" else ("simWorkspace/boot" +: args.toSeq).mkString("_")

  val layout = MemoryLayout.unified()
  val fibTable = Program.build("unified/fib_table") // never halts
  val ledHalt = Program.build("unified/led_halt")
  val ramWords = layout.ramBytes / 4
  val uartDivider = 2
  val period = 10
  val bitTime = UartPort.cyclesPerBit(uartDivider).toLong * period

  val compiled = Config.sim.workspacePath(workspace).compile {
    val soc = Soc(fibTable, CoreKind.PipelineRv32i, layout, uartDivider = uartDivider)
    soc.core.io.simPublic()
    soc.memoryMap.asInstanceOf[UnifiedMemoryMap].ram.simPublic()
    soc
  }

  // The SoC running since power-up, with 10 on the switches, and the PC.
  class Bench(dut: Soc, watchCommits: Boolean = true) {
    val cd = dut.clockDomain
    dut.io.sw #= 10
    dut.io.btn #= 0
    dut.io.uart.rxd #= true
    Ps2Keyboard.idle(dut.io.ps2)
    cd.forkStimulus(period = period)

    val received = mutable.Queue[Int]()
    UartSerial.monitor(dut.io.uart.txd, bitTime, received, "txd")
    val pc = new UartLoader(dut.io.uart.rxd, received, bitTime, "BootSim")

    // How often the core has started at address 0, and how many instructions have run from the RAM.
    // Looking at every cycle is slow, so the part that does not need it goes without (watchCommits = false).
    var starts = 0
    var fromRam = 0
    if (watchCommits) cd.onSamplings {
      if (dut.core.io.commit.valid.toBoolean) {
        val at = dut.core.io.commit.pc.toLong
        if (at == 0) starts += 1
        if (at >= UnifiedMemoryMap.ramBase) fromRam += 1
      }
    }

    val memory = dut.memoryMap.asInstanceOf[UnifiedMemoryMap].ram
    def ram(): Seq[BigInt] = (0 until ramWords).map(i => memory.getBigInt(i))
    def checkRam(expected: Seq[BigInt], what: String): Unit =
      for (((got, exp), i) <- ram().zip(expected.padTo(ramWords, BigInt(0))).zipWithIndex)
        assert(got == exp, f"$what: RAM word $i is 0x$got%08x, expected 0x$exp%08x")
    def seg = dut.io.seg.toLong
    def bits(n: Int): Unit = sleep(n * bitTime)

    // After a load of an image that starts with led_halt: it runs and halts. It stores 0x5555 in the word
    // after its own image.
    def checkRun(image: Seq[BigInt], what: String): Unit = {
      for (_ <- 0 until 10000 if !dut.io.halted.toBoolean) bits(1)
      assert(dut.io.halted.toBoolean, s"$what: the program did not halt")
      assert(dut.io.led.toInt == 0x5555 && seg == 0x10000, f"$what: LEDs 0x${dut.io.led.toInt}%04x, display $seg%08x")
      checkRam(image.padTo(ramWords, BigInt(0)).updated(ledHalt.size, BigInt(0x5555)), what)
      assert(received.isEmpty, s"$what: the board sent more than expected: $received")
    }
    bits(20)
  }

  if (parts.contains("breaks")) compiled.doSim("breaks", seed = 42) { dut =>
    val bench = new Bench(dut)
    import bench._

    // 1. Power-up.
    def checkFib(what: String): Unit = {
      assert(dut.io.led.toInt == 10 && seg == 55, f"$what: LEDs ${dut.io.led.toInt}, display $seg%08x")
      assert(starts == 1 && received.isEmpty, s"$what: $starts starts, received $received")
    }
    checkFib("after power-up")
    println("the program from the bitstream runs after power-up")

    // 2. Not a break. The receive FIFO is full after this, with start bytes in it.
    pc.send(Seq.fill(20)(0x55) ++ Seq.fill(20)(0x00))
    bits(2)
    pc.sendBreak(12)
    bits(20)
    checkFib("after bytes on the line")
    println("ordinary bytes do not restart it")

    // 3. Breaks. Not only whole bits, so that they end at different points of the receiver's sampling.
    val lengths = (0 to 40).map(i => 14 + i * 0.3) ++ Seq(100.0, 1000.0)
    for ((length, i) <- lengths.zipWithIndex) {
      pc.sendBreak(length)
      pc.expect("BOOT")
      assert(starts == i + 2, s"break of $length bits: started ${starts - i - 1} times")
      assert(dut.io.led.toInt == 0 && !dut.io.halted.toBoolean, s"break of $length bits: the LEDs or the halt stayed")
      assert(seg == 0xb0070000L, f"break of $length bits: the display shows $seg%08x")
      pc.send(UartLoader.frame(ledHalt))
      pc.expect("K")
      checkRun(ledHalt, s"after a break of $length bits")
    }
    println(s"${lengths.size} breaks from ${lengths.min} to ${lengths.max} bits: each starts the bootloader once")
  }

  if (parts.contains("images")) compiled.doSim("images", seed = 42) { dut =>
    val bench = new Bench(dut, watchCommits = false)
    import bench._
    disableSimWave() // it takes 16 million cycles; take this line out to look for an error

    // 4. The largest image, then a small one.
    val full = ledHalt ++ Seq.fill(ramWords - ledHalt.size)(BigInt(32, simRandom.self))
    pc.load(full)
    checkRun(full, "an image as large as the RAM")
    pc.load(ledHalt)
    checkRun(ledHalt, "a small image after it")
    println(
      s"an image of ${4 * ramWords} bytes and one of ${4 * ledHalt.size} bytes loaded, the rest of the RAM is zero"
    )
  }

  if (parts.contains("refused")) compiled.doSim("refused", seed = 42) { dut =>
    val bench = new Bench(dut)
    import bench._

    // 5. Refused.
    def refused(frame: Seq[Int], answer: String, what: String): Unit = {
      pc.sendBreak()
      pc.expect("BOOT")
      fromRam = 0
      pc.send(frame)
      pc.expect(answer)
      bits(200)
      assert(fromRam == 0, s"$what: the program runs")
      assert(received.isEmpty, s"$what: more than one answer: $received")
      assert(seg == 0xb007eeeeL, f"$what: the display shows $seg%08x")
    }
    val before = ram()
    val wrongLengths = Seq[Long](0, 2, 5, 4 * ramWords + 4, 0x80000000L, 0xfffffffcL)
    for (length <- wrongLengths) {
      refused(UartLoader.frame(ledHalt, Some(BigInt(length))), "L", s"length $length")
      checkRam(before, s"length $length")
    }
    // One bit flipped, in the length (still a possible one), the image and the CRC.
    val good = UartLoader.frame(ledHalt)
    val flips = Seq((1, 3), (5, 0), (good.size / 2, 7), (good.size - 5, 4), (good.size - 4, 0), (good.size - 1, 7))
    for ((i, bit) <- flips) {
      // With the length changed the bootloader waits for more or fewer bytes: send enough of them.
      val bad = good.updated(i, good(i) ^ (1 << bit)) ++ (if (i == 1) Seq.fill(16)(0) else Nil)
      refused(bad, "C", s"bit $bit of byte $i flipped")
    }
    pc.load(ledHalt)
    checkRun(ledHalt, "after refused images")
    println(s"${wrongLengths.size} wrong lengths and ${flips.size} flipped bits refused")

    // 6. Stopped after the start byte, in the length, in the image, in the CRC.
    for (n <- Seq(1, 3, 5, 20, good.size - 2)) {
      pc.sendBreak()
      pc.expect("BOOT")
      pc.send(good.take(n))
      bits(50)
      assert(received.isEmpty, s"after $n bytes the board already answered: $received")
      pc.load(ledHalt)
      checkRun(ledHalt, s"after a transfer that stopped after $n bytes")
    }
    println("transfers that stopped halfway given up at the next break")
  }

  println("BootSim passed")
}
