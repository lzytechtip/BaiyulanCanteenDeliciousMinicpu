package soc

import minicpu.{CoreBus, Expectation, Program}
import spinal.core._
import spinal.core.sim._

import java.io.File
import scala.io.Source

// Runs programs on the whole SoC, in both memory layouts.
//
// 1. Harvard layout: sw/programs/led_halt.S, once for every core the SoC can be built with
//    (CoreKind.all). Checks the halt: once the halt word commits, `halted` goes high, the core is
//    frozen, and the LED and display registers keep the values the program wrote.
//
// 2. Unified layout: every program in sw/unified/ (assembly) and sw/c/ (C) with "expect:" lines,
//    on the rv32i core. The core starts in the boot ROM, which jumps to the program in RAM. Every
//    cycle the fetch, the loads and the stores are compared with UnifiedMemoryMapModel, and every
//    instruction that commits must be the word the memory holds at its address at that moment, so
//    the core never runs a stale copy of an instruction that a store has replaced. The bytes the
//    program sends to the UART are collected. At the halt: the hand-written expectations
//    (registers, LEDs, display, UART output) and the whole RAM against the model.
object SocSim extends App {
  val program = Program.build("programs/led_halt")
  require(program.last == CoreBus.haltWord, "led_halt.S must end with the halt word")
  val haltPc = (program.size - 1) * 4L
  val expectedLed = 0x5555L
  val expectedSeg = 0xffffaaaaL
  val maxCycles = 1000

  for (kind <- CoreKind.all) {
    Config.sim
      .compile {
        val soc = Soc(program, kind)
        soc.core.io.simPublic()
        soc
      }
      .doSim(seed = 42) { dut =>
        val cd = dut.clockDomain
        val core = dut.core.io
        dut.io.sw #= 0
        dut.io.btn #= 0
        dut.io.uart.rxd #= true // serial line idle
        Ps2Keyboard.idle(dut.io.ps2)
        cd.forkStimulus(period = 10)
        cd.waitSampling()

        // Run until halted, watching each cycle in its middle.
        var cycles = 0
        var haltCommitted = false
        sleep(1)
        while (!dut.io.halted.toBoolean) {
          assert(
            cycles < maxCycles,
            s"${kind.name} core, led_halt: not halted after $maxCycles cycles " +
              s"(PC = 0x${core.ibus.pc.toLong.toHexString}): the halt word never committed"
          )
          if (core.commit.valid.toBoolean && core.commit.inst.toLong == CoreBus.haltWord) {
            assert(
              core.commit.pc.toLong == haltPc,
              f"${kind.name} core: halt word committed at PC 0x${core.commit.pc.toLong}%x, expected 0x$haltPc%x"
            )
            haltCommitted = true
          }
          cd.waitSampling()
          sleep(1)
          cycles += 1
        }
        assert(haltCommitted, s"${kind.name} core: halted went high without the halt word committing")
        println(s"${kind.name} core: led_halt halted after $cycles cycles")

        def checkOutputs(at: String): Unit = {
          val when = s"${kind.name} core, $at"
          assert(
            dut.io.led.toLong == expectedLed,
            f"$when: LEDs show 0x${dut.io.led.toLong}%04x, expected 0x$expectedLed%04x"
          )
          assert(
            dut.io.seg.toLong == expectedSeg,
            f"$when: display shows 0x${dut.io.seg.toLong}%08x, expected 0x$expectedSeg%08x"
          )
        }
        checkOutputs("at the halt")

        // Frozen: the PC stays, nothing commits, nothing is stored, the outputs keep their values.
        val frozenPc = core.ibus.pc.toLong
        for (i <- 0 until 200) {
          val after = s"${kind.name} core, $i cycles after the halt"
          assert(dut.io.halted.toBoolean, s"$after: halted dropped")
          assert(core.ibus.pc.toLong == frozenPc, s"$after: PC moved")
          assert(!core.commit.valid.toBoolean, s"$after: an instruction committed")
          assert(!core.dbus.write.toBoolean, s"$after: a store happened")
          checkOutputs(s"$i cycles after the halt")
          cd.waitSampling()
          sleep(1)
        }

        println(s"SocSim ${kind.name} core passed")
      }
  }

  runUnified()

  println("SocSim passed")

  // What an "expect:" line in sw/unified/ (after #) or sw/c/ (after //) checks: a register x0..x31,
  // or the LED or display register.
  case class UnifiedExpectation(target: String, value: Long, text: String)

  // All the expectations of a program. `uart` is everything it must send to the UART, in order: the
  // strings of its 'expect: uart = "..."' lines put together, empty when there are none.
  case class UnifiedExpectations(values: Seq[UnifiedExpectation], uart: String) {
    def isEmpty: Boolean = values.isEmpty && uart.isEmpty
  }

