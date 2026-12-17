package minicpu

import scala.collection.mutable

// One instruction with its fields decoded. name is a supported mnemonic or "halt".
// imm is the sign-extended immediate as a signed number (B and J: the byte offset from pc).
case class Decoded(name: String, rd: Int, rs1: Int, rs2: Int, imm: Long)

// What one instruction did when the model executed it.
case class ModelStep(
    pc: Long,
    inst: Long,
    name: String, // the mnemonic, "halt" or "unsupported"
    rdWrite: Option[(Int, Long)], // (rd, value) when it wrote a register; never for x0
    load: Option[Long], // byte address of the load
    store: Option[(Long, Long)], // byte address and lane-aligned data
    mask: Int,
    nextPc: Long
) {
  def halt: Boolean = name == "halt"
}

// Thrown when a program does something the selected core does not define.
class CoreModelError(message: String) extends Exception(message)

// Reference model of the core: an instruction-set simulator for both instruction sets, written
// in plain Scala from the RISC-V spec. CoreSim runs it next to the hardware and compares.
// Every 32-bit value is kept in a Long as 0 .. 2^32-1.
//
// Any instruction outside the selected profile throws, so that a test program that uses one (for example a
// GCC pseudo-instruction that expands to lui) fails loudly instead of testing nothing. Only with
// unsupportedAsNop = true does it execute them as no-ops, the way the core does.
class CoreModel(
    program: Seq[BigInt],
    unsupportedAsNop: Boolean = false,
    extended: Boolean = false,
    initial: Map[Int, Long] = Map.empty,
    machine: Boolean = false
) {
  import CoreModel._

  val regs = Array.fill(32)(0L)
  var pc: Long = CoreBus.resetPc
  private val mem = mutable.Map[Long, Long]() // word-aligned byte address -> word; missing = 0

  initial.foreach { case (index, word) => mem(index * 4L) = word }
  def loadWord(addr: Long): Long = mem.getOrElse(addr, 0L)

  // Executes the instruction at pc and returns what it did.
  def step(): ModelStep = {
    if (pc % 4 != 0) throw new CoreModelError(f"unaligned pc 0x$pc%08x")
    val index = pc / 4
    if (index >= program.size) throw new CoreModelError(f"pc 0x$pc%08x is past the end of the program")
    val inst = program(index.toInt).toLong
    val d = decode(inst, extended, machine) match {
      case Some(d)                  => d
      case None if unsupportedAsNop => Decoded("unsupported", 0, 0, 0, 0)
      case None =>
        throw new CoreModelError(
          f"pc 0x$pc%08x: instruction 0x$inst%08x is outside the selected instruction set"
        )
    }

    val a = regs(d.rs1)
    val b = regs(d.rs2)
    var result: Option[Long] = None // the value for rd, if the instruction writes one
    var load: Option[Long] = None
    var store: Option[(Long, Long)] = None
    var nextPc = u32(pc + 4)

    val rhs = if ((inst & 0x7f) == 0x13) u32(d.imm) else b
    val shamt = rhs.toInt & 31
    val size = d.name match {
      case "lb" | "lbu" | "sb" => 1
      case "lh" | "lhu" | "sh" => 2
      case _                   => 4
    }
    var mask = 0
    d.name match {
      case name if MulDivModel.names.contains(name) =>
        result = Some(MulDivModel(MulDivModel.names.indexOf(name), a, b))
      case "add"            => result = Some(u32(a + b))
      case "sub"            => result = Some(u32(a - b))
      case "and"            => result = Some(a & b)
      case "or"             => result = Some(a | b)
      case "slt"            => result = Some(if (signed(a) < signed(b)) 1 else 0)
      case "addi"           => result = Some(u32(a + d.imm))
      case "andi"           => result = Some(a & u32(d.imm))
      case "ori"            => result = Some(a | u32(d.imm))
      case "slti"           => result = Some(if (signed(a) < d.imm) 1 else 0)
      case "sll" | "slli"   => result = Some(u32(a << shamt))
      case "srl" | "srli"   => result = Some(a >>> shamt)
      case "sra" | "srai"   => result = Some(u32(signed(a) >> shamt))
      case "xor" | "xori"   => result = Some(a ^ rhs)
      case "sltu" | "sltiu" => result = Some(if (a < rhs) 1L else 0L)
      case "lui"            => result = Some(u32(d.imm))
      case "auipc"          => result = Some(u32(pc + d.imm))
      case "lb" | "lbu" | "lh" | "lhu" | "lw" =>
        val addr = address(a, d.imm, size)
        load = Some(addr)
        val raw = loadWord(addr & ~3L) >>> ((addr.toInt & 3) * 8)
        result = Some(u32(d.name match {
          case "lb"  => raw.toByte.toLong
          case "lh"  => raw.toShort.toLong
          case "lbu" => raw & 255
          case "lhu" => raw & 65535
          case _     => raw
        }))
      case "sb" | "sh" | "sw" =>
        val addr = address(a, d.imm, size)
        val base = addr & ~3L
        val lane = addr.toInt & 3
        mask = ((1 << size) - 1) << lane
        val bits = ((1L << (8 * size)) - 1) << (8 * lane)
        val data = (b << (8 * lane)) & bits
        store = Some((addr, data))
        mem(base) = (loadWord(base) & ~bits) | data
      case "beq" | "bne" | "blt" | "bge" | "bltu" | "bgeu" =>
        val jump = d.name match {
          case "beq"  => a == b
          case "bne"  => a != b
          case "blt"  => signed(a) < signed(b)
          case "bge"  => signed(a) >= signed(b)
          case "bltu" => a < b
          case "bgeu" => a >= b
        }
        if (jump) nextPc = u32(pc + d.imm)
      case "jalr" =>
        result = Some(nextPc)
        nextPc = u32(a + d.imm) & ~1L
      case "jal" =>
        result = Some(u32(pc + 4))
        nextPc = u32(pc + d.imm)
      case "halt" | "unsupported" => // no-op
    }

    // x0 is never written.
    val rdWrite = result.filter(_ => d.rd != 0).map(value => (d.rd, value))
    for ((r, value) <- rdWrite) regs(r) = value

    val stepped = ModelStep(pc, inst, d.name, rdWrite, load, store, mask, nextPc)
    pc = nextPc
    stepped
  }

  private def address(base: Long, imm: Long, size: Int): Long = {
    val addr = u32(base + imm)
    if (addr % size != 0) throw new CoreModelError(f"pc 0x$pc%08x: access at 0x$addr%08x is not aligned to $size bytes")
    addr
  }
}

