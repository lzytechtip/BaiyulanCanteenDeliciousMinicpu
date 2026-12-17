package minicpu

import java.io.File
import java.nio.file.Files
import scala.sys.process._
import spinal.core._
import spinal.core.sim._

// Compile upstream sources unchanged with a bare test environment. Only this
// simulation preloads .data. The board and sw/link.ld still start with zero DMEM.
object RiscvTestsSim extends App {
  require(args.length == 1, "pass the path to a riscv-tests checkout")
  val isa = new File(args(0), "isa")
  val out = new File("sw/build/rv32ui")
  out.mkdirs()
  val dataBase = 0xf80
  val names = ("simple ld_st st_ld add sub and or slt addi andi ori slti lw sw bne jal"
    .split(" ")
    .toSeq ++ ExtendedPrograms.names)
  def build(name: String): TestProgram = {
    val source = new File(isa, s"rv32ui/$name.S")
    val elf = new File(out, s"$name.elf")
    val gcc = Seq(
      "riscv64-unknown-elf-gcc",
      "-march=rv32i",
      "-mabi=ilp32",
      "-nostdlib",
      "-nostartfiles",
      "-Ihw/spinal/minicpu/rv32ui",
      "-I" + new File(isa, "macros/scalar").getPath,
      s"-Wl,--no-relax,--defsym=dmem_base=$dataBase,-T,hw/spinal/minicpu/rv32ui/link.ld",
      "-o",
      elf.getPath,
      source.getPath
    )
    require(Process(gcc).! == 0, s"failed to compile $source")
    def section(id: String): Seq[BigInt] = {
      val file = new File(out, s"$name.$id.bin")
      val cmd = Seq("riscv64-unknown-elf-objcopy", "-O", "binary", "-j", "." + id, elf.getPath, file.getPath)
      require(Process(cmd).! == 0, s"failed to read $id from $elf")
      Files.readAllBytes(file.toPath).grouped(4).map(bytes => BigInt(1, bytes.reverse)).toVector
    }
    val data = section("data")
    require(dataBase + data.size * 4 <= 4096)
    val initial = data.zipWithIndex.map { case (v, i) => (dataBase / 4 + i) -> v.toLong }.toMap
    TestProgram(
      "rv32ui/" + name,
      section("text"),
      Seq(Expectation(Left(3), 0xffffffffL, "RVTEST_PASS")),
      stallPercent = 15,
      initial = initial
    )
  }
  val programs = names.map(build)
  Config.sim.compile(CoreHarness(pipeline = true, extended = true)).doSim(seed = 42) { dut =>
    dut.io.stall #= true
    dut.clockDomain.forkStimulus(period = 10)
    dut.clockDomain.waitSampling()
    val bench = new CoreBench(dut, 20000, 0xdeadbeefL)
    programs.foreach { p =>
      val result = bench.run(p)
      println(s"${p.name} passed: ${result.instructions} instructions")
    }
    println(s"RiscvTestsSim passed: ${programs.size} rv32ui programs, ${bench.totals.instructions} instructions")
  }
}
