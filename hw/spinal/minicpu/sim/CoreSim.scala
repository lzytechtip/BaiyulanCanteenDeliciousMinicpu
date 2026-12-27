package minicpu

import java.io.File
import scala.collection.mutable.ArrayBuffer
import scala.io.Source
import spinal.core._
import spinal.core.sim._

// Runs test programs on the core (inside CoreHarness) and checks it against CoreModel:
//   1. the directed tests sw/tests/*.S, which also carry hand-computed "# expect:" lines;
//   2. sw/tests/unsupported/*.S: instructions outside the 13 must be no-ops;
//   3. random programs (RandomProgram.scala), with random stall cycles.
// For each program:
//   - lockstep: every instruction the core commits is compared with the model executing the
//     same instruction: pc, instruction word, register write, load and store;
//   - the run ends when the halt word 0x00100073 commits (or fails after maxCycles);
//   - final state: all registers and all DMEM words against the model, then the hand-written
//     expectations against the hardware.
// Every failure names the test, the register (x5) or address (mem[0x00000100]) and gives the
// expected and actual values.
//
// Run: sbt "minicpu/runMain minicpu.CoreSim". Waveform: simWorkspace/CoreHarness/test/wave.fst.
object CoreSim extends App {
  Suite.run(pipeline = false, extended = false)
}
object PipelineSim extends App {
  require(args.isEmpty || args.toList == List("rv32i"))
  Suite.run(pipeline = true, extended = args.nonEmpty)
}

object MachineSim extends App {
  Suite.run(pipeline = true, extended = true, machine = true)
}

object PerformanceSim extends App {
  Suite.run(pipeline = true, extended = true, fast = true)
}

object Suite {
  def run(pipeline: Boolean, extended: Boolean, machine: Boolean = false, fast: Boolean = false): Unit = {
    val seed = 42
    val randomPrograms = 200
    val maxCycles = 20000
    // Planted in register file entry 0 before each run: reading x0 must still give 0, and the
    // entry must still hold this value at the end (x0 is never written).
    val x0Garbage = 0xdeadbeefL

    // Build every program before the simulation starts, so a broken one fails early.
    def directed(name: String, unsupportedAsNop: Boolean): TestProgram = {
      val expectations = Expectation.parse(new File(Program.swDir, s"$name.S"))
      require(expectations.nonEmpty, s"sw/$name.S has no '# expect:' lines")
      TestProgram(name, Program.build(name), expectations, unsupportedAsNop)
    }
    val directedTests = Program.list("tests").map(directed(_, unsupportedAsNop = false))
    val unsupportedTests =
      if (extended) Nil else Program.list("tests/unsupported").map(directed(_, unsupportedAsNop = true))
    val randomNames = (0 until randomPrograms).map(k => RandomProgram.write(k, seed))
    val randomTests = randomNames.zip(Program.buildMany(randomNames)).map { case (name, words) =>
      TestProgram(name, words, stallPercent = 10)
    }

    val extras = if (extended) ExtendedPrograms.tests(seed) else Nil
    val arithmetic = if (machine || fast) MachinePrograms.tests(seed) else Nil
    Config.sim.compile(CoreHarness(pipeline, extended, machine, fast)).doSim(seed = seed) { dut =>
      if (machine) dut.io.irq #= 0
      dut.io.stall #= true
      dut.clockDomain.forkStimulus(period = 10)
      // forkStimulus holds its own reset for the first cycles and then releases it. Wait for that,
      // so it cannot release the reset that each run below asserts.
      dut.clockDomain.waitSampling()
      val bench = new CoreBench(dut, maxCycles, x0Garbage)

      for (p <- directedTests ++ unsupportedTests) {
        val r = bench.run(p)
        println(
          s"${p.name} passed: ${r.instructions} instructions, ${r.cycles} cycles, ${p.expectations.size} expectations"
        )
      }
      val directedRuns = bench.totals
      for (p <- randomTests ++ extras ++ arithmetic) bench.run(p)
      val randomRuns = bench.totals.minus(directedRuns)

      // Coverage: every instruction ran, and bne and jal both jumped further than 2048 bytes in
      // both directions (so bit 11 of their immediates was 0 and 1 with either sign).
      val t = bench.totals
      val base = Seq("add", "sub", "and", "or", "slt", "addi", "andi", "ori", "slti", "lw", "sw", "bne", "jal")
      val integer = if (extended) base ++ ExtendedPrograms.names else base
      val names = if (machine || fast) integer ++ MulDivModel.names else integer
      for (n <- names) assert(t.executed.contains(n), s"coverage: $n never executed")
      for (n <- Seq("bne", "jal")) {
        val (low, high) = t.jumps.getOrElse(n, (0L, 0L))
        assert(low < -2048 && high >= 2048, s"coverage: $n jumped only $low..$high bytes, want beyond -2048 and 2048")
      }

      println("Instructions executed: " + names.map(n => s"$n ${t.executed(n)}").mkString(", "))
      println(
        "Jump offsets taken: " + Seq("bne", "jal").map(n => s"$n ${t.jumps(n)._1}..+${t.jumps(n)._2}").mkString(", ")
      )
      println(
        s"${if (fast) "PerformanceSim" else if (machine) "MachineSim" else if (pipeline) "PipelineSim" else "CoreSim"} passed: ${directedTests.size + unsupportedTests.size} directed tests " +
          s"(${directedRuns.instructions} instructions, ${directedRuns.expectations} hand-written expectations), " +
          s"${randomTests.size + extras.size + arithmetic.size} generated programs (${randomRuns.instructions} instructions, " +
          s"${randomRuns.stalls} stalled cycles), all checked in lockstep against CoreModel"
      )
    }
  }

}

