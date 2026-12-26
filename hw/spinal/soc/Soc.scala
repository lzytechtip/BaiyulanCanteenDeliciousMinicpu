package soc

import minicpu.{Core, CoreBus, CorePorts, PipelineCore}
import spinal.core._
import spinal.lib._
import spinal.lib.com.uart.Uart

// The system on chip: the CPU core and everything it talks to (MemoryMap), with no board details.
// BoardTop adds the clock, the pins, the switch and button synchronizers and the display scan.
//
// `program` is the program's words, e.g. minicpu.Program.build("programs/fib"). Where they go depends
// on the layout: into the instruction memory at address 0 (harvard), or into the RAM at 0x0001_0000
// (unified, see UnifiedMemoryMap).
// `coreKind` picks the CPU core (see CoreKind below), `layout` the memory layout (see MemoryLayout).
// `uartDivider` sets the baud rate of the serial port (UartPort.clockDivider). Its default gives
// 115200 baud at BoardTop.socFrequency; simulations pass a small value to run faster.
// `audioDivider` sets the audio sample rate (AudioPwm.sampleDivider). Its default gives 8000 samples
// per second at BoardTop.socFrequency; simulations pass a small value (at least 256).
// `cyclesPerMs` is the timer's millisecond in clock cycles; simulations pass a small value here too.
//
// Halt: test programs end with the halt word (CoreBus.haltWord, `.word 0x00100073`). The core
// executes it as a no-op; when it commits, `halted` goes high for good and stalls the core, which
// then keeps its registers, its PC and the memories exactly as they are.
//
// Restart: when a break on the serial line ends (UartPort.lineBreak), the core, the peripheral registers
// and `halted` are reset, so the core starts again at address 0, whatever it was doing. The memories
// keep their contents, and the UART, the audio output, the VGA display, the keyboard port and the timer run on. The
// `restarted` bit of the UART status register then tells the boot code to load a program from the serial
// port (sw/boot/boot.S). It waits for the end of the break so that a serial line that is low all the
// time, with nothing connected, does not keep the program from running.
case class Soc(
    program: Seq[BigInt],
    coreKind: CoreKind = CoreKind.default,
    layout: MemoryLayout = MemoryLayout.default,
    uartDivider: Int = Soc.uartDivider,
    audioDivider: Int = Soc.audioDivider,
    cyclesPerMs: Int = Soc.cyclesPerMs
) extends Component {
  val io = new Bundle {
    val sw = in Bits (8 bits)
    val btn = in Bits (5 bits)
    val led = out Bits (16 bits)
    val seg = out Bits (32 bits)
    val halted = out Bool ()
    val uart = master(Uart())
    val audioPwm = out Bool ()
    val vga = master(VgaPins())
    val ps2 = slave(Ps2Pins())
  }

  val uart = UartPort(uartDivider)
  io.uart <> uart.io.uart

  val restart = new Area {
    val pulse = uart.io.lineBreak.fall(initAt = False)
    val happened = RegInit(False) setWhen (pulse)
    // From a register, because glitches must not get into a reset. Also high during the SoC's reset.
    val reset = RegNext(pulse, init = True)
  }
  // The clock domain of what a restart resets: the same clock, another reset. A synchronous one, so that the
  // registers with the addresses of the block RAM change at clock edges only: an address that changes while
  // the RAM takes it can spoil the contents, even without a store.
  private val programCd = ClockDomain.current.copy(
    reset = restart.reset,
    config = ClockDomain.current.config.copy(resetKind = SYNC)
  )

  val core = programCd(coreKind.build())
  val memoryMap = programCd(layout.build(program))

  core.io.ibus <> memoryMap.io.ibus
  core.io.dbus <> memoryMap.io.dbus
  memoryMap.io.sw := io.sw
  memoryMap.io.btn := io.btn
  io.led := memoryMap.io.led
  io.seg := memoryMap.io.seg

  // The serial port keeps running after the halt, so bytes already handed to it still go out.
  uart.io.tx << memoryMap.io.uartTx
  uart.io.rx >> memoryMap.io.uartRx
  memoryMap.io.restarted := restart.happened

  // So does the audio output: samples already in its FIFO still play.
  val audio = AudioPwm(audioDivider)
  audio.io.samples << memoryMap.io.audio
  memoryMap.io.audioFree := audio.io.free
  io.audioPwm := audio.io.pwm

  // And so does the VGA display: the last screen stays. Its pixel clock is the SoC clock, which must
  // therefore be 25 MHz on the board.
  val vga = VgaText()
  vga.io.write << memoryMap.io.vgaText
  vga.io.scroll := memoryMap.io.vgaScroll
  io.vga <> vga.io.vga

  val keyboard = Ps2Port()
  keyboard.io.ps2 <> io.ps2
  keyboard.io.keys >> memoryMap.io.keys
  memoryMap.io.keyLine := keyboard.io.line

  val timer = MsTimer(cyclesPerMs)
  memoryMap.io.ms := timer.io.ms

  val halted = programCd(RegInit(False))
  when(core.io.commit.valid && core.io.commit.inst === B(CoreBus.haltWord, 32 bits)) {
    halted := True
  }
  io.halted := halted

  // No stall is needed during the reset: the core does nothing while its reset is active
  // (CoreBus.scala), so nothing is written before the board's clock is stable (see BoardTop).
  core.io.stall := halted
}

object Soc {
  // 115200 baud at the board's SoC clock.
  def uartDivider: Int = UartPort.clockDivider(BoardTop.socFrequency)
  // 8000 samples per second at the board's SoC clock.
  def audioDivider: Int = AudioPwm.sampleDivider(BoardTop.socFrequency)
  // The timer's millisecond at the board's SoC clock.
  def cyclesPerMs: Int = MsTimer.cyclesPerMs(BoardTop.socFrequency)
}

// The CPU cores the SoC can be built around. They all have the same ports (minicpu.CoreIo), so
// nothing else in the SoC depends on the choice. `name` is how BoardTopVerilog's argument names it.
//
// The machine-mode core (PipelineCore(extended = true, machine = true)) is not offered: it has an
// interrupt input that nothing in the SoC drives yet.
sealed abstract class CoreKind(val name: String, val description: String) {
  def build(): Component with CorePorts
}

object CoreKind {
  case object SingleCycle extends CoreKind("single", "single-cycle core, 13 instructions") {
    def build() = Core()
  }
  case object Pipeline extends CoreKind("pipeline", "five-stage pipeline, 13 instructions") {
    def build() = PipelineCore()
  }
  case object PipelineRv32i extends CoreKind("rv32i", "five-stage pipeline, the 37 RV32I instructions") {
    def build() = PipelineCore(extended = true)
  }

  val all: Seq[CoreKind] = Seq(SingleCycle, Pipeline, PipelineRv32i)
  val default: CoreKind = PipelineRv32i

  def byName(name: String): Option[CoreKind] = all.find(_.name == name)
}
