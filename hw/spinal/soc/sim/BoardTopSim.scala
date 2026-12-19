package soc

import minicpu.Program
import spinal.core._
import spinal.core.sim._

import scala.collection.mutable

// Runs programs on the whole board top level and watches only the pins, like a person at the
// board: set the switches, then read the LEDs and decode the seven-segment scan.
//   1. sw/programs/fib.S: for several switch settings n, the LEDs show n and the display fib(n).
//   2. sw/programs/led_halt.S: after the halt the display keeps FFFFAAAA with the rightmost
//      decimal point lit (the halt indicator), and the LEDs keep 0x5555.
//   3. sw/programs/echo.S: the PC sends every byte value 0..255 back to back on uart_rxd; each
//      comes back on uart_txd in order, the LEDs show the last byte and the display the count.
//   4. sw/programs/buttons.S: for every combination of held buttons, the LEDs and the display show it.
//   5. sw/programs/tone.S: the audio pin plays the sawtooth for the step on the switches. The length
//      of each high pulse on audio_pwm is the level being played, so the pulses show the samples.
// All run once for every core the SoC can be built with (CoreKind.all), in the harvard layout.
//   6. sw/unified/fib_table.S in the unified layout, on the rv32i core: the boot ROM jumps to the
//      program in RAM, which looks fib(n) up in a .rodata table; the pins must show the same as in 1.
//
// The MMCM cannot be simulated, so the SoC runs directly on clk (useMmcm = false); the reset
// that waits for the MMCM is still there and releases two cycles after start.
object BoardTopSim extends App {
  val scanBits = 6
  val scanCycles = (1 << scanBits) + 4 // one full display scan, plus the output registers
  val maxCycles = 100000 // per check; fib(255) needs about 1300
  // A fast serial line: 24 cycles per bit instead of the board's 216. The echo program has to keep
  // up with it, which is harder than at the real speed.
  val uartDivider = 2
  val period = 10
  val bitTime = UartPort.cyclesPerBit(uartDivider).toLong * period
  // Two PWM periods per audio sample instead of the board's 12.2.
  val audioDivider = 2 * AudioPwm.pwmPeriod

  // fib(n) mod 2^32
  val fib: IndexedSeq[Long] = {
    val a = Array.fill(256)(0L)
    a(1) = 1
    for (k <- 2 until 256) a(k) = (a(k - 1) + a(k - 2)) & 0xffffffffL
    a.toIndexedSeq
  }
  assert(fib(47) == 0xb11924e1L)

  def compile(program: String, kind: CoreKind, layout: MemoryLayout = MemoryLayout.default) =
    Config.sim.compile(
      BoardTop(
        Program.build(program),
        kind,
        layout,
        useMmcm = false,
        scanBits = scanBits,
        uartDivider = uartDivider,
        audioDivider = audioDivider
      )
    )

  // What a person sees on the board: (LEDs, display value, decimal points with bit 0 = rightmost).
  case class Seen(leds: Long, value: Long, dots: Int) {
    override def toString = f"LEDs 0x$leds%04x, display $value%08x, dots 0x$dots%02x"
  }

  // Watches one full scan of the display.
  def look(dut: BoardTop, cd: ClockDomain): Seen = {
    val decode: Map[Int, Int] = SevenSegment.patterns.zipWithIndex.toMap
    val digit = Array.fill[Option[Int]](8)(None)
    val dot = Array.fill(8)(false)
    for (_ <- 0 until scanCycles) {
      cd.waitSampling()
      val an = dut.io.an.toInt
      if (an != 0) {
        val left = an & 0xf
        assert(left == (an >> 4), f"an=0x$an%02x: both groups must select the same digit")
        assert(Integer.bitCount(left) == 1, f"an=0x$an%02x: more than one digit selected")
        val pos = Integer.numberOfTrailingZeros(left)
        for ((seg, group) <- Seq((dut.io.seg0.toInt, 0), (dut.io.seg1.toInt, 1))) {
          val d = decode.getOrElse(seg & 0x7f, sys.error(f"seg=0x$seg%02x is not a hex digit"))
          digit(group * 4 + pos) = Some(d)
          dot(group * 4 + pos) = (seg & 0x80) != 0
        }
      }
    }
    assert(digit.forall(_.isDefined), "not every digit was shown during one scan")
    Seen(
      leds = dut.io.led.toLong,
      value = digit.map(_.get).foldLeft(0L)((acc, d) => acc * 16 + d),
      dots = dot.foldLeft(0)((acc, b) => acc * 2 + (if (b) 1 else 0))
    )
  }

  // Looks at the board until it shows `expected`, then checks that it stays that way.
  // Returns the number of cycles it took.
  def waitFor(dut: BoardTop, cd: ClockDomain, expected: Seen, what: String): Int = {
    var seen = look(dut, cd)
    var waited = scanCycles
    while (seen != expected) {
      assert(waited < maxCycles, s"$what: after $waited cycles the board shows $seen, expected $expected")
      seen = look(dut, cd)
      waited += scanCycles
    }
    for (_ <- 0 until 3) {
      val again = look(dut, cd)
      assert(again == expected, s"$what: changed from $expected to $again")
    }
    waited
  }

  // Sets the switches to several n and checks that the board shows n on the LEDs and fib(n) on the
  // display. 0 comes late: right after reset the board already shows 0, which proves nothing.
  def checkFib(dut: BoardTop, what: String): Unit = {
    val cd = ClockDomain(dut.io.clk)
    dut.io.sw #= 0
    dut.io.btn #= 0
    dut.io.uart.rxd #= true
    cd.forkStimulus(period = period)
    for (n <- Seq(1, 2, 10, 20, 47, 255, 0, 3)) {
      dut.io.sw #= n
      // The fib programs never halt, so the halt dot stays off.
      val cycles = waitFor(dut, cd, Seen(leds = n, value = fib(n), dots = 0), s"$what, sw=$n")
      println(f"$what, sw=$n%3d: LEDs $n%3d, display ${fib(n)}%08x within $cycles cycles")
    }
  }

