package minicpu

import java.io.File
import java.nio.file.Files
import scala.util.Random

// Generated extensions stay in sw/gen. The course assembler can still
// process every ordinary sw/tests source. GCC encodes all instructions.
object ExtendedPrograms {
  val names = "sll sltu xor srl sra sltiu xori slli srli srai lb lh lbu lhu jalr sb sh beq blt bge bltu bgeu lui auipc"
    .split(" ")
    .toSeq
  private val directed = """
    |# expect: x1 = 0x80000000
    |# expect: x2 = 0xffffffff
    |# expect: x3 = 0x80000000
    |# expect: x4 = 1
    |# expect: x5 = 0xffffffff
    |# expect: x6 = 0x7fffffff
    |# expect: x7 = 1
    |# expect: x8 = 0
    |# expect: x9 = 0xffffff80
    |# expect: x10 = 128
    |# expect: x11 = 0xffff8000
    |# expect: x12 = 32768
    |# expect: mem[0] = 0x800080ff
    |# expect: x13 = 64
    |# expect: x14 = 76
    |# expect: x15 = 77
    |# expect: x31 = 0
    |lui x1,0x80000
    |addi x2,x0,-1
    |sll x3,x2,x2
    |srl x4,x1,x2
    |sra x5,x1,x2
    |xor x6,x1,x2
    |sltu x7,x4,x1
    |sltiu x8,x2,-1
    |sw x1,0(x0)
    |lb x9,3(x0)
    |lbu x10,3(x0)
    |lh x11,2(x0)
    |lhu x12,2(x0)
    |sb x2,0(x0)
    |sb x10,1(x0)
    |sh x12,2(x0)
    |auipc x13,0
    |addi x14,x13,17
    |jalr x14,0(x14)
    |sw x0,0(x0)
    |addi x15,x14,1
    |blt x1,x0,signed_ok
    |addi x31,x0,1
    |signed_ok: bgeu x1,x0,unsigned_ok
    |addi x31,x0,2
    |unsigned_ok: bltu x4,x1,lt_ok
    |addi x31,x0,3
    |lt_ok: bge x4,x4,ge_ok
    |addi x31,x0,4
    |ge_ok: beq x1,x3,end
    |addi x31,x0,5
    |end: auipc x16,0
    |addi x16,x16,25
    |sw x16,4(x0)
    |lw x17,4(x0)
    |jalr x18,0(x17)
    |addi x31,x0,6
    |sub x19,x17,x18
    |# expect: x19 = 5
    |.word 0x00100073
    |""".stripMargin

  def tests(seed: Long): Seq[TestProgram] = {
    val rnd = new Random(seed)
    def reg = "x" + rnd.nextInt(16)
    def randomInstruction(): String = rnd.nextInt(6) match {
      case 0 => s"${Seq("sll", "srl", "sra", "sltu", "xor")(rnd.nextInt(5))} $reg,$reg,$reg"
      case 1 => s"${Seq("slli", "srli", "srai")(rnd.nextInt(3))} $reg,$reg,${rnd.nextInt(32)}"
      case 2 => s"${Seq("sltiu", "xori")(rnd.nextInt(2))} $reg,$reg,${rnd.nextInt(4096) - 2048}"
      case 3 => s"${Seq("lui", "auipc")(rnd.nextInt(2))} $reg,${rnd.nextInt(1 << 20)}"
      case 4 =>
        val op = Seq("beq", "bne", "blt", "bge", "bltu", "bgeu")(rnd.nextInt(6))
        s"$op $reg,$reg,1f\naddi $reg,$reg,1\n1: addi x0,x0,0"
      case _ =>
        val op = Seq("lb", "lbu", "lh", "lhu", "lw", "sb", "sh", "sw")(rnd.nextInt(8))
        val bytes = if (op.contains("h")) 2 else if (op.contains("w")) 4 else 1
        s"$op $reg,${rnd.nextInt(32 / bytes) * bytes}(x0)"
    }
    RandomProgram.dir.mkdirs()
    val generated = (0 to 20).map { k =>
      val name = s"gen/extended_$k"
      val file = new File(Program.swDir, s"$name.S")
      val text = if (k == 0) directed else Seq.fill(400)(randomInstruction()).mkString("", "\n", "\n.word 0x00100073\n")
      if (!file.exists || Files.readString(file.toPath) != text) Files.writeString(file.toPath, text)
      (name, Expectation.parse(file))
    }
    generated.zip(Program.buildMany(generated.map(_._1))).map { case ((name, expected), words) =>
      TestProgram(name, words, expected, stallPercent = 20)
    }
  }
}
