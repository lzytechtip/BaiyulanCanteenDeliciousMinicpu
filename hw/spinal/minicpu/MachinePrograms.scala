package minicpu

import java.io.File
import java.nio.file.Files
import scala.util.Random

object MachinePrograms {
  // Keep extension mnemonics outside the course assembler's sw/tests directory.
  def source(name: String, text: String): String = {
    RandomProgram.dir.mkdirs()
    val file = new File(RandomProgram.dir, s"$name.S")
    val body = ".option arch, +m, +zicsr\n" + text + "\n.word 0x00100073\n"
    if (!file.exists || Files.readString(file.toPath) != body) Files.writeString(file.toPath, body)
    s"gen/$name"
  }
  val directed = """
    |# expect: x3 = -63
    |# expect: x4 = -9
    |# expect: x5 = -2
    |# expect: x6 = 0xffffffff
    |# expect: x7 = 0x7fffffff
    |# expect: x8 = 0x80000000
    |# expect: x9 = 0
    |# expect: x10 = -1
    |# expect: x11 = -9
    |# expect: x12 = 0
    |# expect: mem[4] = -63
    |addi x1,x0,-9
    |addi x2,x0,7
    |sw x1,0(x0)
    |lw x1,0(x0)
    |mul x3,x1,x2
    |sw x3,4(x0)
    |div x4,x3,x2
    |rem x5,x4,x2
    |mulh x6,x1,x2
    |lui x13,0x80000
    |mulhu x7,x13,x6
    |div x8,x13,x6
    |rem x9,x8,x6
    |divu x10,x1,x0
    |remu x11,x1,x0
    |mulhsu x0,x1,x2
    |bne x3,x0,skip
    |mul x12,x2,x2
    |skip: addi x12,x0,0
    |""".stripMargin

  def tests(seed: Long): Seq[TestProgram] = {
    val rnd = new Random(seed)
    def reg = "x" + rnd.nextInt(12)
    def instruction(): String = rnd.nextInt(12) match {
      case 0 => s"lui $reg,${rnd.nextInt(1 << 20)}"
      case 1 => s"addi $reg,$reg,${rnd.nextInt(4096) - 2048}"
      case 2 => s"sw $reg,${rnd.nextInt(8) * 4}(x0)"
      case 3 => s"lw $reg,${rnd.nextInt(8) * 4}(x0)"
      case k => s"${MulDivModel.names(k - 4)} $reg,$reg,$reg"
    }
    val names = (0 to 12).map { k =>
      val init = (1 to 11).map(i => s"li x$i,${rnd.nextInt()}").mkString("\n")
      source(s"machine_$k", if (k == 0) directed else init + "\n" + Seq.fill(180)(instruction()).mkString("\n"))
    }
    names.zip(Program.buildMany(names)).map { case (name, words) =>
      TestProgram(name, words, Expectation.parse(new File(Program.swDir, s"$name.S")), stallPercent = 25)
    }
  }
}