  for (kind <- CoreKind.all) {
    // 1. Fibonacci.
    compile("programs/fib", kind).doSim(seed = 42) { dut =>
      checkFib(dut, s"${kind.name} core, fib")
      println(s"BoardTopSim fib passed on the ${kind.name} core")
    }

    // 2. Halt: the values stay and the halt dot lights. The switches do not matter here.
    compile("programs/led_halt", kind).doSim(seed = 42) { dut =>
      val cd = ClockDomain(dut.io.clk)
      dut.io.sw #= 0xff
      dut.io.btn #= 0
      dut.io.uart.rxd #= true
      cd.forkStimulus(period = period)
      val expected = Seen(leds = 0x5555, value = 0xffffaaaaL, dots = 0x01)
      val cycles = waitFor(dut, cd, expected, s"${kind.name} core, led_halt")
      println(s"${kind.name} core, led_halt: halted, display FFFFAAAA with the halt dot, within $cycles cycles")
      println(s"BoardTopSim led_halt passed on the ${kind.name} core")
    }

    // 3. Serial echo.
    compile("programs/echo", kind).doSim(seed = 42) { dut =>
      val cd = ClockDomain(dut.io.clk)
      dut.io.sw #= 0
      dut.io.btn #= 0
      dut.io.uart.rxd #= true // the line idles high
      cd.forkStimulus(period = period)
      val echoed = mutable.Queue[Int]()
      UartSerial.monitor(dut.io.uart.txd, bitTime, echoed, s"${kind.name} core, echo, uart_txd")
      cd.waitSampling(10)

      val bytes = 0 until 256
      for (b <- bytes) UartSerial.send(dut.io.uart.rxd, b, bitTime)
      val cycles = waitFor(dut, cd, Seen(leds = 0xff, value = bytes.size, dots = 0), s"${kind.name} core, echo")
      cd.waitSampling(UartPort.cyclesPerBit(uartDivider) * 12) // the last byte is still going out
      assert(
        echoed.toSeq == bytes,
        s"${kind.name} core, echo: sent 0..255, ${echoed.size} came back" +
          echoed
            .zip(bytes)
            .find(p => p._1 != p._2)
            .fold("")(p => f", first difference: 0x${p._1}%02x for 0x${p._2}%02x")
      )
      println(s"${kind.name} core, echo: 256 bytes echoed back in order; LEDs FF, display 00000100")
      println(s"BoardTopSim echo passed on the ${kind.name} core")
    }

    // 4. Buttons: hold each combination of S0..S4 in turn. 0 comes late: right after reset the
    //    board already shows 0. The switches must not matter.
    compile("programs/buttons", kind).doSim(seed = 42) { dut =>
      val cd = ClockDomain(dut.io.clk)
      dut.io.sw #= 0xff
      dut.io.btn #= 0
      dut.io.uart.rxd #= true
      cd.forkStimulus(period = period)
      for (v <- (1 until 32) :+ 0) {
        dut.io.btn #= v
        waitFor(dut, cd, Seen(leds = v, value = v, dots = 0), f"${kind.name} core, buttons, btn=0x$v%02x")
      }
      println(s"${kind.name} core, buttons: all 32 combinations of S0..S4 shown on the LEDs and the display")
      println(s"BoardTopSim buttons passed on the ${kind.name} core")
    }

    // 5. Tone: with step 7 on the switches the samples are ((7 k) mod 128) + 64 for k = 1, 2, ...
    compile("programs/tone", kind).doSim(seed = 42) { dut =>
      val cd = ClockDomain(dut.io.clk)
      val step = 7
      dut.io.sw #= step
      dut.io.btn #= 0
      dut.io.uart.rxd #= true
      cd.forkStimulus(period = period)

      // The lengths of the high pulses on the pin, with repeats of one level folded together.
      val levels = mutable.ArrayBuffer[Int]()
      var high = 0
      val samples = 40
      while (levels.size < samples + 1) {
        cd.waitSampling()
        assert(dut.io.audio_sd.toBoolean, s"${kind.name} core, tone: the amplifier is not enabled")
        if (dut.io.audio_pwm.toBoolean) high += 1
        else if (high > 0) {
          if (levels.lastOption != Some(high)) levels += high
          high = 0
        }
      }
      val expected = 0x80 +: (1 to samples).map(k => (k * step) % 128 + 64)
      assert(
        levels.toSeq == expected,
        s"${kind.name} core, tone: the pin played ${levels.mkString(" ")}, expected ${expected.mkString(" ")}"
      )
      assert(dut.io.led.toInt == step, s"${kind.name} core, tone: the LEDs do not show the step")
      println(s"${kind.name} core, tone: $samples samples of the sawtooth played in order")
      println(s"BoardTopSim tone passed on the ${kind.name} core")
    }
  }

  // 6. Fibonacci from a table, in the unified layout.
  val kind = CoreKind.PipelineRv32i
  compile("unified/fib_table", kind, MemoryLayout.unified()).doSim(seed = 42) { dut =>
    checkFib(dut, s"unified layout, ${kind.name} core, fib_table")
    println(s"BoardTopSim fib_table passed in the unified layout on the ${kind.name} core")
  }

  println("BoardTopSim passed")
}
