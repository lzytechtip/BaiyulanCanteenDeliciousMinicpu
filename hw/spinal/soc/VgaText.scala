package soc

import spinal.core._
import spinal.lib._

// The pins of the VGA connector: the two sync signals and 4 bits per colour, which resistors on the
// board turn into the three analog voltages.
case class VgaPins() extends Bundle with IMasterSlave {
  val hs, vs = Bool()
  val r, g, b = Bits(4 bits)
  override def asMaster(): Unit = out(hs, vs, r, g, b)
}

// A store to the text memory: the 32-bit word (two character cells) at word index `address`, byte i
// written when mask(i) is set.
case class VgaTextWrite() extends Bundle {
  val address = UInt(log2Up(VgaText.textWords) bits)
  val data = Bits(32 bits)
  val mask = Bits(4 bits)
}

// VGA text display: 80 x 30 characters of 8 x 16 pixels on a 640 x 480 picture, about 60 times per
// second. It runs on the pixel clock, one pixel per cycle. The standard asks for 25.175 MHz; the
// SoC's 25 MHz is 0.7 % slow (59.5 Hz), which monitors accept.
//
//   write   in: stores into the text memory, one per cycle, taken always
//   scroll  in: which row of the text memory is shown at the top of the screen
//   vga     out: the pins, all of them registers
//
// Text memory: 32 rows of 128 cells, 16 bits per cell. Cell (row, column) is at byte offset
// row * 256 + column * 2, so a program needs no multiplication by 80. Only columns 0 to 79 are ever
// shown, and 30 of the 32 rows: screen line i shows row (scroll + i) mod 32. So scrolling by one
// line is one change of `scroll`; nothing has to be copied. A cell is laid out as on the IBM PC:
//
//   bits  7:0   character (VgaFont, code page 437)
//   bits 11:8   colour of the character's own pixels (VgaText.palette)
//   bits 15:12  colour of the background
//
// The memory starts all zero: black on black, an empty screen. `scroll` is read once per frame,
// during the vertical blanking, so a picture never mixes two scroll positions.
//
// Text memory and font are block RAM, which answers one cycle after it gets the address. So a pixel
// goes through three stages, each one cycle long, and the sync signals are delayed to match:
//
//   stage 0  the counters say where on the screen we are  -> address of the cell
//   stage 1  the cell is there                            -> address of the glyph row in the font
//   stage 2  the 8 pixels of the glyph row are there      -> pick one, look up its colour
//   then     the output registers
//
// Because of that latency the core cannot load from the text memory: its loads must be answered in
// the same cycle (minicpu.DBus). The text memory is write only.
case class VgaText() extends Component {
  import VgaText._

  val io = new Bundle {
    val write = slave(Flow(VgaTextWrite()))
    val scroll = in UInt (rowBits bits)
    val vga = master(VgaPins())
  }

  val textRam = Mem(Bits(32 bits), textWords) init Seq.fill(textWords)(B(0, 32 bits))
  textRam.addAttribute("ram_style", "block")
  textRam.write(
    address = io.write.address,
    data = io.write.data,
    enable = io.write.valid,
    mask = io.write.mask
  )

  val font = Mem(Bits(8 bits), VgaFont.rows.size) init VgaFont.rows.map(r => B(r, 8 bits))
  font.addAttribute("rom_style", "block")

  // Stage 0. Both counters start with the sync pulse, then back porch, picture, front porch.
  val stage0 = new Area {
    val h = Counter(horizontal.total)
    val v = Counter(vertical.total)
    h.increment()
    when(h.willOverflow) { v.increment() }

    val hSync = h.value < horizontal.sync
    val vSync = v.value < vertical.sync
    val active = horizontal.isActive(h.value) && vertical.isActive(v.value)

    // Position in the picture; only meaningful while `active`.
    val x = h.value - horizontal.start
    val y = v.value - vertical.start

    val top = RegNextWhen(io.scroll, h.value === 0 && v.value === 0) init 0
    val row = top + y(8 downto 4) // wraps at 32
    val column = x(9 downto 3)
    val word = textRam.readSync(row @@ column(6 downto 1)) // the answer belongs to stage 1
  }

  val stage1 = new Area {
    val oddColumn = RegNext(stage0.column(0))
    val cell = oddColumn ? stage0.word(31 downto 16) | stage0.word(15 downto 0)
    val line = RegNext(stage0.y(3 downto 0))
    val glyphRow = font.readSync(cell(7 downto 0).asUInt @@ line) // the answer belongs to stage 2
  }

  val stage2 = new Area {
    val foreground = RegNext(stage1.cell(11 downto 8))
    val background = RegNext(stage1.cell(15 downto 12))
    val pixel = Delay(stage0.x(2 downto 0), 2)
    val lit = stage1.glyphRow(7 - pixel) // the leftmost pixel is the most significant bit
    val rgb = Vec(palette.map(c => B(c, 12 bits)))((lit ? foreground | background).asUInt)
  }

  // Outside the picture the colours must be black: monitors take the black level from there.
  val active = Delay(stage0.active, 2, init = False)
  val rgb = RegNext(active ? stage2.rgb | B(0, 12 bits)) init 0
  io.vga.r := rgb(11 downto 8)
  io.vga.g := rgb(7 downto 4)
  io.vga.b := rgb(3 downto 0)
  // Both sync pulses are low in this video mode.
  io.vga.hs := !Delay(stage0.hSync, 3, init = False)
  io.vga.vs := !Delay(stage0.vSync, 3, init = False)
}

object VgaText {
  val columns = 80
  val rows = 30
  // The text memory, larger than the screen in both directions.
  val memoryColumns = 128
  val memoryRows = 32
  val rowBits = log2Up(memoryRows)
  val textBytes = memoryRows * memoryColumns * 2
  val textWords = textBytes / 4

  // One direction of the video timing, in pixels (horizontal) or lines (vertical).
  case class Timing(sync: Int, back: Int, active: Int, front: Int) {
    val start = sync + back // where the picture starts
    val total = start + active + front
    def isActive(counter: UInt): Bool = counter >= start && counter < start + active
  }
  // The standard 640 x 480 at 60 Hz: 800 cycles per line, 525 lines per frame.
  val horizontal = Timing(sync = 96, back = 48, active = 640, front = 16)
  val vertical = Timing(sync = 2, back = 33, active = 480, front = 10)

  // The 16 colours of the IBM PC's text mode as 0xRGB.
  val palette: Seq[Int] = Seq(
    0x000, // 0 black
    0x00a, // 1 blue
    0x0a0, // 2 green
    0x0aa, // 3 cyan
    0xa00, // 4 red
    0xa0a, // 5 magenta
    0xa50, // 6 brown
    0xaaa, // 7 light gray
    0x555, // 8 dark gray
    0x55f, // 9 light blue
    0x5f5, // 10 light green
    0x5ff, // 11 light cyan
    0xf55, // 12 light red
    0xf5f, // 13 light magenta
    0xff5, // 14 yellow
    0xfff // 15 white
  )
}
