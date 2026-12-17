package minicpu

import spinal.core._
import spinal.core.sim._

object MulDivSim extends App {
  Config.sim.compile(MulDiv()).doSim(seed = 42) { dut =>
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
    def edge(): Unit = { cd.waitSampling(); sleep(1) }
    def start(op: Int, a: Long, b: Long): Unit = {
      io.start #= true
      io.enable #= true
      io.funct3 #= op
      io.a #= a
      io.b #= b
      edge()
      assert(io.busy.toBoolean && !io.done.toBoolean)
      io.start #= false
      io.a.randomize()
      io.b.randomize()
      io.funct3.randomize()
    }
    def check(op: Int, a: Long, b: Long): Unit = {
      start(op, a, b)
      val expected = MulDivModel(op, a, b)
      for (i <- 1 to 32) {
        if (simRandom.nextInt(8) == 0) {
          io.enable #= false
          edge()
          assert(io.busy.toBoolean && !io.done.toBoolean)
        }
        io.enable #= true
        edge()
        assert(io.done.toBoolean == (i == 32) && io.busy.toBoolean == (i != 32))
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
    for (n <- Seq(1, 16, 32)) {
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
    println(s"MulDivSim passed: $checks operations with pauses and reset recovery")
  }
}
