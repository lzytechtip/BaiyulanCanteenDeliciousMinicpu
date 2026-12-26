package soc

import spinal.core._
import spinal.core.sim._

// Checks VgaText from its pins. VgaMonitor finds the picture from the sync pulses and checks their
// timing in every cycle; every pixel of the picture is then compared with VgaTextModel.
//
//   1. After the reset the text memory is empty: a black picture.
//   2. One 'A' in the top left cell, white on blue, against a drawing of it in this file: the
//      pixels' order, the font and the position are right, independently of the model.
//   3. Every character, every foreground and background colour, and random cells in the rest of the
//      memory, also in the columns and rows that must not show; byte masks.
//   4. Consecutive frames with different scroll positions, also those where the screen wraps from
//      row 31 to row 0. `scroll` changes in the middle of each picture; that must not show before
//      the next one.
object VgaTextSim extends App {
  import VgaText._

  Config.sim.compile(VgaText()).doSim(seed = 42) { dut =>
    val cd = dut.clockDomain
    val model = new VgaTextModel
    val monitor = new VgaMonitor(dut.io.vga, cd)
    dut.io.write.valid #= false
    dut.io.scroll #= 0
    cd.forkStimulus(period = 10)
    cd.waitSampling()

    def write(word: Int, data: Long, mask: Int = 0xf): Unit = {
      dut.io.write.valid #= true
      dut.io.write.address #= word
      dut.io.write.data #= data
      dut.io.write.mask #= mask
      cd.waitSampling()
      dut.io.write.valid #= false
      dut.io.write.data.randomize()
      model.write(word, data, mask)
    }
    def check(scroll: Int, what: String): Array[Int] = {
      val picture = monitor.frame(what)
      VgaMonitor.compare(picture, model.picture(scroll), what)
      println(s"VgaTextSim: $what: timing and all pixels right")
      picture
    }

    // 1.
    assert(check(0, "empty memory").forall(_ == 0), "the empty screen is not black")

    // 2. Colours 0x1F: background 1 (blue), foreground 15 (white).
    val letterA = Seq(
      "........",
      "........",
      "...#....",
      "..###...",
      ".##.##..",
      "##...##.",
      "##...##.",
      "#######.", //
      "##...##.",
      "##...##.",
      "##...##.",
      "##...##.",
      "........",
      "........",
      "........",
      "........"
    )
    write(0, 0x1f41, mask = 0x3)
    val picture = check(0, "one A")
    for (y <- 0 until 16; x <- 0 until 8)
      assert(
        picture(y * 640 + x) == (if (letterA(y)(x) == '#') 0xfff else 0x00a),
        f"the A is wrong at x=$x y=$y: 0x${picture(y * 640 + x)}%03x"
      )

    // 3. Random cells everywhere, then on screen rows 0 to 3 all 256 characters, and on rows 4 to 7
    //    all 256 pairs of colours; each written as one half of a word, the other half left alone.
    for (word <- 0 until textWords) write(word, simRandom.nextLong() & 0xffffffffL)
    def writeCell(row: Int, column: Int, cell: Int): Unit = {
      val shift = 16 * (column % 2)
      write(
        (row * 256 + column * 2) / 4,
        cell.toLong << shift | 0x5a5aL << (16 - shift),
        mask = 0x3 << (2 * (column % 2))
      )
    }
    for (i <- 0 until 256) {
      writeCell(i / 64, i % 64, 0x0f00 | i)
      writeCell(4 + i / 64, i % 64, i << 8 | '#')
    }
    for (_ <- 0 until 2000)
      write(simRandom.nextInt(textWords), simRandom.nextLong() & 0xffffffffL, simRandom.nextInt(16))
    check(0, "all characters and colours, random cells")

    // 4.
    val scrolls = Seq(0, 1, 2, 3, 17, 31, 0)
    for ((scroll, next) <- scrolls.zip(scrolls.tail)) {
      fork {
        cd.waitSampling(200000) // a frame has 420000 cycles
        dut.io.scroll #= next
      }
      check(scroll, s"scroll $scroll, changing to $next in the middle of the picture")
    }

    println("VgaTextSim passed")
  }
}
