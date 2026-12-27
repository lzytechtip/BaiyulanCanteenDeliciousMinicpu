package minicpu

import java.io.File
import scala.io.Source
import scala.sys.process._

// Programs for the core live in sw/ as assembly sources (sw/tests/*.S, sw/programs/*.S) or, for
// the unified layout, C sources (sw/c/*.c). sw/Makefile assembles or compiles and links them with
// the RISC-V GCC toolchain into sw/build/<name>.hex: one 32-bit word per line as 8 hex digits, the
// same format the course assembler writes.
// The words are loaded into the instruction memory from address 0; programs in sw/unified/ and
// sw/c/ are images for the RAM of the SoC's unified memory layout instead (sw/Makefile,
// soc.UnifiedMemoryMap).
object Program {
  val swDir = new File("sw")
  val sourceExtensions = Seq(".S", ".c")

  // The toolchain's tool names start with this, found as sw/Makefile finds it: riscv-none-elf-gcc
  // on the PATH, or else where the TA's GCCNone installs it (README, "工具").
  lazy val crossPrefix: String = sys.env.getOrElse(
    "CROSS", {
      val path = sys.env.getOrElse("PATH", "").split(File.pathSeparator)
      if (path.exists(dir => new File(dir, "riscv-none-elf-gcc").canExecute)) "riscv-none-elf-"
      else "/opt/riscv-none-elf/bin/riscv-none-elf-"
    }
  )

  // Builds sw/<name>.S or sw/<name>.c, e.g. build("tests/arith"), and returns its words.
  // make only reassembles when the source changed.
  def build(name: String): Seq[BigInt] = {
    buildMany(Seq(name)).head
  }

  // Keep make's dependency checks but amortize process startup across a suite.
  def buildMany(names: Seq[String]): Seq[Seq[BigInt]] = {
    val targets = names.map(name => s"build/$name.hex")
    for (batch <- targets.grouped(64)) {
      val status = Process(Seq("make", "-s", "-j4") ++ batch, swDir).!
      require(status == 0, "make -C sw failed; check the RISC-V GCC toolchain and diagnostics above")
    }
    targets.map(target => readHex(new File(swDir, target)))
  }

  // Names of the sources in sw/<dir>/, e.g. list("tests") = Seq("tests/arith", "tests/branch", ...).
  def list(dir: String): Seq[String] = {
    val files = Option(new File(swDir, dir).listFiles()).getOrElse(Array.empty[File]).map(_.getName)
    val names = for (f <- files; ext <- sourceExtensions if f.endsWith(ext)) yield s"$dir/${f.stripSuffix(ext)}"
    names.sorted.toSeq
  }

  // The source file of a program: source("c/hello") = sw/c/hello.c.
  def source(name: String): File =
    sourceExtensions
      .map(ext => new File(swDir, name + ext))
      .find(_.isFile)
      .getOrElse(throw new IllegalArgumentException(s"no sw/$name${sourceExtensions.mkString("{", ",", "}")}"))

  // Reads a hex image: one word per line; blank lines and lines starting with # or // are skipped.
  def readHex(file: File): Seq[BigInt] = {
    val src = Source.fromFile(file)
    try {
      src
        .getLines()
        .map(_.trim)
        .filter(l => l.nonEmpty && !l.startsWith("#") && !l.startsWith("//"))
        .map { l =>
          require(l.matches("[0-9a-fA-F]{1,8}"), s"$file: not a 32-bit hex word: '$l'")
          BigInt(l, 16)
        }
        .toSeq
    } finally src.close()
  }
}
