package soc

import spinal.core.sim._

// The UART side of a memory map's ports (MemoryMapIo.uartTx, uartRx), for the simulations that
// drive a memory map directly: MemoryMapSim and UnifiedMemoryMapSim. They play the UartPort: each
// cycle they choose a UartView, and check with `check` what the registers do with it.
object UartStreams {
  // In the middle of a cycle whose bus access is (addr, write, data, mask): checks the byte offered
  // to send and whether the waiting byte is taken, against the model.
  def check(
      io: MemoryMapIo,
      model: PeripheralsModel,
      addr: Long,
      write: Boolean,
      data: Long,
      mask: Int,
      where: String
  ): Unit = {
    val tx = if (io.uartTx.valid.toBoolean) Some(io.uartTx.payload.toInt) else None
    val expectedTx = model.uartTx(addr, write, data, mask)
    assert(tx == expectedTx, s"$where: the UART is offered $tx to send, expected $expectedTx")
    val taken = io.uartRx.ready.toBoolean
    val expectedTaken = model.uartRxReady(addr, read = !write)
    assert(taken == expectedTaken, s"$where: uartRx.ready = $taken, expected $expectedTaken")
  }

  def randomView(): UartView =
    UartView(
      rx = if (simRandom.nextBoolean()) Some(simRandom.nextInt(256)) else None,
      txReady = simRandom.nextBoolean(),
      restarted = simRandom.nextBoolean()
    )

  // Directed cases for the UART registers. cycle(addr, write, data, mask, uart) runs one checked
  // bus cycle (a load when write is false) and returns the read data.
  def directed(cycle: (Long, Boolean, Long, Int, UartView) => Long): Unit = {
    import Peripherals._
    def read(addr: Long, uart: UartView): Long = cycle(addr, false, 0, 0, uart)
    def write(addr: Long, data: Long, mask: Int, uart: UartView): Unit = { cycle(addr, true, data, mask, uart) }

    // Status: every combination of rxValid, txReady and restarted. Reading it takes nothing.
    for (rx <- Seq(None, Some(0x5a)); txReady <- Seq(false, true); restarted <- Seq(false, true)) {
      val uart = UartView(rx, txReady, restarted)
      assert(read(uartStatusAddr, uart) == uart.status, s"UART status with $uart")
    }
    // Data: a load returns the waiting byte (any value, 0 too) and takes it; with nothing waiting
    // it reads 0, whatever the stream's payload.
    for (b <- Seq(0x00, 0x01, 0x41, 0x7f, 0x80, 0xff))
      assert(read(uartDataAddr, UartView(rx = Some(b))) == b, s"UART data with 0x$b%02x waiting")
    assert(read(uartDataAddr, UartView(rx = None)) == 0, "UART data with nothing waiting")
    // Stores to the data register: each of the 16 masks, with and without room to send. Only
    // stores that write byte 0 offer a byte; a store never takes a waiting byte.
    for (mask <- 0 until 16; txReady <- Seq(true, false))
      write(uartDataAddr, 0x123456a5L, mask, UartView(rx = Some(0x42), txReady = txReady))
    // The status register is read only, and a store to it sends nothing.
    write(uartStatusAddr, 0xffffffffL, 0xf, UartView.idle)
    assert(read(uartStatusAddr, UartView.idle) == UartView.idle.status, "UART status after a store to it")
  }
}
