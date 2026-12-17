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
  val unsupportedTests = Program.list("tests/unsupported").map(directed(_, unsupportedAsNop = true))
  val randomTests = (0 until randomPrograms).map { k =>
    val name = RandomProgram.write(k, seed)
    TestProgram(name, Program.build(name), stallPercent = 10)
  }

  Config.sim.compile(CoreHarness()).doSim(seed = seed) { dut =>
    dut.io.stall #= true
    dut.clockDomain.forkStimulus(period = 10)
    // forkStimulus holds its own reset for the first cycles and then releases it. Wait for that,
    // so it cannot release the reset that each run below asserts.
    dut.clockDomain.waitSampling()
    val bench = new CoreBench(dut, maxCycles, x0Garbage)

    for (p <- directedTests ++ unsupportedTests) {
      val r = bench.run(p)
      println(s"${p.name} passed: ${r.instructions} instructions, ${p.expectations.size} expectations")
    }
    val directedRuns = bench.totals
    for (p <- randomTests) bench.run(p)
    val randomRuns = bench.totals.minus(directedRuns)

    // Coverage: every instruction ran, and bne and jal both jumped further than 2048 bytes in
    // both directions (so bit 11 of their immediates was 0 and 1 with either sign).
    val t = bench.totals
    val names = Seq("add", "sub", "and", "or", "slt", "addi", "andi", "ori", "slti", "lw", "sw", "bne", "jal")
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
      s"CoreSim passed: ${directedTests.size + unsupportedTests.size} directed tests " +
        s"(${directedRuns.instructions} instructions, ${directedRuns.expectations} hand-written expectations), " +
        s"${randomTests.size} random programs (${randomRuns.instructions} instructions, " +
        s"${randomRuns.stalls} stalled cycles), all checked in lockstep against CoreModel"
    )
  }
}

// A program to run, and what to check besides the model.
case class TestProgram(
    name: String,
    words: Seq[BigInt],
    expectations: Seq[Expectation] = Nil, // hand-written "# expect:" lines
    unsupportedAsNop: Boolean = false, // instructions outside the 13 are allowed (as no-ops)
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

  case class RunResult(instructions: Int, cycles: Int)

  def hex(value: Long): String = f"0x$value%08x"

  def run(p: TestProgram): RunResult = {
    def fail(message: String): Nothing = throw new AssertionError(s"${p.name}: $message")
    require(p.words.size <= 1024, s"${p.name}: does not fit in IMEM")

    // Hold the core in reset, stalled, while the program is loaded and DMEM is cleared.
    dut.io.stall #= true
    dut.clockDomain.assertReset()
    dut.clockDomain.waitRisingEdge()
    for (i <- 0 until 1024) dut.imem.setBigInt(i, if (i < p.words.size) p.words(i) else BigInt(0))
    for (i <- 0 until 1024) dut.dmem.setBigInt(i, 0)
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
      if (v != 0) fail(s"mem[${hex(i * 4L)}] was written during the reset: expected 0x00000000, actual ${hex(v)}")
    }
    dut.clockDomain.deassertReset()

    val model = new CoreModel(p.words, p.unsupportedAsNop)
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
      // before this clock edge: commit and dbus describe the instruction that executed in the
      // cycle that this edge ends, and its register and memory writes are not visible yet.
      val c = dut.io.commit
      val d = dut.io.dbus
      if (stall) {
        if (c.valid.toBoolean || d.read.toBoolean || d.write.toBoolean)
          fail(
            s"cycle $cycles: stall was high but commit.valid = ${c.valid.toBoolean}, " +
              s"dbus.read = ${d.read.toBoolean}, dbus.write = ${d.write.toBoolean} (expected all false)"
          )
        stalls += 1
      } else {
        if (!c.valid.toBoolean) fail(s"cycle $cycles: stall was low but commit.valid is low")
        val s =
          try model.step()
          catch { case e: CoreModelError => fail(e.getMessage) }
        instructions += 1
        val where = s"instruction $instructions at pc ${hex(s.pc)} (${CoreModel.describe(s.inst, s.pc)})"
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

        // Load
        (s.load, d.read.toBoolean) match {
          case (Some(a), true)  => if (d.addr.toLong != a) mismatch("lw address", hex(a), hex(d.addr.toLong))
          case (Some(a), false) => fail(s"$where: expected a load from mem[${hex(a)}], actual dbus.read low")
          case (None, true)     => fail(s"$where: expected no load, actual dbus.read high at ${hex(d.addr.toLong)}")
          case (None, false)    =>
        }

        // Store
        (s.store, d.write.toBoolean) match {
          case (Some((a, v)), true) =>
            if (d.addr.toLong != a) mismatch("sw address", hex(a), hex(d.addr.toLong))
            if (d.wdata.toLong != v) mismatch(s"mem[${hex(a)}]", hex(v), hex(d.wdata.toLong))
            if (d.wmask.toInt != 0xf) mismatch("sw byte mask", "1111", d.wmask.toInt.toBinaryString)
          case (Some((a, v)), false) => mismatch(s"mem[${hex(a)}]", s"${hex(v)} (a store)", "no store")
          case (None, true) =>
            fail(s"$where: expected no store, actual mem[${hex(d.addr.toLong)}] = ${hex(d.wdata.toLong)}")
          case (None, false) =>
        }

        // Coverage
        executed = executed.updated(s.name, executed.getOrElse(s.name, 0) + 1)
        val offset = CoreModel.signed(CoreModel.u32(s.nextPc - s.pc))
        if (s.name == "jal" || (s.name == "bne" && offset != 4)) {
          val (low, high) = jumps.getOrElse(s.name, (0L, 0L))
          jumps = jumps.updated(s.name, (math.min(low, offset), math.max(high, offset)))
        }
        previous = s"${CoreModel.describe(s.inst, s.pc)} at pc ${hex(s.pc)}"
        halted = s.halt
      }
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
    RunResult(instructions, cycles)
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
