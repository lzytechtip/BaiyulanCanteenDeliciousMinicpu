package minicpu

// Simulation oracle only. Use unbounded arithmetic independent of the RTL algorithm.
object MulDivModel {
  val names = Vector("mul", "mulh", "mulhsu", "mulhu", "div", "divu", "rem", "remu")
  def apply(op: Int, a: Long, b: Long): Long = {
    val x = BigInt(a.toInt)
    val y = BigInt(b.toInt)
    val result: BigInt = op match {
      case 0               => x * y
      case 1               => (x * y) >> 32
      case 2               => (x * BigInt(b)) >> 32
      case 3               => (BigInt(a) * BigInt(b)) >> 32
      case 4 | 5 if b == 0 => BigInt(-1)
      case 6 | 7 if b == 0 => BigInt(a)
      case 4               => x / y
      case 5               => BigInt(a) / BigInt(b)
      case 6               => x % y
      case 7               => BigInt(a) % BigInt(b)
    }
    result.toLong & 0xffffffffL
  }
}
