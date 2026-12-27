package minicpu

import spinal.core.sim._
import scala.language.reflectiveCalls
import scala.collection.mutable.ArrayBuffer

// Overwrite the instruction already in ID or IF, then fall through.
// There is no jump that could conceal a broken FENCE.I implementation.
object FenceSim extends App {
  val images = for (gap <- 0 to 1) yield {
    val dest = 12 + 4 * gap
    val pad = if (gap == 0) "" else "addi x11,x0,1"
    Program.build(
      MachinePrograms.source(
        s"patch_$gap",
        s"""
      |.option arch, +zifencei
      |lw x1,32(x0)
      |sw x1,$dest(x0)
      |fence.i
      |$pad
      |sw x0,0(x0)
      |.word 0x00100073
      |.org 32
      |addi x10,x0,42
      |""".stripMargin
      )
    )
  }
  Config.sim.compile(CoreHarness(pipeline = true, extended = true, fast = true, unified = true)).doSim(seed = 42) {
    dut =>
      val cd = dut.clockDomain
      dut.io.stall #= true
      cd.forkStimulus(10)
      cd.waitSampling()
      for ((words, gap) <- images.zipWithIndex; trial <- 0 until 32) {
        cd.assertReset()
        cd.waitRisingEdge()
        words.indices.foreach(i => dut.imem.setBigInt(i, words(i)))
        dut.core.regFile.setBigInt(10, 0)
        cd.waitFallingEdge()
        cd.deassertReset()
        val pcs = ArrayBuffer[Int]()
        var stores = 0
        var halt = false
        var cycles = 0
        while (!halt && cycles < 100) {
          dut.io.stall #= (trial != 0 && simRandom.nextBoolean())
          cd.waitSampling()
          cycles += 1
          if (dut.io.dbus.write.toBoolean) {
            assert(dut.io.dbus.addr.toLong == 12 + gap * 4 && dut.io.dbus.wdata.toBigInt == words(8))
            stores += 1
          }
          val c = dut.io.commit
          if (c.valid.toBoolean) {
            pcs += c.pc.toLong.toInt
            if (pcs.last == 12 + gap * 4) assert(c.inst.toBigInt == words(8))
            halt = c.inst.toLong == CoreBus.haltWord
          }
        }
        cd.waitFallingEdge()
        assert(halt && stores == 1 && pcs.toSeq == (0 to 16 + gap * 4 by 4), s"trace=$pcs stores=$stores")
        assert(dut.core.regFile.getBigInt(10) == 42)
      }
      println("FenceSim passed: 64 fall-through patches in shared memory")
  }
}
