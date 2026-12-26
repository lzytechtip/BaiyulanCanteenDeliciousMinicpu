package soc

import spinal.core.sim._

// The keyboard side of a memory map's ports (MemoryMapIo.keys), for the simulations that drive a memory
// map directly: MemoryMapSim and UnifiedMemoryMapSim. They play the Ps2Port: each cycle they choose the byte
// waiting to be read, if any, and check with `check` whether the registers take it.
object KeyStreams {
  def drive(io: MemoryMapIo, key: Option[Int]): Unit = {
    io.keys.valid #= key.isDefined
    io.keys.payload #= key.fold(simRandom.nextInt(256): Int)(b => b) // don't-care when not valid
  }

  // In the middle of a cycle whose bus access is (addr, write).
  def check(io: MemoryMapIo, model: PeripheralsModel, addr: Long, write: Boolean, where: String): Unit = {
    val taken = io.keys.ready.toBoolean
    val expected = model.keyReady(addr, read = !write)
    assert(taken == expected, s"$where: keys.ready = $taken, expected $expected")
  }

  def randomKey(): Option[Int] = if (simRandom.nextBoolean()) Some(simRandom.nextInt(256)) else None

  // Directed cases for the keyboard register. cycle(addr, write, data, mask, key) runs one checked bus
  // cycle (a load when write is false) and returns the read data.
  def directed(cycle: (Long, Boolean, Long, Int, Option[Int]) => Long): Unit = {
    import Peripherals.keyboardAddr
    // Every byte value reads with bit 8 set, 0x00 too; nothing waiting reads 0.
    for (b <- 0 until 256)
      assert(cycle(keyboardAddr, false, 0, 0, Some(b)) == (0x100 | b), f"keyboard with 0x$b%02x waiting")
    assert(cycle(keyboardAddr, false, 0, 0, None) == 0, "keyboard with nothing waiting")
    // Stores do nothing and take nothing (the check in `cycle` sees it).
    for (mask <- 0 until 16) cycle(keyboardAddr, true, 0xffffffffL, mask, Some(0x1c))
    assert(cycle(keyboardAddr, false, 0, 0, Some(0x1c)) == 0x11c, "keyboard after stores to it")
  }
}
