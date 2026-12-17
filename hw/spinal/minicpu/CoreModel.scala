package minicpu

import scala.collection.mutable

// One instruction with its fields decoded. name is one of the 13 mnemonics or "halt".
// imm is the sign-extended immediate as a signed number (B and J: the byte offset from pc).
case class Decoded(name: String, rd: Int, rs1: Int, rs2: Int, imm: Long)

// What one instruction did when the model executed it.
case class ModelStep(
    pc: Long,
    inst: Long,
    name: String, // the mnemonic, "halt" or "unsupported"
    rdWrite: Option[(Int, Long)], // (rd, value) when it wrote a register; never for x0
    load: Option[Long], // the address lw read
    store: Option[(Long, Long)], // (address, value) sw wrote
    nextPc: Long
) {
  def halt: Boolean = name == "halt"
}

// Thrown when a program does something the 13-instruction core does not define.
class CoreModelError(message: String) extends Exception(message)

// Reference model of the core: an instruction-set simulator for the 13 instructions, written
// in plain Scala from the RISC-V spec. CoreSim runs it next to the hardware and compares.
// Every 32-bit value is kept in a Long as 0 .. 2^32-1.
//
// Any instruction outside the 13 throws, so that a test program that uses one (for example a
// GCC pseudo-instruction that expands to lui) fails loudly instead of testing nothing. Only with
// unsupportedAsNop = true does it execute them as no-ops, the way the core does.
class CoreModel(program: Seq[BigInt], unsupportedAsNop: Boolean = false) {
  import CoreModel._

  val regs = Array.fill(32)(0L)
  var pc: Long = CoreBus.resetPc
  private val mem = mutable.Map[Long, Long]() // word-aligned byte address -> word; missing = 0

  def loadWord(addr: Long): Long = mem.getOrElse(addr, 0L)

  // Executes the instruction at pc and returns what it did.
  def step(): ModelStep = {
    val index = pc / 4
    if (index >= program.size) throw new CoreModelError(f"pc 0x$pc%08x is past the end of the program")
    val inst = program(index.toInt).toLong
    val d = decode(inst) match {
      case Some(d)                  => d
      case None if unsupportedAsNop => Decoded("unsupported", 0, 0, 0, 0)
      case None =>
        throw new CoreModelError(
          f"pc 0x$pc%08x: instruction 0x$inst%08x is not one of the 13 base instructions"
        )
    }

    val a = regs(d.rs1)
    val b = regs(d.rs2)
    var result: Option[Long] = None // the value for rd, if the instruction writes one
    var load: Option[Long] = None
    var store: Option[(Long, Long)] = None
    var nextPc = u32(pc + 4)

    d.name match {
      case "add"  => result = Some(u32(a + b))
      case "sub"  => result = Some(u32(a - b))
      case "and"  => result = Some(a & b)
      case "or"   => result = Some(a | b)
      case "slt"  => result = Some(if (signed(a) < signed(b)) 1 else 0)
      case "addi" => result = Some(u32(a + d.imm))
      case "andi" => result = Some(a & u32(d.imm))
      case "ori"  => result = Some(a | u32(d.imm))
      case "slti" => result = Some(if (signed(a) < d.imm) 1 else 0)
      case "lw" =>
        val addr = address(a, d.imm, "lw")
        load = Some(addr)
        result = Some(loadWord(addr))
      case "sw" =>
        val addr = address(a, d.imm, "sw")
        store = Some((addr, b))
        mem(addr) = b
      case "bne" => if (a != b) nextPc = u32(pc + d.imm)
      case "jal" =>
        result = Some(u32(pc + 4))
        nextPc = u32(pc + d.imm)
      case "halt" | "unsupported" => // no-op
    }

    // x0 is never written.
    val rdWrite = result.filter(_ => d.rd != 0).map(value => (d.rd, value))
    for ((r, value) <- rdWrite) regs(r) = value

    val stepped = ModelStep(pc, inst, d.name, rdWrite, load, store, nextPc)
    pc = nextPc
    stepped
  }

