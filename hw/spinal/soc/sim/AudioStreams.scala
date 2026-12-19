package soc

import spinal.core.sim._

// The audio side of a memory map's ports (MemoryMapIo.audio, audioFree), for the simulations that
// drive a memory map directly: MemoryMapSim and UnifiedMemoryMapSim. They play the AudioPwm: each
// cycle they choose how much room the FIFO has, and check with `check` which sample is offered.
object AudioStreams {
  val depth = AudioPwm.defaultFifoDepth

  // In the middle of a cycle whose bus access is (addr, write, data, mask): checks the sample
  // offered to the audio FIFO against the model.
  def check(
      io: MemoryMapIo,
      model: PeripheralsModel,
      addr: Long,
      write: Boolean,
      data: Long,
      mask: Int,
      where: String
  ): Unit = {
    val offered = if (io.audio.valid.toBoolean) Some(io.audio.payload.toInt) else None
    val expected = model.audioSample(addr, write, data, mask)
    assert(offered == expected, s"$where: the audio FIFO is offered $offered, expected $expected")
  }

  // Room in the FIFO: often full or empty, the edge values.
  def randomFree(): Int = simRandom.nextInt(4) match {
    case 0 => 0
    case 1 => depth
    case _ => simRandom.nextInt(depth + 1)
  }

  // Directed cases for the audio registers. cycle(addr, write, data, mask, free) runs one checked
  // bus cycle (a load when write is false) with room for `free` samples, and returns the read data.
  def directed(cycle: (Long, Boolean, Long, Int, Int) => Long): Unit = {
    import Peripherals._
    def read(addr: Long, free: Int): Long = cycle(addr, false, 0, 0, free)
    def write(addr: Long, data: Long, mask: Int, free: Int): Unit = { cycle(addr, true, data, mask, free) }

    // Free: reads the room in the FIFO, from full to empty.
    for (free <- Seq(0, 1, 2, 255, 256, depth - 1, depth))
      assert(read(audioFreeAddr, free) == free, s"audio free with room for $free")
    // Data: each of the 16 masks, full or not. Only stores that write byte 0 offer a sample (the
    // check in `cycle` sees it); the FIFO's room does not change what is offered.
    for (mask <- 0 until 16; free <- Seq(0, depth))
      write(audioDataAddr, 0x123456c3L, mask, free)
    for (s <- Seq(0x00, 0x01, 0x7f, 0x80, 0xff))
      write(audioDataAddr, 0xabcd0000L | s, 0xf, depth)
    // The data register reads 0, and loading it offers nothing.
    assert(read(audioDataAddr, depth) == 0, "audio data does not read 0")
    // The free register is read only, and a store to it offers nothing.
    write(audioFreeAddr, 0xffffffffL, 0xf, 7)
    assert(read(audioFreeAddr, 7) == 7, "audio free after a store to it")
  }
}