object CoreModel {
  def u32(x: Long): Long = x & 0xffffffffL
  def signed(x: Long): Long = if (x >= 0x80000000L) x - (1L << 32) else x

  // Decodes a supported instruction or the halt word; None for anything else.
  def decode(inst: Long, extended: Boolean = false, machine: Boolean = false): Option[Decoded] = {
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
      case (0x33, 0, 0x00)         => rType("add")
      case (0x33, 0, 0x20)         => rType("sub")
      case (0x33, 7, 0x00)         => rType("and")
      case (0x33, 6, 0x00)         => rType("or")
      case (0x33, 2, 0x00)         => rType("slt")
      case (0x13, 0, _)            => iType("addi")
      case (0x13, 7, _)            => iType("andi")
      case (0x13, 6, _)            => iType("ori")
      case (0x13, 2, _)            => iType("slti")
      case (0x03, 2, _)            => iType("lw")
      case (0x23, 2, _)            => Some(Decoded("sw", 0, rs1, rs2, immS))
      case (0x63, 1, _)            => Some(Decoded("bne", 0, rs1, rs2, immB))
      case (0x6f, _, _)            => Some(Decoded("jal", rd, 0, 0, immJ))
      case (0x33, f, 1) if machine => rType(MulDivModel.names(f))
      case _ if !extended          => None
      case (0x33, 1, 0)            => rType("sll")
      case (0x33, 3, 0)            => rType("sltu")
      case (0x33, 4, 0)            => rType("xor")
      case (0x33, 5, 0)            => rType("srl")
      case (0x33, 5, 32)           => rType("sra")
      case (0x13, 1, 0)            => iType("slli")
      case (0x13, 3, _)            => iType("sltiu")
      case (0x13, 4, _)            => iType("xori")
      case (0x13, 5, 0)            => iType("srli")
      case (0x13, 5, 32)           => iType("srai")
      case (0x37, _, _)            => Some(Decoded("lui", rd, 0, 0, inst & ~4095L))
      case (0x17, _, _)            => Some(Decoded("auipc", rd, 0, 0, inst & ~4095L))
      case (0x67, 0, _)            => iType("jalr")
      case (0x03, 0, _)            => iType("lb")
      case (0x03, 1, _)            => iType("lh")
      case (0x03, 4, _)            => iType("lbu")
      case (0x03, 5, _)            => iType("lhu")
      case (0x23, 0 | 1, _)        => Some(Decoded(if (funct3 == 0) "sb" else "sh", 0, rs1, rs2, immS))
      case (0x63, 0 | 4 | 5 | 6 | 7, _) =>
        val name = Map(0 -> "beq", 4 -> "blt", 5 -> "bge", 6 -> "bltu", 7 -> "bgeu")(funct3)
        Some(Decoded(name, 0, rs1, rs2, immB))
      case _ => None
    }
  }

  // The instruction in assembly syntax, for error messages; pc gives branch and jump targets.
  def describe(inst: Long, pc: Long, extended: Boolean = false, machine: Boolean = false): String =
    decode(inst, extended, machine) match {
      case None => f"unsupported instruction 0x$inst%08x"
      case Some(d) =>
        d.name match {
          case "lw" | "lb" | "lbu" | "lh" | "lhu" | "jalr" => s"${d.name} x${d.rd}, ${d.imm}(x${d.rs1})"
          case "sw" | "sb" | "sh"                          => s"${d.name} x${d.rs2}, ${d.imm}(x${d.rs1})"
          case "bne" | "beq" | "blt" | "bge" | "bltu" | "bgeu" =>
            f"${d.name} x${d.rs1}, x${d.rs2}, 0x${u32(pc + d.imm)}%x"
          case "jal"                                               => f"jal x${d.rd}, 0x${u32(pc + d.imm)}%x"
          case "halt"                                              => "halt word .word 0x00100073"
          case "lui" | "auipc"                                     => s"${d.name} x${d.rd}, ${d.imm >>> 12}"
          case "slli" | "srli" | "srai"                            => s"${d.name} x${d.rd}, x${d.rs1}, ${d.imm & 31}"
          case "addi" | "andi" | "ori" | "slti" | "xori" | "sltiu" => s"${d.name} x${d.rd}, x${d.rs1}, ${d.imm}"
          case _                                                   => s"${d.name} x${d.rd}, x${d.rs1}, x${d.rs2}"
        }
    }
}