  def unifiedExpectations(file: File): UnifiedExpectations = {
    val ValueLine = """\s*(?:#|//)\s*expect:\s*(x\d+|led|seg)\s*=\s*(\S+)\s*""".r
    val UartLine = """\s*(?:#|//)\s*expect:\s*uart\s*=\s*"(.*)"\s*""".r
    val src = Source.fromFile(file)
    val lines =
      try src.getLines().toList
      finally src.close()
    val values = Seq.newBuilder[UnifiedExpectation]
    val uart = new StringBuilder
    for ((line, i) <- lines.zipWithIndex if line.contains("expect:")) {
      def bad(why: String): Nothing =
        throw new IllegalArgumentException(
          s"$file:${i + 1}: $why. Expected the form 'expect: x10 = 55', 'expect: led = 0x5555', " +
            s"""'expect: seg = 0x12345678' or 'expect: uart = "text\\n"': '$line'"""
        )
      line match {
        case ValueLine(target, value) if !target.startsWith("x") || target.drop(1).toInt < 32 =>
          values += UnifiedExpectation(target, Expectation.number(value), line.trim.dropWhile("#/ ".contains(_)))
        case UartLine(text) => uart ++= unescape(text, bad)
        case _              => bad("not an expectation")
      }
    }
    UnifiedExpectations(values.result(), uart.result())
  }

  // The C escapes \n \r \t \\ \" and \xHH (two hex digits) in an 'expect: uart' string.
  def unescape(text: String, bad: String => Nothing): String = {
    val out = new StringBuilder
    var i = 0
    while (i < text.length) {
      if (text(i) != '\\') { out += text(i); i += 1 }
      else if (i + 1 >= text.length) bad("a \\ at the end of the string")
      else {
        text(i + 1) match {
          case 'n'  => out += '\n'
          case 'r'  => out += '\r'
          case 't'  => out += '\t'
          case '\\' => out += '\\'
          case '"'  => out += '"'
          case 'x' if i + 4 <= text.length && text.slice(i + 2, i + 4).forall(Character.digit(_, 16) >= 0) =>
            out += Integer.parseInt(text.slice(i + 2, i + 4), 16).toChar
            i += 2
          case c => bad(s"unknown escape \\$c")
        }
        i += 2
      }
    }
    out.result()
  }

  // A string with its control characters written as C escapes, for messages.
  def escape(text: String): String =
    text.flatMap {
      case '\n'                    => "\\n"
      case '\r'                    => "\\r"
      case '\t'                    => "\\t"
      case '\\'                    => "\\\\"
      case '"'                     => "\\\""
      case c if c < ' ' || c > '~' => f"\\x${c.toInt}%02x"
      case c                       => c.toString
    }

  def runUnified(): Unit = {
    val tests = (Program.list("unified") ++ Program.list("c"))
      .map(name => (name, unifiedExpectations(Program.source(name))))
      .filter(!_._2.isEmpty)
    require(tests.nonEmpty, "sw/unified/ and sw/c/ have no program with 'expect:' lines")
    require(tests.exists(_._1.startsWith("c/")), "sw/c/ has no program with 'expect:' lines")
    for ((name, expectations) <- tests) runUnifiedProgram(name, expectations)
  }