  private def address(base: Long, imm: Long, what: String): Long = {
    val addr = u32(base + imm)
    if (addr % 4 != 0) throw new CoreModelError(f"pc 0x$pc%08x: $what address 0x$addr%08x is not word aligned")
    addr
  }
}

object CoreModel {
  def u32(x: Long): Long = x & 0xffffffffL
  def signed(x: Long): Long = if (x >= 0x80000000L) x - (1L << 32) else x

  // Decodes one of the 13 instructions or the halt word; None for anything else.
  def decode(inst: Long): Option[Decoded] = {
    def bits(hi: Int, lo: Int): Long = (inst >> lo) & ((1L << (hi - lo + 1)) - 1)
    def signExtend(value: Long, width: Int): Long =
      if ((value >> (width - 1)) == 1) value - (1L << width) else value

    val opcode = bits(6, 0).toInt
    val rd = bits(11, 7).toInt
    val funct3 = bits(14, 12).toInt
    val rs1 = bits(19, 15).toInt
    val rs2 = bits(24, 20).toInt
    val funct7 = bits(31, 25).toInt

    val immI = signExtend(bits(31, 20), 12)
    val immS = signExtend((bits(31, 25) << 5) | bits(11, 7), 12)
    val immB = signExtend((bits(31, 31) << 12) | (bits(7, 7) << 11) | (bits(30, 25) << 5) | (bits(11, 8) << 1), 13)
    val immJ = signExtend((bits(31, 31) << 20) | (bits(19, 12) << 12) | (bits(20, 20) << 11) | (bits(30, 21) << 1), 21)

    def rType(name: String) = Some(Decoded(name, rd, rs1, rs2, 0))
    def iType(name: String) = Some(Decoded(name, rd, rs1, 0, immI))

    if (inst == CoreBus.haltWord) return Some(Decoded("halt", 0, 0, 0, 0))
    (opcode, funct3, funct7) match {
      case (0x33, 0, 0x00) => rType("add")
      case (0x33, 0, 0x20) => rType("sub")
      case (0x33, 7, 0x00) => rType("and")
      case (0x33, 6, 0x00) => rType("or")
      case (0x33, 2, 0x00) => rType("slt")
      case (0x13, 0, _)    => iType("addi")
      case (0x13, 7, _)    => iType("andi")
      case (0x13, 6, _)    => iType("ori")
      case (0x13, 2, _)    => iType("slti")
      case (0x03, 2, _)    => iType("lw")
      case (0x23, 2, _)    => Some(Decoded("sw", 0, rs1, rs2, immS))
      case (0x63, 1, _)    => Some(Decoded("bne", 0, rs1, rs2, immB))
      case (0x6f, _, _)    => Some(Decoded("jal", rd, 0, 0, immJ))
      case _               => None
    }
  }

  // The instruction in assembly syntax, for error messages; pc gives branch and jump targets.
  def describe(inst: Long, pc: Long): String = decode(inst) match {
    case None => f"unsupported instruction 0x$inst%08x"
    case Some(d) =>
      d.name match {
        case "lw"                             => s"lw x${d.rd}, ${d.imm}(x${d.rs1})"
        case "sw"                             => s"sw x${d.rs2}, ${d.imm}(x${d.rs1})"
        case "bne"                            => f"bne x${d.rs1}, x${d.rs2}, 0x${u32(pc + d.imm)}%x"
        case "jal"                            => f"jal x${d.rd}, 0x${u32(pc + d.imm)}%x"
        case "halt"                           => "halt word .word 0x00100073"
        case "addi" | "andi" | "ori" | "slti" => s"${d.name} x${d.rd}, x${d.rs1}, ${d.imm}"
        case _                                => s"${d.name} x${d.rd}, x${d.rs1}, x${d.rs2}"
      }
  }
}
