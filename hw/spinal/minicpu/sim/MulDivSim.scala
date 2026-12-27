package minicpu

import spinal.core._
import spinal.core.sim._

object MulDivSim extends App {
  val fast = args.toList == List("fast")
  Config.sim.compile[ArithmeticUnit](if (fast) FastMulDiv() else MulDiv()).doSim(seed = 42) { dut =>
    val cd = dut.clockDomain
    val io = dut.io
    io.enable #= false
    io.start #= false
    io.funct3 #= 0
    io.a #= 0
    io.b #= 0
    cd.forkStimulus(10)
    cd.waitSampling()
    var checks = 0
    var last = Option.empty[(Int, Long, Long)]
    def delay(op: Int, a: Long, b: Long): Int = {
      def mag(n: Long) = if ((op & 1) == 0) math.abs(n.toInt.toLong) else n
      val d = mag(b)
      val key = (op & 5, a, b)
      val short = op >= 4 && (last.contains(key) || d == 0 || java.lang.Long.bitCount(d) == 1 || mag(a) < d)
      last = if (op >= 4) Some(key) else None
      if (!fast) 32 else if (short) 0 else 16
    }
    def edge(): Unit = { cd.waitSampling(); sleep(1) }
    def start(op: Int, a: Long, b: Long): Unit = {
      io.start #= true
      io.enable #= true
      io.funct3 #= op
      io.a #= a
      io.b #= b
      edge()
      io.start #= false
      io.a.randomize()
      io.b.randomize()
      io.funct3.randomize()
    }
    def check(op: Int, a: Long, b: Long): Unit = {
      start(op, a, b)
      val expected = MulDivModel(op, a, b)
      val n = delay(op, a, b)
      assert(io.done.toBoolean == (n == 0) && io.busy.toBoolean == (n > 0))
      for (i <- 1 to n) {
        if (simRandom.nextInt(8) == 0) {
          io.enable #= false
          edge()
          assert(io.busy.toBoolean && !io.done.toBoolean)
        }
        io.enable #= true
        edge()
        assert(io.done.toBoolean == (i == n) && io.busy.toBoolean == (i != n))
      }
      def verify(): Unit = {
        val got = io.result.toLong
        assert(got == expected, f"${MulDivModel.names(op)} a=$a%08x b=$b%08x expected=$expected%08x actual=$got%08x")
      }
      verify()
      io.enable #= false
      edge()
      assert(io.done.toBoolean)
      verify()
      io.enable #= true
      edge()
      assert(!io.done.toBoolean && !io.busy.toBoolean)
      checks += 1
    }
    for (n <- Seq(1, 8, if (fast) 16 else 32)) {
      start(4, 123, 7)
      cd.waitSampling(n)
      cd.assertReset()
      cd.waitRisingEdge()
      cd.waitFallingEdge()
      assert(!io.busy.toBoolean && !io.done.toBoolean)
      cd.deassertReset()
    }
    val boundary = Seq(0L, 1L, 2L, 3L, 0x7fffffffL, 0x80000000L, 0x80000001L, 0xfffffffeL, 0xffffffffL)
    for (op <- 0 until 8; a <- boundary; b <- boundary) check(op, a, b)
    for (_ <- 1 to 512; op <- 0 until 8)
      check(op, simRandom.nextInt().toLong & 0xffffffffL, simRandom.nextInt().toLong & 0xffffffffL)
    if (fast) {
      for (i <- 0 until 512) {
        val a = simRandom.nextInt().toLong & 0xffffffffL
        val b = simRandom.nextInt().toLong & 0xffffffffL
        for (op <- Seq(4, 6, 5, 7, 4, 5)) check(op, a, b)
        check(4, a, 1L << (i & 31))
        check(7, a, 1L << (i & 31))
      }
    }
    println(s"MulDivSim passed: $checks operations with pauses and reset recovery")
  }
}
