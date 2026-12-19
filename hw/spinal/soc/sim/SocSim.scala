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
// 2. Unified layout: every program in sw/unified/ with "# expect:" lines, on the rv32i core. The
//    core starts in the boot ROM, which jumps to the program in RAM. Every cycle the fetch, the
//    loads and the stores are compared with UnifiedMemoryMapModel, and every instruction that
//    commits must be the word the memory holds at its address at that moment, so the core never
//    runs a stale copy of an instruction that a store has replaced. At the halt: the hand-written
//    expectations (registers, LEDs, display) and the whole RAM against the model.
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

  // What a "# expect:" line in sw/unified/ checks: a register x0..x31, or the LED or display register.
  case class UnifiedExpectation(target: String, value: Long, text: String)

  def unifiedExpectations(file: File): Seq[UnifiedExpectation] = {
    val ExpectLine = """\s*#\s*expect:\s*(x\d+|led|seg)\s*=\s*(\S+)\s*""".r
    val src = Source.fromFile(file)
    val lines =
      try src.getLines().toList
      finally src.close()
    lines.zipWithIndex.collect {
      case (line, i) if line.contains("expect:") =>
        line match {
          case ExpectLine(target, value) if !target.startsWith("x") || target.drop(1).toInt < 32 =>
            UnifiedExpectation(target, Expectation.number(value), line.trim.stripPrefix("#").trim)
          case _ =>
            throw new IllegalArgumentException(
              s"$file:${i + 1}: not of the form '# expect: x10 = 55', '# expect: led = 0x5555' " +
                s"or '# expect: seg = 0x12345678': '$line'"
            )
        }
    }
  }

  def runUnified(): Unit = {
    val tests = Program
      .list("unified")
      .map(name => (name, unifiedExpectations(new File(Program.swDir, s"$name.S"))))
      .filter(_._2.nonEmpty)
    require(tests.nonEmpty, "sw/unified/ has no program with '# expect:' lines")
    for ((name, expectations) <- tests) runUnifiedProgram(name, expectations)
  }

  // Runs sw/<name>.S in the unified layout on the rv32i core and checks it (see the top).
  def runUnifiedProgram(name: String, expectations: Seq[UnifiedExpectation]): Unit = {
    val kind = CoreKind.PipelineRv32i
    val layout = MemoryLayout.unified()
    val sw = 0x3c
    val btn = 0x0a
    val maxCycles = 10000
    val program = Program.build(name)
    Config.sim
      .compile {
        val soc = Soc(program, kind, layout)
        soc.core.io.simPublic()
        soc.core.regFile.simPublic()
        soc.memoryMap.asInstanceOf[UnifiedMemoryMap].ram.simPublic()
        soc.memoryMap.io.uartTx.simPublic()
        soc.memoryMap.io.uartRx.simPublic()
        soc.memoryMap.io.audioFree.simPublic()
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
        cd.forkStimulus(period = 10)
        cd.waitSampling()

        // Run until halted, watching each cycle in its middle; a store takes effect at the edge
        // that ends the cycle, in the hardware and then in the model.
        var cycles = 0
        var commits = 0
        var fromRam = 0
        var haltPc: Option[Long] = None
        sleep(1)
        while (!dut.io.halted.toBoolean) {
          if (cycles >= maxCycles) fail(s"not halted after $maxCycles cycles (PC = ${hex(core.ibus.pc.toLong)})")

          val pc = core.ibus.pc.toLong
          if (core.ibus.inst.toLong != model.fetch(pc))
            fail(s"fetch at ${hex(pc)}: got ${hex(core.ibus.inst.toLong)}, expected ${hex(model.fetch(pc))}")

          // The UART and audio registers read what the UART's byte streams and the audio FIFO
          // show this cycle.
          val streams = dut.memoryMap.io
          val uart = UartView(
            rx = if (streams.uartRx.valid.toBoolean) Some(streams.uartRx.payload.toInt) else None,
            txReady = streams.uartTx.ready.toBoolean
          )
          val addr = core.dbus.addr.toLong
          val expectedLoad = model.read(addr, sw, btn, uart, streams.audioFree.toInt)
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
          sleep(1)
          cycles += 1
        }

        haltPc match {
          case Some(p) if model.inRam(p) =>
          case Some(p)                   => fail(s"halted at ${hex(p)}, outside the RAM")
          case None                      => fail("halted went high without the halt word committing")
        }
        if (fromRam == 0) fail("no instruction ran from the RAM")

        for (e <- expectations) {
          val actual = e.target match {
            case "led" => dut.io.led.toLong
            case "seg" => dut.io.seg.toLong
            case x     => dut.core.regFile.getBigInt(x.drop(1).toLong).toLong
          }
          if (actual != e.value) fail(s"'${e.text}': actual ${hex(actual)}")
        }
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
          sleep(1)
        }

        println(
          s"SocSim unified layout, $name passed on the ${kind.name} core: $commits instructions " +
            s"($fromRam from the RAM) in $cycles cycles, ${expectations.size} expectations"
        )
      }
  }
}
