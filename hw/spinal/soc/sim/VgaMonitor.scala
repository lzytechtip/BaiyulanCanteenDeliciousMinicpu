package soc

import spinal.core._
import spinal.core.sim._

import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

// The monitor's side of the VGA cable in a simulation: it sees only the pins. It finds the picture
// from the sync pulses, as a real monitor does, and checks the timing of every cycle against the
// standard 640 x 480 at 60 Hz mode. The numbers here are written out from the standard and do not
// come from the hardware.
//
//   one line:   96 cycles hsync low, 48 back porch, 640 pixels, 16 front porch      = 800 cycles
//   one frame:  2 lines vsync low, 33 back porch, 480 lines of picture, 10 front porch = 525 lines
//   vsync changes together with the start of an hsync pulse; outside the picture the colours are 0.
class VgaMonitor(pins: VgaPins, cd: ClockDomain) {
  import VgaMonitor._

  // vsync in the last cycle looked at, and when that was.
  private var lastVs = false
  private var lastTime = -1L

  // Waits for the start of the next frame and returns its pixels (0xRGB), row after row from the
  // top left. Returns in the last cycle of the frame: called again at once, it gets the very next frame.
  def frame(what: String): Array[Int] = {
    val picture = new Array[Int](width * height)
    val done = SimMutex()
    done.lock()
    // If time has passed since the last call, a pulse that has begun already does not count.
    var previousVs = lastTime == simTime() && lastVs
    var cycle = -1
    var waited = 0
    var error: Option[String] = None
    // A callback for every clock edge: much faster than a thread that wakes up 420000 times.
    cd.onSamplingWhile {
      val hs = pins.hs.toBoolean
      val vs = pins.vs.toBoolean
      val rgb = pins.r.toInt << 8 | pins.g.toInt << 4 | pins.b.toInt
      if (cycle < 0) {
        if (previousVs && !vs) cycle = 0
        previousVs = vs
        waited += 1
        if (waited > frameCycles + 10) error = Some(s"no vsync pulse began within $waited cycles")
      }
      if (cycle >= 0) {
        val (line, column) = (cycle / lineCycles, cycle % lineCycles)
        val (x, y) = (column - 144, line - 35)
        if (hs != (column >= 96)) error = Some(s"hsync is $hs at cycle $column of line $line")
        if (vs != (line >= 2)) error = Some(s"vsync is $vs at cycle $column of line $line")
        if (x >= 0 && x < width && y >= 0 && y < height) picture(y * width + x) = rgb
        else if (rgb != 0) error = Some(f"colour 0x$rgb%03x outside the picture, at cycle $column of line $line")
        cycle += 1
      }
      val finished = cycle == frameCycles || error.isDefined
      if (finished) {
        lastVs = vs
        lastTime = simTime()
        done.unlock()
      }
      !finished
    }
    done.lock() // until the callback unlocks it
    error.foreach(e => throw new AssertionError(s"$what: $e"))
    picture
  }
}

object VgaMonitor {
  val width = 640
  val height = 480
  private val lineCycles = 800
  private val frameCycles = 525 * lineCycles

  // Compares two pictures; the message names the first wrong pixel and its character cell.
  def compare(actual: Array[Int], expected: Array[Int], what: String): Unit = {
    val i = actual.indices.find(i => actual(i) != expected(i))
    i.foreach { i =>
      val (x, y) = (i % width, i / width)
      val wrong = actual.indices.count(i => actual(i) != expected(i))
      throw new AssertionError(
        f"$what: $wrong pixels are wrong, the first at x=$x y=$y (screen line ${y / 16}, column ${x / 8}): " +
          f"0x${actual(i)}%03x, expected 0x${expected(i)}%03x"
      )
    }
  }

  // Reads the characters off a picture: 30 lines without their trailing spaces. The colours do not
  // matter. A cell of one colour reads as a space, a cell that is no ASCII character as '?'.
  def text(picture: Array[Int]): Seq[String] =
    for (line <- 0 until 30) yield {
      val chars = for (column <- 0 until 80) yield {
        val pixels = for (y <- 0 until 16; x <- 0 until 8) yield picture((line * 16 + y) * width + column * 8 + x)
        val colors = pixels.distinct
        if (colors.size == 1) ' '
        else if (colors.size > 2) '?'
        else colors.flatMap(lit => ascii.get(pixels.map(_ == lit))).headOption.getOrElse('?')
      }
      chars.mkString.reverse.dropWhile(_ == ' ').reverse
    }

  private val ascii: Map[IndexedSeq[Boolean], Char] =
    ('!' to '~').map { c =>
      val pixels = for (y <- 0 until 16; x <- 0 until 8) yield (VgaFont.rows(c * 16 + y) >> (7 - x) & 1) == 1
      pixels -> c
    }.toMap

  // Saves a picture as a PNG file, to look at.
  def save(picture: Array[Int], file: File): Unit = {
    val image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    for (i <- picture.indices) {
      val c = picture(i)
      image.setRGB(i % width, i / width, (c >> 8 & 0xf) * 0x110000 | (c >> 4 & 0xf) * 0x1100 | (c & 0xf) * 0x11)
    }
    file.getAbsoluteFile.getParentFile.mkdirs()
    ImageIO.write(image, "png", file)
  }
}