// A program to run, and what to check besides the model.
case class TestProgram(
    name: String,
    words: Seq[BigInt],
    expectations: Seq[Expectation] = Nil, // hand-written "# expect:" lines
    unsupportedAsNop: Boolean = false, // instructions outside the 13 are allowed (as no-ops)
    initial: Map[Int, Long] = Map.empty, // DMEM word index -> value for external tests
    stallPercent: Int = 0 // chance that stall is high in a cycle
)

// Counts over the programs run so far.
case class Totals(
    programs: Int = 0,
    instructions: Int = 0,
    stalls: Int = 0,
    expectations: Int = 0,
    executed: Map[String, Int] = Map(), // instruction name -> times executed
    jumps: Map[String, (Long, Long)] = Map() // "bne"/"jal" -> lowest and highest taken offset
) {
  def minus(o: Totals): Totals =
    Totals(programs - o.programs, instructions - o.instructions, stalls - o.stalls, expectations - o.expectations)
}

// One run of a program on the harness, compared against the model.
class CoreBench(dut: CoreHarness, maxCycles: Int, x0Garbage: Long) {
  var totals = Totals()

  case class RunResult(
      instructions: Int,
      cycles: Int,
      branches: Int,
      misses: Int,
      hazards: Int,
      bypasses: Int,
      flushes: Int,
      operations: Int,
      waits: Int
  )

  def hex(value: Long): String = f"0x$value%08x"

