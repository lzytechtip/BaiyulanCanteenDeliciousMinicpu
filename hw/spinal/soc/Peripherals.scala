package soc

import minicpu.DBus
import spinal.core._
import spinal.lib._

// The memory-mapped peripheral registers of README.md, section "地址表". They are the same in every
// memory layout, and only the data bus reaches them:
//
//   0xFFFF_F800  LED register: the low 16 bits drive led[15:0]; reads back those 16 bits
//   0xFFFF_F804  switches: read only, sw[7:0] in the low 8 bits
//   0xFFFF_F808  display register: 32 bits shown as 8 hex digits; reads back
//   0xFFFF_F80C  UART data: a store sends its low byte (byte lane 0), a load takes the oldest
//                received byte (low 8 bits). See below.
//   0xFFFF_F810  UART status: read only. Bit 0 rxValid: a received byte is waiting.
//                Bit 1 txReady: the UART can take a byte to send. The other bits read 0.
//   0xFFFF_F814  push buttons: read only, btn[4:0] in the low 5 bits, 1 = pressed. Bit i is button
//                S<i> of the board (see BoardTop). The level as it is now: no debouncing, no latching.
//
// Each register is the aligned word at its address. Stores honour the byte mask, so byte stores
// (sb, sh) work too. `rdata` is what a load at dbus.addr reads from these registers: 0 when the
// address is none of them, so the memory map can let its memories override it.
//
// The UART itself (UartPort, in Soc) is outside the memory map; these registers reach it through
// two byte streams:
//   uartTx  out: a store to the data register with byte 0 enabled offers wdata(7:0). It is sent
//           if txReady; otherwise it is lost. So a program checks txReady first.
//   uartRx  in:  a load (dbus.read) of the data register takes the waiting byte. Reading it when
//           rxValid is 0 gives 0 and takes nothing. Only dbus.read takes a byte: the core raises it
//           exactly once per load instruction (minicpu.DBus), while dbus.addr alone may point here
//           in cycles that are no load at all.
class Peripherals(dbus: DBus, sw: Bits, btn: Bits, uartTx: Stream[Bits], uartRx: Stream[Bits]) extends Area {
  import Peripherals._

  val hitLed = isWord(dbus.addr, ledAddr)
  val hitSw = isWord(dbus.addr, swAddr)
  val hitSeg = isWord(dbus.addr, segAddr)
  val hitUartData = isWord(dbus.addr, uartDataAddr)
  val hitUartStatus = isWord(dbus.addr, uartStatusAddr)
  val hitBtn = isWord(dbus.addr, btnAddr)

  val led = Reg(Bits(16 bits)) init 0
  val seg = Reg(Bits(32 bits)) init 0

  private def store(reg: Bits, hit: Bool): Unit =
    for (i <- 0 until reg.getWidth / 8) {
      when(dbus.write && hit && dbus.wmask(i)) {
        reg(i * 8, 8 bits) := dbus.wdata(i * 8, 8 bits)
      }
    }
  store(led, hitLed)
  store(seg, hitSeg)

  uartTx.valid := dbus.write && hitUartData && dbus.wmask(0)
  uartTx.payload := dbus.wdata(7 downto 0)
  uartRx.ready := dbus.read && hitUartData

  val uartStatus = B(0, 30 bits) ## uartTx.ready ## uartRx.valid

  val rdata = Bits(32 bits)
  rdata := B(0, 32 bits)
  when(hitLed) { rdata := led.resized }
  when(hitSw) { rdata := sw.resized }
  when(hitSeg) { rdata := seg }
  when(hitUartData && uartRx.valid) { rdata := uartRx.payload.resized }
  when(hitUartStatus) { rdata := uartStatus }
  when(hitBtn) { rdata := btn.resized }
}

object Peripherals {
  val ledAddr = 0xfffff800L
  val swAddr = 0xfffff804L
  val segAddr = 0xfffff808L
  val uartDataAddr = 0xfffff80cL
  val uartStatusAddr = 0xfffff810L
  val btnAddr = 0xfffff814L

  // Bits of the UART status register.
  val rxValidBit = 0
  val txReadyBit = 1

  val all: Seq[Long] = Seq(ledAddr, swAddr, segAddr, uartDataAddr, uartStatusAddr, btnAddr)

  // Whether addr is in the aligned word at `base`.
  def isWord(addr: UInt, base: Long): Bool = addr(31 downto 2) === U(base >> 2, 30 bits)
}
