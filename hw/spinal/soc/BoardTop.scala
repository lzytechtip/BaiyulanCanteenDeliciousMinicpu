package soc

import minicpu.Program
import spinal.core._
import spinal.lib._
import spinal.lib.blackbox.xilinx.s7.{BUFG, MMCME2_BASE}
import spinal.lib.com.uart.Uart

// Board top level for the EGo1 (xc7a35tcsg324-1). Pins are in hw/vivado/soc/BoardTop.xdc.
//
//   clk       100 MHz oscillator (pin P17)
//   sw[7:0]   slide switches, bit order of the official EGo1.xdc (sw[0] = pin P5)
//             -> the switch register at 0xFFFF_F804
//   btn[4:0]  the five push buttons, bit order of the official EGo1.xdc (btn[i] = btn_pin[i] = S<i>),
//             high while pressed -> the button register at 0xFFFF_F814. On the board they form a cross:
//                      S4
//                  S3  S2  S0
//                      S1
//   led[15:0] <- the LED register at 0xFFFF_F800
//   8 seven-segment digits <- the display register at 0xFFFF_F808, in hex; the decimal point of the
//             rightmost digit lights once the program has halted
//   uart_rxd, uart_txd  the USB-UART chip, i.e. the PC's serial port: 115200 baud, 8N1
//             <-> the UART registers at 0xFFFF_F80C and 0xFFFF_F810
//   audio_pwm  the audio jack, through the board's low-pass filter: 8-bit samples at 8000 per second
//             as PWM <- the audio registers at 0xFFFF_F818 and 0xFFFF_F81C (see AudioPwm)
//   audio_sd   the audio amplifier's enable: always 1, so the amplifier is on
//   vga_hs, vga_vs, vga_r/g/b[3:0]  the VGA connector: 640 x 480 at 60 Hz, 80 x 30 characters
//             <- the text memory at 0xFFFF_0000 and the scroll register at 0xFFFF_F820 (see VgaText)
//   ps2_clk, ps2_data  a USB keyboard in J4, translated to PS/2 by the board's PIC24
//             -> the keyboard register at 0xFFFF_F824 (see Ps2Port)
//
// Clock: with the single-cycle core one cycle has to fit a whole instruction (fetch, register
// read, ALU, data memory read, register write). That does not fit in the 10 ns of the 100 MHz
// oscillator, so an MMCM makes 25 MHz (40 ns) from it, and the whole SoC, the display scan and the
// switch and button synchronizers run on that one clock: there is no clock domain crossing inside. The
// pipelined cores run on the same 25 MHz for now; whether they fit a faster clock is up to the
// Vivado timing report. 25 MHz is also the pixel clock of the VGA picture: with another SoC clock the
// display would need a clock of its own.
//
// Reset: there is no reset button. FibTop relies on BOOT reset alone (registers start from their
// init values when the FPGA is configured), but here that is not enough: the MMCM needs a while
// after configuration to lock, and until it reports LOCKED its output clock is not guaranteed to
// be clean (the frequency can be off, pulses can be too short), so registers clocked by it could
// pick up garbage. So the SoC is held in reset until the MMCM is locked:
//   - resetCtrl runs on the same 25 MHz clock with BOOT reset. Its two flip-flops start at
//     "reset" when the FPGA is configured and release the reset two cycles after LOCKED goes
//     high, in step with the clock (LOCKED itself is not synchronous to it).
//   - The SoC domain resets from that signal. The core does nothing while its reset is active,
//     so nothing is written to the data memory before the clock is stable.
// If the MMCM ever lost lock, the SoC would go back to reset and restart the program from address 0.
//
// Constructor parameters (the defaults are the board's):
//   program   the program's words, e.g. Program.build("programs/fib") (see Soc)
//   coreKind  the CPU core (see CoreKind in Soc.scala)
//   layout    the memory layout (see MemoryLayout)
//   useMmcm   false only in simulation: Verilator cannot simulate the MMCM, so the SoC then runs
//             directly on `clk`
//   scanBits  display scan speed (see SevenSegment); small in simulation
//   uartDivider  serial port baud rate (see Soc, UartPort); the default is 115200 baud, simulation
//             uses a small value
//   audioDivider  audio sample rate (see Soc, AudioPwm); the default is 8000 samples per second,
//             simulation uses a small value
//   cyclesPerMs  the timer's millisecond in clock cycles (see Soc, MsTimer); small in simulation
case class BoardTop(
    program: Seq[BigInt],
    coreKind: CoreKind = CoreKind.default,
    layout: MemoryLayout = MemoryLayout.default,
    useMmcm: Boolean = true,
    scanBits: Int = 16,
    uartDivider: Int = Soc.uartDivider,
    audioDivider: Int = Soc.audioDivider,
    cyclesPerMs: Int = Soc.cyclesPerMs
) extends Component {
  val io = new Bundle {
    val clk = in Bool ()
    val sw = in Bits (8 bits)
    val btn = in Bits (5 bits)
    val led = out Bits (16 bits)
    // Common cathode: a segment lights when its bit is high. Bit order {dp, g, f, e, d, c, b, a}.
    // seg0 drives the left group of 4 digits, seg1 the right group.
    val seg0, seg1 = out Bits (8 bits)
    // Digit select, high enables. an(0..3): left group K1..K4, an(4..7): right group K1..K4.
    val an = out Bits (8 bits)
    // The USB-UART chip (to the PC): uart_rxd in from the PC, uart_txd out to the PC.
    val uart = master(Uart())
    val audio_pwm = out Bool ()
    val audio_sd = out Bool ()
    val vga = master(VgaPins())
    val ps2 = slave(Ps2Pins())
  }
  noIoPrefix()

  // 100 MHz in -> 25 MHz out. VCO = 100 MHz * 10 = 1000 MHz (allowed: 600..1200 MHz for this
  // speed grade), output = 1000 MHz / 40 = 25 MHz.
  val clocking = new Area {
    val clk = Bool()
    val locked = Bool()
    val mmcm =
      if (useMmcm)
        MMCME2_BASE(
          CLKIN1_PERIOD = 10.0,
          CLKFBOUT_MULT_F = 10.0,
          CLKOUT0_DIVIDE_F = 40.0,
          REF_JITTER1 = 0.010
        )
      else null
    if (useMmcm) {
      BoardTop.integerGenerics(mmcm)
      mmcm.CLKIN1 := io.clk
      mmcm.CLKFBIN := mmcm.CLKFBOUT // internal feedback: no phase relation to the input is needed
      mmcm.RST := False
      mmcm.PWRDWN := False
      clk := BUFG.on(mmcm.CLKOUT0) // onto a global clock network
      locked := mmcm.LOCKED
    } else {
      clk := io.clk
      locked := True
    }
  }

  // Makes the SoC reset: high from configuration until two cycles after the MMCM has locked.
  val resetCtrl = new ClockingArea(ClockDomain(clocking.clk, config = ClockDomainConfig(resetKind = BOOT))) {
    val unlocked = !clocking.locked
    val reset = BufferCC(unlocked, init = True)
  }

  val socCd = ClockDomain(
    clock = clocking.clk,
    reset = resetCtrl.reset,
    frequency = FixedFrequency(BoardTop.socFrequency),
    config = ClockDomainConfig(resetKind = ASYNC, resetActiveLevel = HIGH)
  )

  val system = new ClockingArea(socCd) {
    // The switches and buttons are asynchronous to the clock: two flip-flops before use.
    val sw = BufferCC(io.sw, init = B(0, 8 bits))
    val btn = BufferCC(io.btn, init = B(0, 5 bits))

    val soc = Soc(program, coreKind, layout, uartDivider, audioDivider, cyclesPerMs)
    soc.io.sw := sw
    soc.io.btn := btn
    io.led := soc.io.led
    // rxd is asynchronous too, but UartCtrl synchronizes it itself (see UartPort).
    io.uart <> soc.io.uart
    io.audio_pwm := soc.io.audioPwm
    io.audio_sd := True
    io.vga <> soc.io.vga
    // Asynchronous as well, and synchronized in Ps2Port.
    io.ps2 <> soc.io.ps2

    val display = SevenSegment(scanBits)
    display.io.value := soc.io.seg
    display.io.dots := B(0, 7 bits) ## soc.io.halted
    io.seg0 := display.io.seg0
    io.seg1 := display.io.seg1
    io.an := display.io.an
  }
}

