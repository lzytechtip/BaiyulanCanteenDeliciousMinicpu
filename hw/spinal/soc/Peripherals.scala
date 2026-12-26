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
//                Bit 1 txReady: the UART can take a byte to send.
//                Bit 2 restarted: a break on the serial line has restarted the program since the
//                board was configured (see Soc). The other bits read 0.
//   0xFFFF_F814  push buttons: read only, btn[4:0] in the low 5 bits, 1 = pressed. Bit i is button
//                S<i> of the board (see BoardTop). The level as it is now: no debouncing, no latching.
//   0xFFFF_F818  audio data: a store puts its low byte (byte lane 0) into the audio FIFO as one
//                sample (unsigned, 0x80 = silence); see AudioPwm. Reads 0.
//   0xFFFF_F81C  audio free: read only, how many more samples the audio FIFO can take (0 = full).
//   0xFFFF_F820  VGA scroll: the low 5 bits are the row of the VGA text memory shown at the top of
//                the screen; reads back those 5 bits. See VgaText.
//   0xFFFF_F824  keyboard: read only. A load takes the oldest byte received from the keyboard: the byte
//                in the low 8 bits, bit 8 = 1. Reads 0 when there is none. See Ps2Port.
//   0xFFFF_F828  keyboard line: read only, for finding faults. Bits 15 to 0 count the clock pulses from the
//                keyboard, bits 26 to 16 are the last 11 bits it sent, dropped frames too. See Ps2Port.
//   0xFFFF_F82C  timer: read only, milliseconds since the board was configured. See MsTimer.
//
// and one memory, 8 KB:
//
//   0xFFFF_0000-0xFFFF_1FFF  VGA text memory: write only, reads 0. 32 rows of 128 cells, 2 bytes per
//                cell: cell (row, column) is at 0xFFFF_0000 + row * 256 + column * 2. See VgaText.
//
// Each register is the aligned word at its address. Stores honour the byte mask, so byte stores
// (sb, sh) work too. `rdata` is what a load at dbus.addr reads from these registers: 0 when the
// address is none of them, so the memory map can let its memories override it.
//
// The UART, the audio output, the VGA display and the keyboard port (UartPort, AudioPwm, VgaText and
// Ps2Port, in Soc) are outside the memory map. The registers reach the UART through two byte streams:
//   uartTx  out: a store to the data register with byte 0 enabled offers wdata(7:0). It is sent
//           if txReady; otherwise it is lost. So a program checks txReady first.
//   uartRx  in:  a load (dbus.read) of the data register takes the waiting byte. Reading it when
//           rxValid is 0 gives 0 and takes nothing. Only dbus.read takes a byte: the core raises it
//           exactly once per load instruction (minicpu.DBus), while dbus.addr alone may point here
//           in cycles that are no load at all.
// and the audio output through one stream and a count:
//   audio      out: a store to the audio data register with byte 0 enabled offers wdata(7:0). It is
//              taken if the FIFO has room; otherwise it is lost. So a program checks audioFree first.
//   audioFree  in:  read through the audio free register.
// and the VGA display through the write port of its text memory and the scroll register:
//   vgaText    out: a store to the text memory, with its byte mask. Always taken.
// and the keyboard port through one byte stream:
//   keys       in:  a load (dbus.read) of the keyboard register takes the waiting byte, as with uartRx.
class Peripherals(
    dbus: DBus,
    sw: Bits,
    btn: Bits,
    uartTx: Stream[Bits],
    uartRx: Stream[Bits],
    restarted: Bool,
    audio: Stream[Bits],
    audioFree: UInt,
    vgaText: Flow[VgaTextWrite],
    keys: Stream[Bits],
    keyLine: Bits,
    ms: UInt
) extends Area {
  import Peripherals._

  val hitLed = isWord(dbus.addr, ledAddr)
  val hitSw = isWord(dbus.addr, swAddr)
  val hitSeg = isWord(dbus.addr, segAddr)
  val hitUartData = isWord(dbus.addr, uartDataAddr)
  val hitUartStatus = isWord(dbus.addr, uartStatusAddr)
  val hitBtn = isWord(dbus.addr, btnAddr)
  val hitAudioData = isWord(dbus.addr, audioDataAddr)
  val hitAudioFree = isWord(dbus.addr, audioFreeAddr)
  val hitVgaScroll = isWord(dbus.addr, vgaScrollAddr)
  val hitKeyboard = isWord(dbus.addr, keyboardAddr)
  val hitKeyLine = isWord(dbus.addr, keyLineAddr)
  val hitTimer = isWord(dbus.addr, timerAddr)
  private val vgaTextBits = log2Up(VgaText.textBytes)
  val hitVgaText = dbus.addr(31 downto vgaTextBits) === U(vgaTextBase >> vgaTextBits, (32 - vgaTextBits) bits)

  val led = Reg(Bits(16 bits)) init 0
  val seg = Reg(Bits(32 bits)) init 0
  val vgaScroll = Reg(UInt(VgaText.rowBits bits)) init 0

  private def store(reg: Bits, hit: Bool): Unit =
    for (i <- 0 until reg.getWidth / 8) {
      when(dbus.write && hit && dbus.wmask(i)) {
        reg(i * 8, 8 bits) := dbus.wdata(i * 8, 8 bits)
      }
    }
  store(led, hitLed)
  store(seg, hitSeg)
  when(dbus.write && hitVgaScroll && dbus.wmask(0)) {
    vgaScroll := dbus.wdata(vgaScroll.bitsRange).asUInt
  }

  uartTx.valid := dbus.write && hitUartData && dbus.wmask(0)
  uartTx.payload := dbus.wdata(7 downto 0)
  uartRx.ready := dbus.read && hitUartData

  audio.valid := dbus.write && hitAudioData && dbus.wmask(0)
  audio.payload := dbus.wdata(7 downto 0)

  vgaText.valid := dbus.write && hitVgaText
  vgaText.address := dbus.addr(vgaTextBits - 1 downto 2)
  vgaText.data := dbus.wdata
  vgaText.mask := dbus.wmask

  keys.ready := dbus.read && hitKeyboard

  val uartStatus = B(0, 29 bits) ## restarted ## uartTx.ready ## uartRx.valid

  val rdata = Bits(32 bits)
  rdata := B(0, 32 bits)
  when(hitLed) { rdata := led.resized }
  when(hitSw) { rdata := sw.resized }
  when(hitSeg) { rdata := seg }
  when(hitUartData && uartRx.valid) { rdata := uartRx.payload.resized }
  when(hitUartStatus) { rdata := uartStatus }
  when(hitBtn) { rdata := btn.resized }
  when(hitAudioFree) { rdata := audioFree.asBits.resized }
  when(hitVgaScroll) { rdata := vgaScroll.asBits.resized }
  when(hitKeyboard && keys.valid) { rdata := (True ## keys.payload).resized } // True is bit keyValidBit
  when(hitKeyLine) { rdata := keyLine }
  when(hitTimer) { rdata := ms.asBits }
}

object Peripherals {
  val ledAddr = 0xfffff800L
  val swAddr = 0xfffff804L
  val segAddr = 0xfffff808L
  val uartDataAddr = 0xfffff80cL
  val uartStatusAddr = 0xfffff810L
  val btnAddr = 0xfffff814L
  val audioDataAddr = 0xfffff818L
  val audioFreeAddr = 0xfffff81cL
  val vgaScrollAddr = 0xfffff820L
  val keyboardAddr = 0xfffff824L
  val keyLineAddr = 0xfffff828L
  val timerAddr = 0xfffff82cL

  // The VGA text memory, VgaText.textBytes long.
  val vgaTextBase = 0xffff0000L

  // Bits of the UART status register.
  val rxValidBit = 0
  val txReadyBit = 1
  val restartedBit = 2
  // Bit of the keyboard register: the low 8 bits hold a received byte.
  val keyValidBit = 8

  // The registers (without the text memory).
  val all: Seq[Long] = Seq(
    ledAddr,
    swAddr,
    segAddr,
    uartDataAddr,
    uartStatusAddr,
    btnAddr,
    audioDataAddr,
    audioFreeAddr,
    vgaScrollAddr,
    keyboardAddr,
    keyLineAddr,
    timerAddr
  )

  // Whether addr is in the aligned word at `base`.
  def isWord(addr: UInt, base: Long): Bool = addr(31 downto 2) === U(base >> 2, 30 bits)
}
