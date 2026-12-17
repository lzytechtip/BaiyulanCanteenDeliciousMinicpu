package fibcalculator

// Reference model shared by the simulation and the formal check.
object FibModel {
  val width = 32
  private val mask = (BigInt(1) << width) - 1

  // fib(k) mod 2^32 for k = 0..256, with fib(0) = 0 and fib(1) = 1.
  // Index 256 is included because the DUT's fib1 register holds fib(counter + 1).
  val table: IndexedSeq[BigInt] = {
    val a = Array.fill[BigInt](257)(0)
    a(1) = 1
    for (k <- 2 to 256) a(k) = (a(k - 1) + a(k - 2)) & mask
    a.toIndexedSeq
  }

  // Largest n whose fib(n) fits in 32 bits without wrapping: fib(47) = 2971215073.
  val lastExact: Int = 47
}