object BoardTop {
  val socFrequency = 25 MHz

  // The blackbox declares every MMCM divider as a Double, so the Verilog would read e.g.
  // DIVCLK_DIVIDE(1.0). These are integer attributes of the Xilinx primitive: pass them as integers.
  def integerGenerics(mmcm: MMCME2_BASE): Unit = {
    val integerNames = Set("DIVCLK_DIVIDE") ++ (1 to 6).map(i => s"CLKOUT${i}_DIVIDE")
    for (i <- mmcm.genericElements.indices) mmcm.genericElements(i) match {
      case (name, d: Double) if integerNames.contains(name) =>
        require(d.isWhole, s"MMCM attribute $name must be a whole number, got $d")
        mmcm.genericElements(i) = (name, d.toInt)
      case _ =>
    }
  }
}

// Generates hw/gen/soc/BoardTop.v with a program, a CPU core and a memory layout:
//   sbt "soc/runMain soc.BoardTopVerilog"                  sw/programs/fib.S, default core and layout
//   sbt "soc/runMain soc.BoardTopVerilog tests/alu"        any other program, here sw/tests/alu.S
//   sbt "soc/runMain soc.BoardTopVerilog single"           another core (single, pipeline, rv32i)
//   sbt "soc/runMain soc.BoardTopVerilog unified"          the unified layout, with sw/unified/fib_table.S
//   sbt "soc/runMain soc.BoardTopVerilog unified/data unified rv32i"   all three
//   sbt "soc/runMain soc.BoardTopVerilog c/hello unified"  a C program, here sw/c/hello.c
// An argument that names a core picks the core, one that names a layout (harvard, unified) picks
// the layout; any other argument names the program. A program must be linked for the layout:
// sw/tests/ and sw/programs/ for harvard, sw/unified/ and sw/c/ for unified.
object BoardTopVerilog extends App {
  val (coreArgs, rest) = args.toSeq.partition(a => CoreKind.byName(a).isDefined)
  val (layoutArgs, programArgs) = rest.partition(MemoryLayout.names.contains)
  require(
    coreArgs.size <= 1 && layoutArgs.size <= 1 && programArgs.size <= 1,
    s"expected at most one program, one core (${CoreKind.all.map(_.name).mkString(", ")}) " +
      s"and one layout (${MemoryLayout.names.mkString(", ")}), got: ${args.mkString(" ")}"
  )
  val coreKind = coreArgs.headOption.flatMap(CoreKind.byName).getOrElse(CoreKind.default)
  val layout = layoutArgs.headOption.flatMap(MemoryLayout.byName).getOrElse(MemoryLayout.default)
  val name = programArgs.headOption.getOrElse(layout.defaultProgram)
  val program = Program.build(name)
  Config.spinal.generateVerilog(BoardTop(program, coreKind, layout))
  println(
    s"BoardTop.v generated with ${Program.source(name).getPath} (${program.size} words), " +
      s"core: ${coreKind.name} (${coreKind.description}), layout: ${layout.name} (${layout.description})"
  )
}
