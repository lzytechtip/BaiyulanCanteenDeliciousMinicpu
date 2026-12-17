package soc

import spinal.core._
import spinal.core.sim._

object Config {
  def spinal = SpinalConfig(
    targetDirectory = "hw/gen/soc",
    defaultConfigForClockDomains = ClockDomainConfig(
      resetActiveLevel = HIGH
    ),
    onlyStdLogicVectorAtTopLevelIo = false,
    // Write the initial memory contents (the program in IMEM, the zeros in DMEM) into the Verilog
    // itself instead of separate $readmemb files, so the one .v file is all Vivado needs.
    inlineRom = true
  )

  def sim = SimConfig.withConfig(spinal).withFstWave
}