  // Runs sw/<name>.S or sw/<name>.c in the unified layout on the rv32i core and checks it (see the top).
  def runUnifiedProgram(name: String, expectations: UnifiedExpectations): Unit = {
    val kind = CoreKind.PipelineRv32i
    val layout = MemoryLayout.unified()
    val settled = 7 // cycles take 10, and the RAM reads at the falling edge, after 5
    val sw = 0x3c
    val btn = 0x0a
    // C programs spend most of their cycles in printf and in libgcc's multiply and divide loops.
    val maxCycles = 200000
    // The UART at 16 cycles a bit instead of 216, so a program that prints does not mostly wait.
    val uartDivider = 1
    val program = Program.build(name)
    Config.sim
      .compile {
        val soc = Soc(program, kind, layout, uartDivider = uartDivider)
        soc.core.io.simPublic()
        soc.core.regFile.simPublic()
        soc.memoryMap.asInstanceOf[UnifiedMemoryMap].ram.simPublic()
        soc.memoryMap.io.uartTx.simPublic()
        soc.memoryMap.io.uartRx.simPublic()
        soc.memoryMap.io.audioFree.simPublic()
        soc.memoryMap.io.keys.simPublic()
        soc.memoryMap.io.keyLine.simPublic()
        soc.memoryMap.io.ms.simPublic()
        soc
      }
      .doSim(seed = 42) { dut =>
        val cd = dut.clockDomain
        val core = dut.core.io
        val ram = dut.memoryMap.asInstanceOf[UnifiedMemoryMap].ram
        val model = new UnifiedMemoryMapModel(layout.boot, program, layout.romBytes, layout.ramBytes)
        def fail(what: String): Nothing = throw new AssertionError(s"unified layout, $name: $what")
        def hex(v: Long) = f"0x$v%08x"

        dut.io.sw #= sw
        dut.io.btn #= btn
        dut.io.uart.rxd #= true // serial line idle
        Ps2Keyboard.idle(dut.io.ps2)
        cd.forkStimulus(period = 10)
        cd.waitSampling()

        // Run until halted, watching each cycle after its falling edge; a store takes effect at the edge
        // that ends the cycle, in the hardware and then in the model.
        var cycles = 0
        var commits = 0
        var fromRam = 0
        var haltPc: Option[Long] = None
        val sent = new StringBuilder // bytes the UART took from the program
        sleep(settled)
        while (!dut.io.halted.toBoolean) {
          if (cycles >= maxCycles) fail(s"not halted after $maxCycles cycles (PC = ${hex(core.ibus.pc.toLong)})")

          val pc = core.ibus.pc.toLong
          if (core.ibus.inst.toLong != model.fetch(pc))
            fail(s"fetch at ${hex(pc)}: got ${hex(core.ibus.inst.toLong)}, expected ${hex(model.fetch(pc))}")

          // The UART, audio and keyboard registers read what the UART's byte streams, the audio FIFO
          // and the keyboard's byte stream show this cycle.
          val streams = dut.memoryMap.io
          val uart = UartView(
            rx = if (streams.uartRx.valid.toBoolean) Some(streams.uartRx.payload.toInt) else None,
            txReady = streams.uartTx.ready.toBoolean
          )
          if (streams.uartTx.valid.toBoolean && streams.uartTx.ready.toBoolean)
            sent += streams.uartTx.payload.toInt.toChar
          val addr = core.dbus.addr.toLong
          val key = if (streams.keys.valid.toBoolean) Some(streams.keys.payload.toInt) else None
          val expectedLoad =
            model.read(addr, sw, btn, uart, streams.audioFree.toInt, key, streams.keyLine.toLong, streams.ms.toLong)
          if (core.dbus.read.toBoolean && core.dbus.rdata.toLong != expectedLoad)
            fail(s"load at ${hex(addr)}: got ${hex(core.dbus.rdata.toLong)}, expected ${hex(expectedLoad)}")

          if (core.commit.valid.toBoolean) {
            val cpc = core.commit.pc.toLong
            val cinst = core.commit.inst.toLong
            if (commits == 0 && cpc != 0) fail(s"the first instruction ran at ${hex(cpc)}, not at the boot ROM's 0")
            if (cinst != model.fetch(cpc))
              fail(
                s"instruction ${hex(cinst)} ran at ${hex(cpc)}, but the memory there holds ${hex(model.fetch(cpc))}: " +
                  "a stale copy of an instruction that a store replaced"
              )
            if (model.inRam(cpc)) fromRam += 1
            if (cinst == CoreBus.haltWord) haltPc = Some(cpc)
            commits += 1
          }

          if (core.dbus.write.toBoolean) model.write(addr, core.dbus.wdata.toLong, core.dbus.wmask.toInt)
          cd.waitSampling()
          sleep(settled)
          cycles += 1
        }

        haltPc match {
          case Some(p) if model.inRam(p) =>
          case Some(p)                   => fail(s"halted at ${hex(p)}, outside the RAM")
          case None                      => fail("halted went high without the halt word committing")
        }
        if (fromRam == 0) fail("no instruction ran from the RAM")

        for (e <- expectations.values) {
          val actual = e.target match {
            case "led" => dut.io.led.toLong
            case "seg" => dut.io.seg.toLong
            case x     => dut.core.regFile.getBigInt(x.drop(1).toLong).toLong
          }
          if (actual != e.value) fail(s"'${e.text}': actual ${hex(actual)}")
        }
        if (sent.result() != expectations.uart)
          fail(s"""the UART was sent "${escape(sent.result())}", expected "${escape(expectations.uart)}"""")
        for (i <- 0 until model.ramWords) {
          val actual = ram.getBigInt(i).toLong
          if (actual != model.ramWord(i))
            fail(
              s"RAM word at ${hex(UnifiedMemoryMap.ramBase + 4 * i)}: ${hex(actual)}, expected ${hex(model.ramWord(i))}"
            )
        }

        // Frozen after the halt, as in the harvard layout.
        for (i <- 0 until 50) {
          if (!dut.io.halted.toBoolean || core.commit.valid.toBoolean || core.dbus.write.toBoolean)
            fail(s"$i cycles after the halt the core is not frozen")
          cd.waitSampling()
          sleep(settled)
        }

        println(
          s"SocSim unified layout, $name passed on the ${kind.name} core: $commits instructions " +
            s"($fromRam from the RAM) in $cycles cycles, ${expectations.values.size} expectations, " +
            s"${sent.length} bytes sent to the UART"
        )
      }
  }
}