  def run(p: TestProgram): RunResult = {
    def fail(message: String): Nothing = throw new AssertionError(s"${p.name}: $message")
    require(p.words.size <= 1024, s"${p.name}: does not fit in IMEM")

    // Hold the core in reset, stalled, while the program is loaded and DMEM is cleared.
    dut.io.stall #= true
    dut.clockDomain.assertReset()
    dut.clockDomain.waitRisingEdge()
    for (i <- 0 until 1024) dut.imem.setBigInt(i, if (i < p.words.size) p.words(i) else BigInt(0))
    for (i <- 0 until 1024) dut.dmem.setBigInt(i, BigInt(p.initial.getOrElse(i, 0L)))
    // The registers start at 0, as on the FPGA after configuration. Entry 0 gets garbage.
    dut.core.regFile.setBigInt(0, x0Garbage)
    for (i <- 1 until 32) dut.core.regFile.setBigInt(i, 0)
    dut.clockDomain.waitFallingEdge()

    // Release the stall but keep the reset for a few cycles: the core must still do nothing
    // (CoreBus.scala), although the first instruction of the program is already on ibus.
    dut.io.stall #= false
    for (cycle <- 1 to 3) {
      dut.clockDomain.waitRisingEdge() // not waitSampling: it skips the edges while the reset is active
      val c = dut.io.commit
      val d = dut.io.dbus
      if (c.valid.toBoolean || d.read.toBoolean || d.write.toBoolean)
        fail(
          s"reset cycle $cycle: commit.valid = ${c.valid.toBoolean}, dbus.read = ${d.read.toBoolean}, " +
            s"dbus.write = ${d.write.toBoolean} (expected all false while the reset is active)"
        )
    }
    dut.clockDomain.waitFallingEdge() // the writes of the last edge are visible from here on
    for (i <- 1 until 32) {
      val v = dut.core.regFile.getBigInt(i).toLong
      if (v != 0) fail(s"x$i was written during the reset: expected 0x00000000, actual ${hex(v)}")
    }
    for (i <- 0 until 1024) {
      val v = dut.dmem.getBigInt(i).toLong
      val expected = p.initial.getOrElse(i, 0L)
      if (v != expected)
        fail(s"mem[${hex(i * 4L)}] was written during the reset: expected ${hex(expected)}, actual ${hex(v)}")
    }
    dut.clockDomain.deassertReset()

    val model = new CoreModel(p.words, p.unsupportedAsNop, dut.extended, p.initial, dut.machine || dut.fast)
    // MEM is one enabled edge ahead of WB. Delay observations (not the DUT)
    // so the same instruction-level checker covers either microarchitecture.
    case class Bus(
        read: Boolean = false,
        write: Boolean = false,
        addr: Long = 0,
        data: Long = 0,
        mask: Int = 0,
        rdata: Long = 0
    )
    var pending = Bus()
    var bubbles = 0
    var mulDivCount = 0
    var branches, misses, bypasses, waits = 0
    var hazards = 0
    var redirects = 0
    var cycles = 0
    var instructions = 0
    var stalls = 0
    var executed = totals.executed
    var jumps = totals.jumps
    var halted = false
    var previous = "reset" // the instruction before, for pc mismatches

    while (!halted) {
      val stall = simRandom.nextInt(100) < p.stallPercent
      dut.io.stall #= stall
      dut.clockDomain.waitSampling()
      cycles += 1
      if (cycles > maxCycles) fail(s"no halt word within $maxCycles cycles")

      // Right after waitSampling, every signal and memory still shows its value from just
      // before this clock edge. The pipeline presents WB on commit and MEM on dbus.
      // Neither this edge's register writes nor its memory writes are visible yet.
      val c = dut.io.commit
      val d = dut.io.dbus
      if (!d.write.toBoolean && d.wmask.toInt != 0) fail(s"cycle $cycles: mask without write")
      if (!c.valid.toBoolean && c.rdWrite.toBoolean) fail(s"cycle $cycles: writeback without commit")
      if (stall) {
        if (c.valid.toBoolean || d.read.toBoolean || d.write.toBoolean)
          fail(
            s"cycle $cycles: stall was high but commit.valid = ${c.valid.toBoolean}, " +
              s"dbus.read = ${d.read.toBoolean}, dbus.write = ${d.write.toBoolean} (expected all false)"
          )
        stalls += 1
      } else {
        val now = Bus(d.read.toBoolean, d.write.toBoolean, d.addr.toLong, d.wdata.toLong, d.wmask.toInt, d.rdata.toLong)
        val bus = if (dut.pipeline) pending else now
        pending = now
        dut.core match {
          case pipe: PipelineCore =>
            if (pipe.branch.toBoolean) branches += 1
            if (pipe.miss.toBoolean) misses += 1
            if (dut.fast && pipe.storeBypass.toBoolean) bypasses += 1
            if ((dut.fast || dut.machine) && pipe.holdEx.toBoolean) waits += 1
            if (pipe.loadUse.toBoolean) hazards += 1
            if (pipe.flush.toBoolean) redirects += 1
            if (p.name == "tests/hazards" && p.stallPercent == 0) {
              def show(slot: Slot): String = if (slot.valid.toBoolean) hex(slot.pc.toLong) else "----------"
              val wb = if (c.valid.toBoolean) hex(c.pc.toLong) else "----------"
              val front = s"IF=${hex(pipe.pc.toLong)} ID=${show(pipe.id)} EX=${show(pipe.ex)}"
              val back = s"MEM=${show(pipe.mem)} WB=$wb"
              println(s"$cycles $front $back hold=${pipe.loadUse.toBoolean} flush=${pipe.flush.toBoolean}")
            }
          case _ =>
        }
        if (!c.valid.toBoolean) {
          if (!dut.pipeline || bus.read || bus.write) fail(s"cycle $cycles: missing commit")
          bubbles += 1
        } else {
          val s =
            try model.step()
            catch { case e: CoreModelError => fail(e.getMessage) }
          instructions += 1
          if (MulDivModel.names.contains(s.name)) mulDivCount += 1
          val where =
            s"instruction $instructions at pc ${hex(s.pc)} (${CoreModel.describe(s.inst, s.pc, dut.extended, dut.machine || dut.fast)})"
          def mismatch(what: String, expected: String, actual: String): Nothing =
            fail(s"$where: $what expected $expected, actual $actual")

          // A test program may only touch DMEM; anything else is a bug in the test.
          for (addr <- s.load ++ s.store.map(_._1) if addr >= 0x1000)
            fail(s"$where: address ${hex(addr)} is outside DMEM (0x000-0xfff), the test program is wrong")

          // Which instruction
          if (c.pc.toLong != s.pc) mismatch(s"pc (after $previous)", hex(s.pc), hex(c.pc.toLong))
          if (c.inst.toLong != s.inst) mismatch("instruction word", hex(s.inst), hex(c.inst.toLong))

          // Register write
          val hwWrite = if (c.rdWrite.toBoolean) Some((c.rd.toInt, c.rdData.toLong)) else None
          (s.rdWrite, hwWrite) match {
            case (Some((r, v)), Some((hr, hv))) =>
              if (hr != r) mismatch("register write", s"x$r = ${hex(v)}", s"x$hr = ${hex(hv)}")
              if (hv != v) mismatch(s"x$r", hex(v), hex(hv))
            case (Some((r, v)), None)   => mismatch(s"x$r", hex(v), "no register write")
            case (None, Some((hr, hv))) => fail(s"$where: expected no register write, actual x$hr = ${hex(hv)}")
            case (None, None)           =>
          }

          if (s.load.isDefined != bus.read) mismatch("read enable", s.load.isDefined.toString, bus.read.toString)
          for (addr <- s.load) {
            if (bus.addr != addr) mismatch("load address", hex(addr), hex(bus.addr))
            val word = model.loadWord(addr & ~3L)
            if (bus.rdata != word) mismatch(s"mem[${hex(addr)}] read", hex(word), hex(bus.rdata))
          }
          if (s.store.isDefined != bus.write) mismatch("write enable", s.store.isDefined.toString, bus.write.toString)
          for ((addr, data) <- s.store) {
            if (bus.addr != addr) mismatch("store address", hex(addr), hex(bus.addr))
            if (bus.mask != s.mask) mismatch("store mask", hex(s.mask), hex(bus.mask))
            val bits = (0 until 4).filter(k => (s.mask & (1 << k)) != 0).map(k => 255L << (8 * k)).sum
            if ((bus.data & bits) != data) mismatch(s"mem[${hex(addr)}]", hex(data), hex(bus.data & bits))
          }

          // Coverage
          executed = executed.updated(s.name, executed.getOrElse(s.name, 0) + 1)
          val offset = CoreModel.signed(CoreModel.u32(s.nextPc - s.pc))
          if (s.name == "jal" || (s.name == "bne" && offset != 4)) {
            val (low, high) = jumps.getOrElse(s.name, (0L, 0L))
            jumps = jumps.updated(s.name, (math.min(low, offset), math.max(high, offset)))
          }
          previous = s"${CoreModel.describe(s.inst, s.pc, dut.extended, dut.machine || dut.fast)} at pc ${hex(s.pc)}"
          halted = s.halt
          if (halted && (now.read || now.write)) fail("younger memory access at halt")
        }
      }
    }

    if (dut.pipeline) {
      // The serializing halt flushes younger slots, with no cost before its own WB.
      val expectedBubbles = 4 + hazards + 2 * (redirects - 1) + waits
      if (!dut.fast && waits != 33 * mulDivCount) fail(s"unexpected arithmetic wait: $waits")
      if (dut.fast && (waits < mulDivCount || waits > 17 * mulDivCount)) fail(s"unexpected A5 wait: $waits")
      if (bubbles != expectedBubbles) fail(s"expected $expectedBubbles bubbles, actual $bubbles")
      if (p.name == "tests/hazards" && (hazards != 2 || redirects != 3))
        fail(s"expected 2 load-use stalls and 2 redirects plus halt, got $hazards and $redirects")
    }
    // Match the host's reaction to the marker. No younger access may escape.
    dut.io.stall #= true
    for (_ <- 0 until 3) {
      dut.clockDomain.waitSampling()
      if (
        dut.io.commit.valid.toBoolean || dut.io.commit.rdWrite.toBoolean ||
        dut.io.dbus.read.toBoolean || dut.io.dbus.write.toBoolean
      )
        fail("side effect while frozen after halt")
    }
    // Final state. After the halt word's clock edge, every earlier write is visible.
    val errors = ArrayBuffer[String]()
    val regs = (0 until 32).map(i => dut.core.regFile.getBigInt(i).toLong)
    if (regs(0) != x0Garbage)
      errors += s"x0: register file entry 0 was written: expected it to keep ${hex(x0Garbage)}, actual ${hex(regs(0))}"
    for (i <- 1 until 32 if regs(i) != model.regs(i))
      errors += s"x$i expected ${hex(model.regs(i))}, actual ${hex(regs(i))}"
    def dmemWord(addr: Long): Long = dut.dmem.getBigInt(addr / 4).toLong
    for (w <- 0 until 1024 if dmemWord(w * 4L) != model.loadWord(w * 4L))
      errors += s"mem[${hex(w * 4L)}] expected ${hex(model.loadWord(w * 4L))}, actual ${hex(dmemWord(w * 4L))}"
    for (e <- p.expectations) {
      val actual = e.target match {
        case Left(0)     => 0L // x0 reads as 0; the check of entry 0 above covers writes to it
        case Left(r)     => regs(r)
        case Right(addr) => dmemWord(addr)
      }
      if (actual != e.value)
        errors += s"${e.name} expected ${hex(e.value)} (hand-written: ${e.text}), actual ${hex(actual)}"
    }
    if (errors.nonEmpty) fail("wrong state after the halt word:\n  " + errors.mkString("\n  "))

    totals = Totals(
      totals.programs + 1,
      totals.instructions + instructions,
      totals.stalls + stalls,
      totals.expectations + p.expectations.size,
      executed,
      jumps
    )
    RunResult(instructions, cycles, branches, misses, hazards, bypasses, redirects - 1, mulDivCount, waits)
  }
}

