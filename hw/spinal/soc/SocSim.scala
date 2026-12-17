package soc

import minicpu.{CoreBus, Program}
import spinal.core._
import spinal.core.sim._

// Runs sw/programs/led_halt.S on the SoC and checks the halt: once the halt word commits,
// `halted` goes high, the core is frozen, and the LED and display registers keep the values
// the program wrote. Needs the real core (with the placeholder core it fails on the timeout).
object SocSim extends App {
  val program = Program.build("programs/led_halt")
  require(program.last == CoreBus.haltWord, "led_halt.S must end with the halt word")
  val haltPc = (program.size - 1) * 4L
  val expectedLed = 0x5555L
  val expectedSeg = 0xffffaaaaL
  val maxCycles = 1000

  Config.sim
    .compile {
      val soc = Soc(program)
      soc.core.io.simPublic()
      soc
    }
    .doSim(seed = 42) { dut =>
      val cd = dut.clockDomain
      val core = dut.core.io
      dut.io.sw #= 0
      cd.forkStimulus(period = 10)
      cd.waitSampling()

      // Run until halted, watching each cycle in its middle.
      var cycles = 0
      var haltCommitted = false
      sleep(1)
      while (!dut.io.halted.toBoolean) {
        assert(
          cycles < maxCycles,
          s"led_halt: not halted after $maxCycles cycles (PC = 0x${core.ibus.pc.toLong.toHexString}): " +
            "the halt word never committed. Is the real core in hw/spinal/minicpu/Core.scala?"
        )
        if (core.commit.valid.toBoolean && core.commit.inst.toLong == CoreBus.haltWord) {
          assert(
            core.commit.pc.toLong == haltPc,
            f"halt word committed at PC 0x${core.commit.pc.toLong}%x, expected 0x$haltPc%x"
          )
          haltCommitted = true
        }
        cd.waitSampling()
        sleep(1)
        cycles += 1
      }
      assert(haltCommitted, "halted went high without the halt word committing")
      println(s"led_halt halted after $cycles cycles")

      def checkOutputs(when: String): Unit = {
        assert(
          dut.io.led.toLong == expectedLed,
          f"$when: LEDs show 0x${dut.io.led.toLong}%04x, expected 0x$expectedLed%04x"
        )
        assert(
          dut.io.seg.toLong == expectedSeg,
          f"$when: display shows 0x${dut.io.seg.toLong}%08x, expected 0x$expectedSeg%08x"
        )
      }
      checkOutputs("at the halt")

      // Frozen: the PC stays, nothing commits, nothing is stored, the outputs keep their values.
      val frozenPc = core.ibus.pc.toLong
      for (i <- 0 until 200) {
        assert(dut.io.halted.toBoolean, s"halted dropped $i cycles after the halt")
        assert(core.ibus.pc.toLong == frozenPc, s"PC moved $i cycles after the halt")
        assert(!core.commit.valid.toBoolean, s"an instruction committed $i cycles after the halt")
        assert(!core.dbus.write.toBoolean, s"a store happened $i cycles after the halt")
        checkOutputs(s"$i cycles after the halt")
        cd.waitSampling()
        sleep(1)
      }

      println("SocSim passed")
    }
}
