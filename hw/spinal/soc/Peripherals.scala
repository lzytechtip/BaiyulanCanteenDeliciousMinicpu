package soc

import minicpu.DBus
import spinal.core._

// The memory-mapped LED, switch and display registers of README.md, section "地址表". They are the
// same in every memory layout, and only the data bus reaches them:
//
//   0xFFFF_F800  LED register: the low 16 bits drive led[15:0]; reads back those 16 bits
//   0xFFFF_F804  switches: read only, sw[7:0] in the low 8 bits
//   0xFFFF_F808  display register: 32 bits shown as 8 hex digits; reads back
//
// Each register is the aligned word at its address. Stores honour the byte mask, so byte stores
// (sb, sh) work too. `rdata` is what a load at dbus.addr reads from these registers: 0 when the
// address is none of them, so the memory map can let its memories override it.
class Peripherals(dbus: DBus, sw: Bits) extends Area {
  import Peripherals._

  val hitLed = isWord(dbus.addr, ledAddr)
  val hitSw = isWord(dbus.addr, swAddr)
  val hitSeg = isWord(dbus.addr, segAddr)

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

  val rdata = Bits(32 bits)
  rdata := B(0, 32 bits)
  when(hitLed) { rdata := led.resized }
  when(hitSw) { rdata := sw.resized }
  when(hitSeg) { rdata := seg }
}

object Peripherals {
  val ledAddr = 0xfffff800L
  val swAddr = 0xfffff804L
  val segAddr = 0xfffff808L

  // Whether addr is in the aligned word at `base`.
  def isWord(addr: UInt, base: Long): Bool = addr(31 downto 2) === U(base >> 2, 30 bits)
}
