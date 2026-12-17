package minicpu

import spinal.core._
import spinal.core.sim._
import scala.collection.mutable.ArrayBuffer

// Hand-computed architectural signatures and exact commit traces for traps.
// GCC encodes all instructions, including CSR immediates and the vector table.
object MachineStateSim extends App {
  def build(name: String, source: String) = Program.build(MachinePrograms.source(name, source.stripMargin))
  val csr = build(
    "csr",
    """
    |addi x1,x0,21
    |csrrw x2,mscratch,x1
    |csrrs x3,mscratch,x0
    |csrrci x4,mscratch,5
    |csrrsi x5,mscratch,3
    |csrrc x6,mscratch,x1
    |csrrwi x7,mscratch,31
    |csrrs x8,mscratch,x0
    |csrrw x9,mscratch,x0
    |csrrsi x10,mscratch,0
    |csrrs x11,minstret,x0
    |sw x1,0(x0)
    |lw x12,0(x0)
    |csrrw x0,mscratch,x12
    |jal x0,skip
    |csrrwi x0,mscratch,9
    |skip: csrrs x13,mscratch,x0
    |csrrc x14,mhartid,x0
    |csrrs x15,cycle,x0
    |csrrs x16,cycle,x0
    |sub x17,x16,x15
    |csrrwi x0,minstreth,5
    |csrrs x18,instreth,x0
    |csrrwi x0,mcycleh,3
    |csrrs x19,cycleh,x0
    |"""
  )
  val exceptions = build(
    "exceptions",
    """
    |addi x1,x0,128
    |csrrw x0,mtvec,x1
    |ecall
    |addi x6,x0,1
    |csrrw x6,mhartid,x1
    |csrrs x7,0x7ff,x0
    |addi x8,x0,2
    |.word 0x00100073
    |.org 128
    |csrrs x10,mcause,x0
    |csrrs x11,mepc,x0
    |csrrs x12,mtval,x0
    |addi x11,x11,4
    |csrrw x0,mepc,x11
    |mret
    |"""
  )
  val interrupt = build(
    "interrupt",
    """
    |addi x1,x0,257
    |csrrw x0,mtvec,x1
    |addi x2,x0,-1
    |csrrw x0,mie,x2
    |addi x3,x0,7
    |csrrsi x0,mstatus,8
    |mul x4,x3,x3
    |sw x4,0(x0)
    |addi x5,x4,1
    |csrrs x6,mstatus,x0
    |.word 0x00100073
    |.org 268
    |jal x0,handler
    |.org 284
    |jal x0,handler
    |.org 300
    |jal x0,handler
    |handler: csrrs x10,mcause,x0
    |csrrs x11,mepc,x0
    |csrrs x12,mstatus,x0
    |addi x13,x13,1
    |mret
    |"""
  )
  Config.sim.compile(CoreHarness(pipeline = true, extended = true, machine = true)).doSim(seed = 42) { dut =>
    val cd = dut.clockDomain
    val pipe = dut.core.asInstanceOf[PipelineCore]
    dut.io.stall #= true
    dut.io.irq #= 0
    cd.forkStimulus(10)
    cd.waitSampling()
    def reg(r: Int): Long = pipe.regFile.getBigInt(r).toLong
    def check(expectations: (Int, Long)*): Unit = expectations.foreach { case (r, v) =>
      assert(reg(r) == v, f"x$r expected $v%08x actual ${reg(r)}%08x")
    }

    def run(words: Seq[BigInt], levels: Int = 0, early: Boolean = false): Vector[Int] = {
      dut.io.stall #= true
      dut.io.irq #= 0
      cd.assertReset()
      cd.waitRisingEdge()
      for (i <- 0 until 1024) dut.imem.setBigInt(i, words.lift(i).getOrElse(BigInt(0)))
      for (i <- 0 until 32) pipe.regFile.setBigInt(i, 0)
      dut.dmem.setBigInt(0, 0)
      cd.waitFallingEdge()
      cd.deassertReset()
      val pcs = ArrayBuffer[Int]()
      val causes = ArrayBuffer[Long]()
      var halted = false
      var steps = 0
      var stores = 0
      var waits = 0
      var acknowledged = false
      while (!halted && steps < 500) {
        val stall = simRandom.nextInt(4) == 0
        dut.io.stall #= stall
        dut.io.irq #= (if (!acknowledged && (early || waits >= 8)) levels else 0)
        cd.waitSampling()
        steps += 1
        if (stall) {
          assert(!dut.io.dbus.write.toBoolean && !dut.io.dbus.read.toBoolean && !dut.io.commit.valid.toBoolean)
        } else {
          if (pipe.holdEx.toBoolean) waits += 1
          if (dut.io.dbus.write.toBoolean) {
            if (levels != 0) assert(acknowledged, "store escaped before interrupt return")
            stores += 1
          }
          val c = dut.io.commit
          if (c.valid.toBoolean) {
            val pc = c.pc.toLong.toInt
            pcs += pc
            if (pc >= 256) acknowledged = true
            if (c.rdWrite.toBoolean && c.rd.toInt == 10) causes += c.rdData.toLong
            halted = c.inst.toLong == CoreBus.haltWord
          }
        }
      }
      assert(halted, s"timeout: $pcs")
      cd.waitFallingEdge()
      if (levels != 0) {
        assert(stores == 1 && dut.dmem.getBigInt(0) == 49 && waits == 33)
      } else if (words == exceptions) {
        assert(causes.toSeq == Seq(11L, 2L, 2L), s"trap causes: $causes")
      }
      pcs.toVector
    }
    run(csr)
    check(
      2 -> 0L,
      3 -> 21L,
      4 -> 21L,
      5 -> 16L,
      6 -> 19L,
      7 -> 2L,
      8 -> 31L,
      9 -> 31L,
      10 -> 0L,
      11 -> 10L,
      13 -> 21L,
      14 -> 0L,
      17 -> 1L,
      18 -> 5L,
      19 -> 3L
    )
    val handler = (128 to 148 by 4).toVector
    val trace = run(exceptions)
    assert(trace == Vector(0, 4) ++ handler ++ Vector(12) ++ handler ++ handler ++ Vector(24, 28), trace)
    check(6 -> 1L, 7 -> 0L, 8 -> 2L, 12 -> exceptions(5).toLong)

    for (early <- Seq(false, true); levels <- 1 to 7) {
      val code = if ((levels & 4) != 0) 11 else if ((levels & 2) != 0) 3 else 7
      val resume = if (early) 24 else 28
      val expected =
        (0 until resume by 4).toVector ++ Vector(256 + 4 * code) ++ (304 to 320 by 4) ++ (resume to 40 by 4)
      val actual = run(interrupt, levels, early)
      assert(actual == expected, s"irq=$levels early=$early expected=$expected actual=$actual")
      check(4 -> 49L, 5 -> 50L, 6 -> 0x1888L, 10 -> (0x80000000L + code), 11 -> resume.toLong, 12 -> 0x1880L, 13 -> 1L)
    }
    println("MachineStateSim passed: six CSR forms, traps, MRET and 14 interrupt scenarios")
  }
}