// One "# expect:" line of a test program: the value of a register or a DMEM word after the halt
// word, computed by hand, for example
//   # expect: x10 = 55
//   # expect: mem[0x100] = 0xffffffff
// Numbers are decimal or hex, negative allowed, and compared modulo 2^32.
case class Expectation(target: Either[Int, Long], value: Long, text: String) {
  def name: String = target match {
    case Left(r)     => s"x$r"
    case Right(addr) => f"mem[0x$addr%08x]"
  }
}

object Expectation {
  private val ExpectLine = """\s*#\s*expect:\s*(.*?)\s*=\s*(\S+)\s*""".r
  private val RegName = """x(\d+)""".r
  private val MemName = """mem\[\s*(\S+?)\s*\]""".r

  def parse(file: File): Seq[Expectation] = {
    val src = Source.fromFile(file)
    val lines =
      try src.getLines().toList
      finally src.close()
    lines.zipWithIndex.collect {
      case (line, i) if line.contains("expect:") =>
        def bad(why: String) = throw new IllegalArgumentException(s"$file:${i + 1}: $why: '$line'")
        line match {
          case ExpectLine(lhs, rhs) =>
            val target = lhs match {
              case RegName(r) if r.toInt < 32 => Left(r.toInt)
              case MemName(a) =>
                val addr = number(a)
                if (addr % 4 != 0 || addr >= 0x1000) bad("not a word-aligned DMEM address")
                Right(addr)
              case _ => bad("expected x0..x31 or mem[address] before '='")
            }
            Expectation(target, number(rhs), line.trim.stripPrefix("#").trim)
          case _ => bad("not of the form '# expect: x10 = 55' or '# expect: mem[0x100] = 0xffffffff'")
        }
    }
  }

  // Decimal or hex, optionally negative, as a 32-bit value: "-1" and "0xffffffff" are equal.
  def number(text: String): Long = {
    val negative = text.startsWith("-")
    val digits = text.stripPrefix("-").toLowerCase
    val magnitude = if (digits.startsWith("0x")) BigInt(digits.drop(2), 16) else BigInt(digits)
    ((if (negative) -magnitude else magnitude) & BigInt(0xffffffffL)).toLong
  }
}
