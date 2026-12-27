package minicpu

import java.io.File
import java.nio.file.Files
import scala.sys.process._
import spinal.core._
import spinal.core.sim._

// Compile upstream sources unchanged with a bare test environment. This
// suite loads the upstream data section into the test harness at dataBase.
object RiscvTestsSim extends App {
  require(
    args.length == 1 || (args.length == 2 && Set("a4", "a5")(args(1))),
    "pass a riscv-tests checkout and optional a4 or a5"
  )
  val machine = args.lift(1).contains("a4")
  val fast = args.lift(1).contains("a5")
  val isa = new File(args(0), "isa")
  val out = new File(if (fast) "sw/build/a5" else if (machine) "sw/build/a4" else "sw/build/rv32ui")
  out.mkdirs()
  val dataBase = 0xf80
  val integer = ("simple ld_st st_ld add sub and or slt addi andi ori slti lw sw bne jal"
    .split(" ")
    .toSeq ++ ExtendedPrograms.names)
  val names = if (machine || fast) integer ++ MulDivModel.names else integer
  def build(name: String): TestProgram = {
    val isM = MulDivModel.names.contains(name)
    val suite = if (isM) "rv32um" else "rv32ui"
    val source = new File(isa, s"$suite/$name.S")
    val elf = new File(out, s"$name.elf")
    val gcc = Seq(
      Program.crossPrefix + "gcc",
      if (isM) "-march=rv32im" else "-march=rv32i",
      "-mabi=ilp32",
      "-nostdlib",
      "-nostartfiles",
      "-Ihw/spinal/minicpu/sim/rv32ui",
      "-I" + new File(isa, "macros/scalar").getPath,
      s"-Wl,--no-relax,--defsym=dmem_base=$dataBase,-T,hw/spinal/minicpu/sim/rv32ui/link.ld",
      "-o",
      elf.getPath,
      source.getPath
    )
    require(Process(gcc).! == 0, s"failed to compile $source")
    def section(id: String): Seq[BigInt] = {
      val file = new File(out, s"$name.$id.bin")
      val cmd = Seq(Program.crossPrefix + "objcopy", "-O", "binary", "-j", "." + id, elf.getPath, file.getPath)
      require(Process(cmd).! == 0, s"failed to read $id from $elf")
      Files.readAllBytes(file.toPath).grouped(4).map(bytes => BigInt(1, bytes.reverse)).toVector
    }
    val data = section("data")
    require(dataBase + data.size * 4 <= 4096)
    val initial = data.zipWithIndex.map { case (v, i) => (dataBase / 4 + i) -> v.toLong }.toMap
    TestProgram(
      suite + "/" + name,
      section("text"),
      Seq(Expectation(Left(3), 0xffffffffL, "RVTEST_PASS")),
      stallPercent = 15,
      initial = initial
    )
  }
  val programs = names.map(build)
  Config.sim.compile(CoreHarness(pipeline = true, extended = true, machine = machine, fast = fast)).doSim(seed = 42) {
    dut =>
      if (machine) dut.io.irq #= 0
      dut.io.stall #= true
      dut.clockDomain.forkStimulus(period = 10)
      dut.clockDomain.waitSampling()
      val bench = new CoreBench(dut, 20000, 0xdeadbeefL)
      programs.foreach { p =>
        val result = bench.run(p)
        println(s"${p.name} passed: ${result.instructions} instructions")
      }
      println(s"RiscvTestsSim passed: ${programs.size} upstream programs, ${bench.totals.instructions} instructions")
  }
}
