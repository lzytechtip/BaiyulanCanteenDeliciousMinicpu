package soc

import minicpu.Program
import spinal.core._
import spinal.core.sim._

import java.io.File
import scala.collection.mutable

// Runs programs on the whole board top level and watches only the pins, like a person at the
// board: set the switches, then read the LEDs and decode the seven-segment scan.
//   1. sw/programs/fib.S: for several switch settings n, the LEDs show n and the display fib(n).
//   2. sw/programs/led_halt.S: after the halt the display keeps FFFFAAAA with the rightmost
//      decimal point lit (the halt indicator), and the LEDs keep 0x5555.
//   3. sw/programs/echo.S: the PC sends every byte value 0..255 back to back on uart_rxd; each
//      comes back on uart_txd in order, the LEDs show the last byte and the display the count.
//   4. sw/programs/buttons.S: for every combination of held buttons, the LEDs and the display show it.
//   5. sw/programs/tone.S: the audio pin plays the sawtooth for the step on the switches. The length
//      of each high pulse on audio_pwm is the level being played, so the pulses show the samples.
//   6. sw/programs/play.S: a simulated PC answers each request byte on uart_txd with that many
//      samples of a "song" on uart_rxd; the audio pin must play the whole song in order, so no
//      sample was lost to a full FIFO. On the rv32i core also with a PC that ignores the first
//      requests (not listening yet): the board must time out and ask again.
// All run once for every core the SoC can be built with (CoreKind.all), in the harvard layout.
//   7. sw/unified/fib_table.S in the unified layout, on the rv32i core: the boot ROM jumps to the
//      program in RAM, which looks fib(n) up in a .rodata table; the pins must show the same as in 1.
//   8. sw/c/vga.c in the unified layout, on the rv32i core: VgaMonitor reads the screen off the VGA
//      pins. First the colour bars and the character table, then what the PC types over the serial
//      port, until the screen has scrolled. The pictures are saved as vga*.png in
//      simWorkspace/BoardTop/ (simWorkspace/parts_vga/BoardTop/ when only that part runs).
//   9. sw/c/keyboard.c, likewise: a simulated keyboard types on the PS/2 pins every character, then the
//      modifier keys and the keys without a character; the screen must show them. Saved as keyboard.png.
//  10. sw/c/shell.c, likewise: types commands, right and wrong ones; checks the answers on the screen, the
//      LEDs and the display. 10b edits lines and uses the history, 10c tries the colours, clear
//      and help; 10d uptime, sleep and beep against the clock and the audio pin; 10e snake,
//      steered to the food by what the screen shows; 10f tetris, every pixel compared with TetrisModel while
//      pieces are placed until rows are full, 10g its times, keys that are held, and the end of a game; 10h
//      the music player, with a simulated PC (MusicPc) that starts late and damages some blocks: every sample
//      must still come out of the audio pin, and the bars on the screen show the pitch; 10i its keys. Saved as
//      shell*.png, snake*.png, tetris*.png and music*.png.
//  11. The bootloader, with the shell as the program in the bitstream: the PC sends a break and loads
//      sw/c/hello.c (which halts), then sw/unified/fib_table.S, then the shell again, which must work as after
//      power-up. The protocol itself, with everything that can go wrong, is checked in BootSim.
//
// Arguments pick parts, so that they can run at the same time in several processes: a core's name for
// 1 to 6 on that core (6b goes with rv32i), "fib_table", "vga", "keyboard", "shell", "shell_edit", "shell_color",
// "shell_time", "snake", "tetris", "tetris_time", "music" and "music_keys" (10, 10b to 10i) for 7 to 10, "boot"
// for 11. No arguments: everything.
//
// The MMCM cannot be simulated, so the SoC runs directly on clk (useMmcm = false); the reset
// that waits for the MMCM is still there and releases two cycles after start.
object BoardTopSim extends App {
  val partNames =
    CoreKind.all
      .map(_.name) ++ Seq(
      "fib_table",
      "vga",
      "keyboard",
      "shell",
      "shell_edit",
      "shell_color",
      "shell_time",
      "snake",
      "tetris",
      "tetris_time",
      "music",
      "music_keys",
      "boot"
    )
  val parts = if (args.isEmpty) partNames else args.toSeq
  for (p <- parts) require(partNames.contains(p), s"unknown part $p, expected some of: ${partNames.mkString(", ")}")
  // Processes that run at the same time must not share a workspace: SpinalHDL puts the generated
  // Verilog in its tmp/ folder under names that repeat from process to process.
  val workspace = if (args.isEmpty) "simWorkspace" else ("simWorkspace/parts" +: args.toSeq).mkString("_")

  val scanBits = 6
  val scanCycles = (1 << scanBits) + 4 // one full display scan, plus the output registers
  val maxCycles = 100000 // per check; fib(255) needs about 1300
  // A fast serial line: 24 cycles per bit instead of the board's 216. The echo program has to keep
  // up with it, which is harder than at the real speed.
  val uartDivider = 2
  val period = 10
  val bitTime = UartPort.cyclesPerBit(uartDivider).toLong * period
  // Two PWM periods per audio sample instead of the board's 12.2.
  val audioDivider = 2 * AudioPwm.pwmPeriod
  // The timer's millisecond is 1000 cycles instead of 25000.
  val cyclesPerMs = 1000

  // fib(n) mod 2^32
  val fib: IndexedSeq[Long] = {
    val a = Array.fill(256)(0L)
    a(1) = 1
    for (k <- 2 until 256) a(k) = (a(k - 1) + a(k - 2)) & 0xffffffffL
    a.toIndexedSeq
  }
  assert(fib(47) == 0xb11924e1L)

  def compile(
      program: String,
      kind: CoreKind,
      layout: MemoryLayout = MemoryLayout.default,
      cyclesPerMs: Int = cyclesPerMs,
      uartDivider: Int = uartDivider,
      audioDivider: Int = audioDivider
  ) =
    Config.sim
      .workspacePath(workspace)
      .compile(
        BoardTop(
          Program.build(program),
          kind,
          layout,
          useMmcm = false,
          scanBits = scanBits,
          uartDivider = uartDivider,
          audioDivider = audioDivider,
          cyclesPerMs = cyclesPerMs
        )
      )

  // What a person sees on the board: (LEDs, display value, decimal points with bit 0 = rightmost).
  case class Seen(leds: Long, value: Long, dots: Int) {
    override def toString = f"LEDs 0x$leds%04x, display $value%08x, dots 0x$dots%02x"
  }

  // Watches one full scan of the display.
  def look(dut: BoardTop, cd: ClockDomain): Seen = {
    val decode: Map[Int, Int] = SevenSegment.patterns.zipWithIndex.toMap
    val digit = Array.fill[Option[Int]](8)(None)
    val dot = Array.fill(8)(false)
    for (_ <- 0 until scanCycles) {
      cd.waitSampling()
      val an = dut.io.an.toInt
      if (an != 0) {
        val left = an & 0xf
        assert(left == (an >> 4), f"an=0x$an%02x: both groups must select the same digit")
        assert(Integer.bitCount(left) == 1, f"an=0x$an%02x: more than one digit selected")
        val pos = Integer.numberOfTrailingZeros(left)
        for ((seg, group) <- Seq((dut.io.seg0.toInt, 0), (dut.io.seg1.toInt, 1))) {
          val d = decode.getOrElse(seg & 0x7f, sys.error(f"seg=0x$seg%02x is not a hex digit"))
          digit(group * 4 + pos) = Some(d)
          dot(group * 4 + pos) = (seg & 0x80) != 0
        }
      }
    }
    assert(digit.forall(_.isDefined), "not every digit was shown during one scan")
    Seen(
      leds = dut.io.led.toLong,
      value = digit.map(_.get).foldLeft(0L)((acc, d) => acc * 16 + d),
      dots = dot.foldLeft(0)((acc, b) => acc * 2 + (if (b) 1 else 0))
    )
  }

  // Looks at the board until it shows `expected`, then checks that it stays that way.
  // Returns the number of cycles it took.
  def waitFor(dut: BoardTop, cd: ClockDomain, expected: Seen, what: String): Int = {
    var seen = look(dut, cd)
    var waited = scanCycles
    while (seen != expected) {
      assert(waited < maxCycles, s"$what: after $waited cycles the board shows $seen, expected $expected")
      seen = look(dut, cd)
      waited += scanCycles
    }
    for (_ <- 0 until 3) {
      val again = look(dut, cd)
      assert(again == expected, s"$what: changed from $expected to $again")
    }
    waited
  }

  // Sets the switches to several n and checks that the board shows n on the LEDs and fib(n) on the
  // display. 0 comes late: right after reset the board already shows 0, which proves nothing.
  def checkFib(dut: BoardTop, what: String): Unit = {
    val cd = ClockDomain(dut.io.clk)
    dut.io.sw #= 0
    dut.io.btn #= 0
    dut.io.uart.rxd #= true
    Ps2Keyboard.idle(dut.io.ps2)
    cd.forkStimulus(period = period)
    for (n <- Seq(1, 2, 10, 20, 47, 255, 0, 3)) {
      dut.io.sw #= n
      // The fib programs never halt, so the halt dot stays off.
      val cycles = waitFor(dut, cd, Seen(leds = n, value = fib(n), dots = 0), s"$what, sw=$n")
      println(f"$what, sw=$n%3d: LEDs $n%3d, display ${fib(n)}%08x within $cycles cycles")
    }
  }

  // Lengths of the high pulses on the audio pin, with repeats of one level folded together: the
  // levels played, in order (a level of 0 makes no pulse). Watches until `count` levels are seen
  // or `maxCycles` have passed.
  def audioLevels(dut: BoardTop, cd: ClockDomain, count: Int, maxCycles: Long): Seq[Int] = {
    val levels = mutable.ArrayBuffer[Int]()
    var high = 0
    var cycles = 0L
    while (levels.size < count && cycles < maxCycles) {
      cd.waitSampling()
      cycles += 1
      if (dut.io.audio_pwm.toBoolean) high += 1
      else if (high > 0) {
        if (levels.lastOption != Some(high)) levels += high
        high = 0
      }
    }
    levels.toSeq
  }

  // play.S with a PC that answers every request but the first `ignore` ones.
  def checkPlay(dut: BoardTop, ignore: Int, what: String): Unit = {
    val cd = ClockDomain(dut.io.clk)
    dut.io.sw #= 0
    dut.io.btn #= 0
    dut.io.uart.rxd #= true
    Ps2Keyboard.idle(dut.io.ps2)
    cd.forkStimulus(period = period)

    // A song longer than the FIFO, no two samples alike in a row (each must show as its own pulse
    // run) and no 0 (it makes no pulse).
    val song = (0 until 600).map(i => 1 + (i * 37) % 255)
    val requests = mutable.Queue[Int]()
    UartSerial.monitor(dut.io.uart.txd, bitTime, requests, s"$what, uart_txd")
    var sent = 0
    var seenRequests = 0
    fork {
      while (true) {
        cd.waitSamplingWhere(requests.nonEmpty)
        val n = requests.dequeue()
        assert(n == 64, s"$what: the board asked for $n samples, expected chunks of 64")
        seenRequests += 1
        if (seenRequests > ignore)
          for (_ <- 0 until n if sent < song.size) {
            UartSerial.send(dut.io.uart.rxd, song(sent), bitTime)
            sent += 1
          }
      }
    }

    val levels = audioLevels(dut, cd, song.size + 1, maxCycles = 4000000L + 2L * song.size * audioDivider)
    val expected = 0x80 +: song
    assert(
      levels == expected,
      s"$what: ${levels.size - 1} of ${song.size} samples played" +
        levels.zip(expected).zipWithIndex.find(p => p._1._1 != p._1._2).fold("") { case ((got, exp), i) =>
          s", first difference at level $i: $got for $exp"
        }
    )
    // The display counts the samples received (it is updated a little after the sample is moved).
    cd.waitSampling(2000)
    assert(look(dut, cd).value == song.size, s"$what: the display does not show ${song.size} samples")
    println(s"$what: ${song.size} samples played in order, $seenRequests requests of 64")
  }

  // The next frame on the monitor, also saved as <name>.png.
  def takePicture(monitor: VgaMonitor, name: String, what: String): Array[Int] = {
    val picture = monitor.frame(s"$what, $name")
    VgaMonitor.save(picture, new File(s"$workspace/BoardTop/$name.png"))
    picture
  }

  // Compares screen lines from line `first` on; the message shows the first wrong one.
  def checkText(picture: Array[Int], first: Int, expected: Seq[String], what: String): Unit =
    for ((line, i) <- VgaMonitor.text(picture).slice(first, first + expected.size).zip(expected).zipWithIndex)
      assert(line._1 == line._2, s"$what: line ${first + i} reads \"${line._1}\", expected \"${line._2}\"")

  // vga.c: the screen it draws, then a terminal.
  def checkVga(dut: BoardTop, what: String): Unit = {
    val cd = ClockDomain(dut.io.clk)
    dut.io.sw #= 0
    dut.io.btn #= 0
    dut.io.uart.rxd #= true
    Ps2Keyboard.idle(dut.io.ps2)
    cd.forkStimulus(period = period)

    val monitor = new VgaMonitor(dut.io.vga, cd)
    def screen(name: String) = takePicture(monitor, name, what)
    def checkLines(picture: Array[Int], first: Int, expected: Seq[String], name: String): Unit =
      checkText(picture, first, expected, s"$what, $name")

    // The program needs less than one frame (420000 cycles) to draw the screen.
    cd.waitSampling(400000)
    val start = screen("vga")
    val names = Seq(
      "black",
      "blue",
      "green",
      "cyan",
      "red",
      "magenta",
      "brown",
      "light gray",
      "dark gray",
      "light blue",
      "light green",
      "light cyan",
      "light red",
      "light magenta",
      "yellow",
      "white"
    )
    val title = " Baiyulan miniCPU: VGA text, 80 x 30 characters, 16 colors"
    val prompt = Seq("", "Serial port, 115200 baud: what you type appears here.", ">")
    checkLines(start, 0, Seq(title, ""), "start")
    checkLines(start, 18, prompt ++ Seq.fill(9)(""), "start")
    for ((name, i) <- names.zipWithIndex) {
      val line = VgaMonitor.text(start)(2 + i)
      assert(line.take(44).trim == f"$i%2d ${""}%10s $name".trim, s"$what: colour line $i reads \"$line\"")
      // The bar: columns 4 to 13, all of it in the colour the name says.
      for (y <- 0 until 16; x <- 0 until 80) {
        val got = start(((2 + i) * 16 + y) * 640 + 32 + x)
        assert(got == VgaTextModel.color(i), f"$what: the bar of $name has a pixel of colour 0x$got%03x")
      }
      // The character table: ASCII is in lines 2 to 7 of it.
      if (i >= 2 && i < 8)
        for (j <- 0 until 16 if i * 16 + j != 127)
          assert(line.padTo(80, ' ')(44 + 2 * j) == (i * 16 + j).toChar, s"$what: character table, line $i: \"$line\"")
    }

    // Type 11 lines, which take 12 on the screen: only 10 are left, so it scrolls by 2. One line is longer than
    // the screen is wide and goes on in the next; one has a typing error, corrected with Backspace.
    val long = "0123456789" * 8
    val typed = (1 to 8).map(i => s"line $i") ++ Seq("tezt\u007f\u007fst", long, "Hello, VGA!")
    for (c <- typed.mkString("\r")) {
      UartSerial.send(dut.io.uart.rxd, c, bitTime)
      cd.waitSampling(1500) // the board gets a byte every 2160 cycles; here one takes 240
    }
    cd.waitSampling(3000)
    val shown = (1 to 8).map(i => s"> line $i") ++
      Seq("> test", "> " + long.take(78), long.drop(78), "> Hello, VGA!")
    val all = VgaMonitor.text(start).take(20) ++ shown
    checkLines(screen("vga_scrolled"), 0, all.takeRight(30), "after typing")
    println(s"$what: colour bars, character table and ${typed.size} typed lines read off the VGA pins")
  }

  // A keyboard much faster than a real one (120 cycles per bit instead of 1500 to 2500), with a pause after
  // each byte: about 2800 cycles per byte.
  def sendKeys(dut: BoardTop, bytes: Seq[Int]): Unit = for (b <- bytes) {
    Ps2Keyboard.send(dut.io.ps2, b, bitTime = 120L * period)
    sleep(1500L * period) // much faster than waitSampling, which wakes up every cycle
  }

  // shell.c with someone at the keyboard, who knows what the screen should show.
  class ShellUser(dut: BoardTop, what: String) {
    import Ps2Keyboard._
    val cd = ClockDomain(dut.io.clk)
    dut.io.sw #= 0x3c
    dut.io.btn #= 0x0a
    dut.io.uart.rxd #= true
    idle(dut.io.ps2)
    cd.forkStimulus(period = period)
    val monitor = new VgaMonitor(dut.io.vga, cd)
    def keys(codes: Int*): Unit = sendKeys(dut, codes.flatMap(tap))
    def write(text: String): Unit = sendKeys(dut, typing(text))

    // The screen as it should be, from the top; `line` is what is typed, the rest what it answers.
    val lines = mutable.ArrayBuffer[String]()
    // Waits until the shell has drawn its first lines, after power-up or after it was loaded.
    def started(cycles: Long = 100000): Unit = {
      lines.clear()
      lines ++= Seq(" Baiyulan shell v0.1", "Type help for the commands.", "")
      sleep(cycles * period)
    }
    def answer(line: String, answers: String*): Unit = {
      lines += s"> $line".reverse.dropWhile(_ == ' ').reverse
      lines ++= answers
    }
    def command(line: String, answers: String*): Unit = {
      write(line + "\n")
      sleep(20000L * period)
      answer(line, answers: _*)
    }
    // The colour of the first pixel of a character cell: the background, as no letter starts there.
    def background(picture: Array[Int], line: Int, column: Int): Int = picture(line * 16 * 640 + column * 8)
    def checkScreen(name: String, cursor: Int): Unit = {
      val picture = takePicture(monitor, name, what)
      val shown = lines.takeRight(29) :+ ">" // the prompt that waits, on the last line in use
      val expected = if (lines.size < 30) lines.toSeq :+ ">" else shown.toSeq
      checkText(picture, 0, expected ++ Seq.fill(30 - expected.size)(""), s"$what, $name")
      for (column <- 0 until 80) {
        val color = background(picture, expected.size - 1, column)
        val wanted = VgaTextModel.color(if (column == cursor) 7 else 0)
        assert(color == wanted, f"$what, $name: column $column of the prompt has background 0x$color%03x")
      }
    }
    started()
  }

  // shell.c: the commands, right and wrong ones.
  def checkShell(dut: BoardTop, what: String): Unit = {
    val user = new ShellUser(dut, what)
    import user._
    command("led 0x1234")
    command("led", "0x1234")
    command("seg 3735928559")
    command("  seg  ", "0xdeadbeef")
    assert(look(dut, cd) == Seen(0x1234, 0xdeadbeefL, 0), s"$what: after led and seg the board shows ${look(dut, cd)}")
    command("sw", "0x3c (60)")
    command("btn", "S1 S3")
    command("fib 47", "2971215073")
    command("echo a  b c d e f g h", "a b c d e f g h")
    // Memory: the program's first words, then a free place in the RAM, between the program and the stack.
    val image = Program.build("c/shell")
    def words(first: Int, n: Int) = (first until first + n).map(i => f" ${image(i).toLong}%08x").mkString
    command("peek 0x10000 6", "00010000:" + words(0, 4), "00010010:" + words(4, 2))
    command("poke 0x1e000 0x89ABCDEF")
    command("peek 0x1e000", "0001e000: 89abcdef")
    checkScreen("shell", cursor = 2)

    // The scan codes: letting go of Enter, Ctrl+C, a dropped frame (0x11 with the wrong parity), then Esc,
    // which ends it.
    write("keys\n")
    val ctrlC = Ps2Keyboard.press(Ps2Keyboard.leftCtrl) ++ Ps2Keyboard.tap(0x21) ++
      Ps2Keyboard.release(Ps2Keyboard.leftCtrl)
    sendKeys(dut, ctrlC)
    sleep(100000L * period)
    Ps2Keyboard.send(dut.io.ps2, 0x11, bitTime = 120L * period, parityError = true)
    sleep(100000L * period)
    keys(0x08)
    answer("keys", "Press any keys, Esc to stop.", "f0 5a 11 21 f0 21 f0 11 [11, 422] 08")

    // Mistakes.
    command("")
    command("hello", "hello: unknown command, try help")
    command("fib", "usage: fib n")
    command("sw 1", "usage: sw")
    for (bad <- Seq("65536", "12x", "-1", "99999999999"))
      command(s"led $bad", s"$bad: not a number from 0 to 65535 (0xffff)")
    command("peek 0x10002", "0x10002: not a multiple of 4")
    command("color 0", "text and background would be the same color")
    assert(look(dut, cd).leds == 0x1234, s"$what: a wrong led command changed the LEDs")

    assert(lines.size > 30, "the test must make the screen scroll")
    checkScreen("shell_scrolled", cursor = 2)
    println(s"$what: right and wrong commands typed on the PS/2 pins, answers read off the VGA pins")
  }

  // shell.c: editing lines and the history.
  def checkShellEdit(dut: BoardTop, what: String): Unit = {
    import Ps2Keyboard._
    val user = new ShellUser(dut, what)
    import user._
    val (up, down, left, right, home, end, delete) = (0x63, 0x60, 0x61, 0x6a, 0x6e, 0x65, 0x64)
    val ctrlC = press(leftCtrl) ++ tap(0x21) ++ release(leftCtrl)

    // Editing: "ecXo hi" with X replaced, a character lost at each end and put back, and moves beyond both ends.
    write("ecXo hi")
    keys(left, left, left, left)
    write("\bh")
    keys(home, left, delete)
    write("e")
    keys(end, right, 0x66)
    write("i\n")
    answer("echo hi", "hi")
    // History: two lines back, one forward, changed and run; then Down past the newest gives an empty line.
    write("echo one\n")
    answer("echo one", "one")
    write("echo two\n")
    answer("echo two", "two")
    keys(up, up, up, down)
    write("s\n")
    answer("echo ones", "ones")
    keys(up, down, down)
    write("echo x\n")
    answer("echo x", "x")
    // Esc empties the line and goes back to the end of the history, so Up gives the newest line again.
    write("led 5")
    keys(up, up, 0x08, up)
    write("\n")
    answer("echo x", "x")
    // Ctrl+C drops the line.
    write("led 7")
    sendKeys(dut, ctrlC)
    answer("led 7^C")
    // On a full line the mark takes the place of the last character.
    write("x" * 77)
    sendKeys(dut, ctrlC)
    answer("x" * 76 + "^C")
    // A line has room for 77 characters; the rest is not taken.
    val long = "echo " + "0123456789" * 7 + "ab"
    write(long + "cd\n")
    sleep(10000L * period)
    answer(long, long.drop(5))
    assert(look(dut, cd).leds == 0, s"$what: Ctrl+C did not drop the line")
    checkScreen("shell_edit", cursor = 2)

    // The history holds 8 lines: with 3 more there are 9, and Up stops at the second. The cursor in the
    // middle of a line: after Home it is on the first character.
    for (n <- 1 to 3) command(s"echo $n", s"$n")
    for (_ <- 0 until 10) keys(up)
    keys(home)
    val picture = takePicture(monitor, "shell_history", what)
    checkText(picture, lines.size, Seq("> echo one"), s"$what, the oldest line of the history")
    assert(
      (0 to 3).map(background(picture, lines.size, _)) == Seq(0, 0, VgaTextModel.color(7), 0),
      s"$what: the cursor is not on the first character after Home"
    )

    println(s"$what: lines edited and the history used on the PS/2 pins, read off the VGA pins")
  }

  // shell.c: colours, clear and help.
  def checkShellColor(dut: BoardTop, what: String): Unit = {
    val user = new ShellUser(dut, what)
    import user._
    // On a light green background the prompt, else light green itself, takes the colour of the text.
    command("color 0 10")
    checkText(takePicture(monitor, "shell_green", what), lines.size, Seq(">"), s"$what, light green background")
    command("color 14 1")
    command("clear")
    lines.clear()
    write("echo yellow\n")
    answer("echo yellow", "yellow")
    sleep(10000L * period)
    val colored = takePicture(monitor, "shell_color", what)
    checkText(colored, 0, Seq("> echo yellow", "yellow", ">"), s"$what, color")
    val (blue, yellow) = (VgaTextModel.color(1), VgaTextModel.color(14))
    assert(
      (for (y <- 16 until 32; x <- 0 until 48) yield colored(y * 640 + x)).toSet == Set(blue, yellow),
      s"$what: the text is not yellow on blue"
    )
    write("help\n")
    sleep(100000L * period)
    val names =
      Seq(
        "help",
        "clear",
        "echo",
        "led",
        "seg",
        "sw",
        "btn",
        "fib",
        "color",
        "peek",
        "poke",
        "uptime",
        "sleep",
        "beep",
        "snake",
        "tetris",
        "music",
        "keys",
        "Numbers:"
      )
    val help = VgaMonitor.text(takePicture(monitor, "shell_help", what)).slice(3, 3 + names.size)
    assert(help.map(_.trim.takeWhile(_ != ' ')) == names, s"$what: help shows ${help.mkString("\n", "\n", "")}")
    println(s"$what: colours, clear and help typed on the PS/2 pins and read off the VGA pins")
  }

  // shell.c: the commands that have to do with time.
  def checkShellTime(dut: BoardTop, what: String): Unit = {
    val user = new ShellUser(dut, what)
    import user._
    def msNow: Double = simTime().toDouble / period / cyclesPerMs

    // uptime: between the time when Enter goes down and now.
    write("uptime")
    val before = msNow
    write("\n")
    sleep(20000L * period)
    val after = msNow
    val shown = VgaMonitor.text(takePicture(monitor, "shell_uptime", what))(lines.size + 1)
    val Time = raw"(\d+):(\d\d):(\d\d)\.(\d\d\d)".r
    val ms = shown match {
      case Time(h, m, s, ms) => ((h.toLong * 60 + m.toLong) * 60 + s.toLong) * 1000 + ms.toLong
      case _                 => sys.error(s"$what: uptime shows \"$shown\"")
    }
    assert(ms >= before - 2 && ms <= after, s"$what: uptime shows $ms ms between $before and $after ms")
    answer("uptime", shown)

    // sleep: the command typed meanwhile runs when it is over. The time until its LEDs light includes the time the
    // shell takes to read and draw that command, which is the same after a short and a long sleep.
    def timeSleep(ms: Int, leds: Int): Double = {
      write(s"sleep $ms")
      val start = msNow
      write(s"\nled $leds\n")
      while (dut.io.led.toInt != leds && msNow < start + 1000) sleep(100L * period)
      val taken = msNow - start
      assert(taken >= ms, s"$what: sleep $ms took only $taken ms")
      sleep(20000L * period)
      answer(s"sleep $ms")
      answer(s"led $leds")
      taken
    }
    val (short, long) = (timeSleep(200, leds = 2), timeSleep(300, leds = 3))
    println(f"$what: uptime shows $ms ms; sleep 200 and led took $short%.1f ms, sleep 300 and led $long%.1f ms")
    // Each sleep may be up to 1 ms longer than asked for.
    assert(math.abs(long - short - 100) < 1.5, s"$what: sleep 300 took ${long - short} ms more than sleep 200")

    // beep: a square wave, then the middle level again. The levels on the audio pin, and how long it lasts.
    val (high, low, middle) = (0xa0, 0x60, 0x80)
    for ((line, hz, length) <- Seq(("beep 1000 10", 1000, 10), ("beep 500 5", 500, 5), ("beep", 1000, 200))) {
      write(line)
      cd.waitSamplingWhere(!dut.io.audio_pwm.toBoolean)
      fork(write("\n"))
      val halves = 2 * hz * length / 1000
      val expected = middle +: (0 until halves).map(i => if (i % 2 == 0) high else low) :+ middle
      val begin = msNow
      val levels = audioLevels(dut, cd, expected.size, maxCycles = 100000L + 9L * length * audioDivider)
      assert(levels == expected, s"$what: $line played ${levels.mkString(" ")}, expected ${expected.mkString(" ")}")
      val samples = (msNow - begin) * cyclesPerMs / audioDivider
      assert(samples >= 8 * length && samples < 8 * length + 30, s"$what: $line took $samples samples")
      sleep(20000L * period)
      answer(line)
    }
    // A pitch of 0 is silence, for as long.
    val quiet = msNow
    write("beep 0 100\nled 4\n")
    answer("beep 0 100")
    answer("led 4")
    while (dut.io.led.toInt != 4 && msNow < quiet + 1000) {
      sleep(1000L * period)
    }
    assert(dut.io.led.toInt == 4, s"$what: beep 0 100 did not end")
    sleep(20000L * period)

    command("beep 4001", "4001: not a number from 0 to 4000 (0xfa0)")
    command("sleep", "usage: sleep ms")
    checkScreen("shell_time", cursor = 2)
    println(s"$what: uptime, sleep and beep checked against the clock and the audio pin")
  }

  // The shell's game (sw/games/snake.c). Its time runs 10 times as fast as in the other parts: a step of the
  // snake takes 15000 cycles at first, a picture up to 840000. So the game is paused for every picture.
  val snakeCyclesPerMs = 100
  def checkSnake(dut: BoardTop, what: String): Unit = {
    val user = new ShellUser(dut, what)
    import user._
    val (up, down, left, right, space, esc) = (0x63, 0x60, 0x61, 0x6a, 0x29, 0x08)
    val key = Map((0, -1) -> up, (0, 1) -> down, (-1, 0) -> left, (1, 0) -> right)
    val (width, height) = (40, 29)

    // What the screen shows: the status line, and the squares by colour.
    case class Field(status: String, squares: Map[(Int, Int), Int]) {
      def all(color: Int): Set[(Int, Int)] = squares.toSeq.collect { case (at, c) if c == color => at }.toSet
      def one(color: Int, name: String): (Int, Int) = {
        assert(all(color).size == 1, s"$what: ${all(color).size} squares of $name")
        all(color).head
      }
      def head = one(14, "head")
      def food = one(12, "food")
      def body = all(2)
    }
    def field(name: String): Field = {
      val picture = takePicture(monitor, name, what)
      val squares = for (y <- 0 until height; x <- 0 until width) yield {
        val pixels = for (py <- 0 until 16; px <- 0 until 16) yield picture(((y + 1) * 16 + py) * 640 + x * 16 + px)
        assert(pixels.distinct.size == 1, s"$what, $name: square ($x, $y) has more than one colour")
        val color = (0 until 16).indexWhere(VgaTextModel.color(_) == pixels.head)
        val wall = x == 0 || x == width - 1 || y == 0 || y == height - 1
        assert((color == 8) == wall, s"$what, $name: square ($x, $y) has colour $color")
        (x, y) -> color
      }
      Field(VgaMonitor.text(picture).head, squares.toMap)
    }
    def checkStatus(f: Field, score: Int, best: Int, message: String): Unit = {
      val start = s" Snake   Score $score   Best $best"
      val expected = start + " " * (79 - start.length - message.length) + message
      assert(f.status == expected, s"$what: the status reads \"${f.status}\", expected \"$expected\"")
      assert(look(dut, cd).value == score, s"$what: the display does not show the score $score")
    }
    val paused = "Paused. Space: go on   Esc: leave"

    // Goes on from a pause with an arrow key, and pauses again half a step after `steps` steps.
    def go(direction: (Int, Int), steps: Int, stepMs: Int): Unit = {
      val end = simTime() + ((steps + 0.5) * stepMs * snakeCyclesPerMs * period).toLong
      keys(key(direction))
      sleep(end - simTime())
      keys(space)
      sleep(20000L * period)
    }

    write("snake\n")
    sleep(150000L * period)
    var now = field("snake_start")
    checkStatus(now, 0, 0, "Arrow keys: go   Space: pause   Esc: leave")
    assert(now.head == (19, 14) && now.body == Set((16, 14), (17, 14), (18, 14)), s"$what: the snake starts at $now")

    // To the food, twice: first up or down, then left or right. Straight back is not possible, so then a step to
    // the side comes first. The snake has not moved while it waited, and ends where it was sent.
    var direction = (1, 0)
    for (score <- 0 until 2) {
      val stepMs = 150 - 2 * score
      val food = now.food
      while (now.head != food) {
        val (dx, dy) = (food._1 - now.head._1, food._2 - now.head._2)
        val (wanted, steps) =
          if (dy != 0) ((0, Integer.signum(dy)), math.abs(dy)) else ((Integer.signum(dx), 0), math.abs(dx))
        val back = wanted == (-direction._1, -direction._2)
        // To the side where there is more room.
        val side =
          if (direction._1 != 0) (0, if (now.head._2 < height / 2) 1 else -1)
          else (if (now.head._1 < width / 2) 1 else -1, 0)
        val (to, n) = if (back) (side, 1) else (wanted, steps)
        val from = now.head
        go(to, n, stepMs)
        direction = to
        if ((from._1 + n * to._1, from._2 + n * to._2) == food) {
          // The sound goes on during the pause: a square wave.
          val levels = audioLevels(dut, cd, 6, maxCycles = 100000)
          assert(levels.tail.toSet == Set(0xa0, 0x60), s"$what: after the food the audio pin plays $levels")
        }
        now = field(s"snake_${score + 1}")
        assert(now.head == (from._1 + n * to._1, from._2 + n * to._2), s"$what: $n steps $to from $from to ${now.head}")
      }
      checkStatus(now, score + 1, score + 1, paused)
      assert(now.body.size == 4 + score, s"$what: ${now.body.size} body squares after food ${score + 1}")
      assert(now.food != food, s"$what: the food is still at $food")
    }
    println(s"$what: steered to the food twice")

    // Into the wall. It has nothing in its way but perhaps food, which would only change the score: turn off then.
    val food = now.food
    val ahead = Seq((0, -1), (0, 1), (-1, 0), (1, 0)).filter { d =>
      d != (-direction._1, -direction._2) &&
      !(if (d._1 == 0) food._1 == now.head._1 else food._2 == now.head._2) &&
      !now.body.contains((now.head._1 + d._1, now.head._2 + d._2))
    }.head
    keys(key(ahead))
    sleep(42L * 150 * snakeCyclesPerMs * period)
    now = field("snake_over")
    checkStatus(now, 2, 2, "Game over.   Space: again   Esc: leave")

    // A new game. Two turns typed within one step are done one after the other.
    keys(space)
    sleep(150000L * period)
    now = field("snake_again")
    checkStatus(now, 0, 2, "Arrow keys: go   Space: pause   Esc: leave")
    assert(now.head == (19, 14) && now.body.size == 3, s"$what: the second game starts at $now")
    val end = simTime() + (2.5 * 150 * snakeCyclesPerMs * period).toLong
    sendKeys(dut, Ps2Keyboard.press(up) ++ Ps2Keyboard.press(left))
    sendKeys(dut, Ps2Keyboard.release(up) ++ Ps2Keyboard.release(left))
    sleep(end - simTime())
    keys(space)
    sleep(20000L * period)
    now = field("snake_turns")
    assert(now.head == (18, 13), s"$what: up and left within one step led to ${now.head}")

    // Back to the shell.
    keys(esc)
    sleep(100000L * period)
    lines.clear()
    command("led 9")
    assert(look(dut, cd).leds == 9, s"$what: after the game the shell does not run commands")
    checkScreen("snake_left", cursor = 2)
    println(s"$what: played on the PS/2 pins, watched on the VGA pins")
  }

  // The shell's tetris (sw/games/tetris.c), also with a faster clock: at 200 cycles per ms a row takes 160000 at
  // first. That is longer than it takes to type where a piece goes, so a piece that has not been dropped yet is
  // still at the top. To check the times the clock must be slower: the program needs about 16000 cycles to draw a
  // row's step and the score, which must be less than the 50 ms per row while Down is held.
  val tetrisCyclesPerMs = 200
  val tetrisTimeCyclesPerMs = 500
  class TetrisUser(dut: BoardTop, what: String) extends ShellUser(dut, what) {
    val model = new TetrisModel
    val (up, down, left, right, space, esc, enter, p) = (0x63, 0x60, 0x61, 0x6a, 0x29, 0x08, 0x5a, 0x4d)

    // Compares every pixel with the model, after it has learned from the screen what it cannot know.
    def check(name: String, learn: Array[Int] => Unit = _ => ()): Unit = {
      sleep(20000L * period)
      val picture = takePicture(monitor, name, what)
      learn(picture)
      VgaMonitor.compare(picture, model.picture, s"$what, $name")
      val shown = f"${look(dut, cd).value}%x"
      assert(shown == model.score.toString, s"$what, $name: the display shows $shown, not the score ${model.score}")
    }
    // The kinds of the falling and the next piece, when the falling one has just come in.
    def learnPieces(picture: Array[Int]): Unit = {
      model.piece = Some(TetrisModel.pieceIn(picture))
      model.next = Some(TetrisModel.nextIn(picture))
      for (kind <- model.piece ++ model.next) assert(TetrisModel.kinds(kind), s"$what: a piece of colour $kind")
    }
    def pause(): Unit = { keys(p); model.message = "Paused.   P: go on   Esc: leave" }
    def goOn(): Unit = { keys(p); model.message = "" }

    write("tetris\n")
    sleep(200000L * period)
    check("tetris_start")
    keys(enter)
    model.newGame()
    pause()
    check("tetris_first", learnPieces)
  }

  // Places pieces until rows have been full.
  def checkTetris(dut: BoardTop, what: String): Unit = {
    val user = new TetrisUser(dut, what)
    import user._
    val seen = mutable.ArrayBuffer(model.piece.get, model.next.get)
    // Two pieces are known at a time: place both, then look.
    while (model.lines < 2 || seen.size < 12) {
      assert(seen.size < 30, s"$what: only ${model.lines} rows were full after ${seen.size} pieces")
      goOn()
      for (_ <- 0 until 2) {
        val (turns, dx) = model.bestMove
        keys(Seq.fill(turns)(up) ++ Seq.fill(math.abs(dx))(if (dx < 0) left else right) :+ space: _*)
        model.turns = turns
        model.x += dx
        model.drop()
      }
      pause()
      check(s"tetris_${seen.size}", learnPieces)
      seen ++= model.piece ++ model.next
    }
    for (bag <- seen.grouped(7)) assert(bag.distinct.size == bag.size, s"$what: a kind came twice among 7: $seen")
    println(s"$what: ${seen.size - 2} pieces placed, ${model.lines} rows cleared, score ${model.score}")
  }

  // How the pieces move by themselves and while a key is held; the end of a game; the next one; leaving.
  def checkTetrisTime(dut: BoardTop, what: String): Unit = {
    val user = new TetrisUser(dut, what)
    import user._

    def waitMs(ms: Double): Unit = sleep((ms * tetrisTimeCyclesPerMs * period).toLong)

    // It falls a row every 800 ms.
    goOn()
    waitMs(2.5 * 800)
    pause()
    model.y = 2
    check("tetris_falls")

    // Left, held, takes it to the wall: at once, after 170 ms, then every 50 ms.
    goOn()
    sendKeys(dut, Ps2Keyboard.press(left))
    waitMs(170 + 50 * 6)
    sendKeys(dut, Ps2Keyboard.release(left))
    pause()
    model.x = 0
    check("tetris_left")

    // Down, held, takes it down a row every 50 ms, for a point each.
    goOn()
    sendKeys(dut, Ps2Keyboard.press(down))
    waitMs(50 * 8)
    sendKeys(dut, Ps2Keyboard.release(down))
    pause()
    check(
      "tetris_down",
      { picture =>
        val column = TetrisModel.cells(model.piece.get, 0).filter(_._2 == 1).map(_._1).min
        val above = TetrisModel.cells(model.piece.get, 0).filter(_._1 == column).map(_._2).min
        val fallen = TetrisModel.firstRow(picture, column) - above - model.y
        assert(fallen >= 8 && fallen <= 10, s"$what: $fallen rows in 400 ms with Down held")
        model.y += fallen
        model.scored(fallen)
      }
    )

    // Space, held for so long that the keyboard repeats it, drops only this one.
    goOn()
    sendKeys(dut, Seq.fill(6)(space) ++ Ps2Keyboard.release(space))
    model.drop()
    pause()
    check("tetris_space", learnPieces)

    // Down to the floor; there it can still be moved for 500 ms, then it stays. It goes to the right first, where
    // nothing is in its way.
    goOn()
    keys(right, right, right)
    model.x += 3
    sendKeys(dut, Ps2Keyboard.press(down))
    waitMs(50 * 20)
    sendKeys(dut, Ps2Keyboard.release(down))
    keys(right)
    val rows = Iterator.from(0).takeWhile(y => model.fits(0, model.x, y)).size - 1
    model.y = rows
    model.scored(rows)
    model.x += 1
    assert(model.fits(0, model.x, model.y) && !model.fits(0, model.x, model.y + 1), s"$what: a bad place for this test")
    waitMs(550)
    model.land()
    pause()
    check("tetris_rests", learnPieces)

    // One on top of the other until there is no more room.
    goOn()
    keys(Seq.fill(20)(space): _*)
    sleep(20000L * period)
    val end = VgaMonitor.text(takePicture(monitor, "tetris_over", what))
    assert(end(26).trim == "Game over.   Enter: again   Esc: leave", s"$what: the message is \"${end(26)}\"")
    val Score = raw".*Score +(\d+)".r
    val score = end(4) match { case Score(n) => n.toInt; case line => sys.error(s"$what: no score in \"$line\"") }
    assert(score > model.score && f"${look(dut, cd).value}%x" == score.toString, s"$what: the last score is $score")

    // A new game; the best score stays.
    keys(enter)
    model.best = score
    model.newGame()
    pause()
    check("tetris_again", learnPieces)

    keys(esc)
    sleep(100000L * period)
    lines.clear()
    command("led 9")
    assert(look(dut, cd).leds == 9, s"$what: after the game the shell does not run commands")
    checkScreen("tetris_left_game", cursor = 2)
    println(s"$what: falling, held keys, landing, the end and a new game checked on the VGA pins")
  }

  // The shell's music player (sw/player/). The serial port, the audio output and the timer all run about 4 times
  // as fast as on the board, compared with the CPU, and in nearly the same proportion to each other: 560 cycles
  // per byte and 768 per sample instead of 2160 and 3125. So a program that loses nothing here has time to spare.
  val musicUartDivider = 6
  val musicAudioDivider = 3 * AudioPwm.pwmPeriod
  val musicCyclesPerMs = 8 * musicAudioDivider
  class MusicUser(
      dut: BoardTop,
      what: String,
      songs: Seq[(String, IndexedSeq[Int])],
      damaged: Map[(Int, Int), (Int, Boolean)] = Map.empty
  ) extends ShellUser(dut, what) {
    disableSimWave() // tens of millions of cycles; take this line out to look for an error
    private val musicBitTime = UartPort.cyclesPerBit(musicUartDivider).toLong * period
    private val received = mutable.Queue[Int]()
    UartSerial.monitor(dut.io.uart.txd, musicBitTime, received, s"$what, uart_txd")
    val pc = new MusicPc(dut.io.uart.rxd, received, musicBitTime, songs, damaged)
    val (up, down, left, right, space, esc, enter) = (0x63, 0x60, 0x61, 0x6a, 0x29, 0x08, 0x5a)
    val (n, p, minus) = (0x31, 0x4d, 0x4e)

    // The levels on the audio pin since the last clear(), repeats of one level folded together.
    val levels = mutable.ArrayBuffer[Int]()
    private var high = 0
    cd.onSamplings {
      if (dut.io.audio_pwm.toBoolean) high += 1
      else if (high > 0) {
        if (!levels.lastOption.contains(high)) levels += high
        high = 0
      }
    }
    def waitMs(ms: Double): Unit = sleep((ms * musicCyclesPerMs * period).toLong)
    def waitUntilMs(limit: Int, condition: => Boolean, message: => String): Unit = {
      var ms = 0
      while (!condition) {
        assert(ms < limit, s"$what: after $limit ms $message")
        waitMs(1)
        ms += 1
      }
    }
    // The levels from `from` on are those of the samples.
    def checkLevels(from: Int, samples: Seq[Int], volume: Int, name: String): Unit = {
      val expected = samples.map(MusicPc.level(_, volume))
      val got = levels.slice(from, from + expected.size)
      val wrong = got.zip(expected).indexWhere { case (a, b) => a != b }
      assert(wrong < 0, s"$what, $name: sample $wrong plays as ${got(wrong)}, expected ${expected(wrong)}")
      assert(got.size == expected.size, s"$what, $name: only ${got.size} of ${expected.size} samples played")
    }

    def time(blocks: Int): String = { val s = blocks * 256 / 8000; f"${s / 60}%2d:${s % 60}%02d" }
    private val blocks = songs.map(_._2.size / 256)
    // The texts on the screen. The bars and the progress bar are no texts.
    def check(name: String, status: String, playing: Option[Int], chosen: Int): Array[Int] = {
      val picture = takePicture(monitor, name, what)
      val text = VgaMonitor.text(picture)
      assert(text.head == " Music".padTo(79 - status.length, ' ') + status, s"$what, $name: line 0 is ${text.head}")
      val title = playing.fold("No song")(songs(_)._1)
      assert(text(2).startsWith(" " * 8 + title.padTo(40, ' ')), s"$what, $name: line 2 is ${text(2)}")
      for (((song, length), i) <- songs.map(_._1).zip(blocks).zipWithIndex) {
        val note = if (playing.contains(i)) "?" else " "
        val expected = s"${" " * 8} $note $song".padTo(66, ' ') + time(length)
        assert(text(15 + i) == expected, s"$what, $name: line ${15 + i} is \"${text(15 + i)}\", expected \"$expected\"")
        val back = background(picture, 15 + i, 8)
        assert(back == VgaTextModel.color(if (i == chosen) 7 else 0), f"$what, $name: song $i is on colour 0x$back%03x")
      }
      for (i <- playing) assert(text(3).takeRight(5) == time(blocks(i)), s"$what, $name: line 3 is ${text(3)}")
      picture
    }
    // The heights of the 16 bars, in steps of half a character.
    def bars(picture: Array[Int]): Seq[Int] = for (band <- 0 until 16) yield {
      val x = (8 + 4 * band) * 8
      val lit = (5 * 16 until 13 * 16).map(y => picture(y * 640 + x) != 0)
      assert(!lit.dropWhile(!_).contains(false), s"$what: bar $band has a hole")
      lit.count(identity) / 8
    }

    write("music\n")
  }

  // The PC starts late; songs to their end and on to the next, whatever happens on the line.
  def checkMusic(dut: BoardTop, what: String): Unit = {
    val (tone, noise) = (MusicPc.sine(32, 1000, 100), MusicPc.noise(14, seed = 1))
    // In the second song a lost byte, a changed one, a lost header and a changed checksum.
    val damaged = Map((1, 1) -> (100, true), (1, 4) -> (77, false), (1, 7) -> (2, true), (1, 13) -> (261, false))
    val user = new MusicUser(dut, what, Seq("Tone" -> tone, "Noise, damaged" -> noise), damaged)
    import user._
    waitMs(30)
    val waiting = VgaMonitor.text(takePicture(monitor, "music_waiting", what))
    assert(waiting.head.endsWith("Waiting for the PC"), s"$what: without a PC line 0 is ${waiting.head}")
    assert(waiting(15).contains("sw/host/music.py"), s"$what: without a PC line 15 is ${waiting(15)}")
    pc.running = true
    waitUntilMs(1000, pc.asked.size >= 2, "the board has not asked for the list again")
    waitMs(150)
    check("music_list", "Choose a song", playing = None, chosen = 0)
    println(s"$what: the list arrived although the PC started late")

    levels.clear()
    pc.asked.clear()
    keys(enter)
    waitMs(700)
    val picture = check("music_tone", "Playing", playing = Some(0), chosen = 0)
    // 1000 Hz belongs to the tenth bar (875 to 1125 Hz). Its strength: 64 * 100 / 2 = 3200, 11.6 doublings.
    val heights = bars(picture)
    assert(heights(9) == 15, s"$what: the bar at 1000 Hz is ${heights(9)} high, expected 15")
    assert(heights.patch(9, Nil, 1).forall(_ <= 4), s"$what: other bars rise with a pure tone: $heights")
    assert(dut.io.led.toInt == 0x1fff, f"$what: the level meter shows 0x${dut.io.led.toInt}%04x at a peak of 100")
    println(s"$what: bars for a tone of 1000 Hz: ${heights.mkString(" ")}")

    val first = levels.indexOf(MusicPc.level(tone(1), 8)) // the first sample is silence
    waitUntilMs(3000, levels.size >= first + tone.size - 1 + noise.size, s"only ${levels.size} samples have played")
    checkLevels(first, tone.tail ++ noise, volume = 8, "both songs")
    // The tone came over a good line: every block was asked for once, in order. So no byte was lost for want of time.
    val good = pc.asked.takeWhile(_._1 == 0)
    assert(good == (0 until 32).map((0, _)), s"$what: blocks asked for: $good")
    for (at <- damaged.keys) assert(pc.asked.count(_ == at) >= 2, s"$what: block $at was not asked for again")
    println(
      s"$what: ${tone.size + noise.size} samples in order on the audio pin, ${damaged.size} damaged blocks replaced"
    )
  }

  // The keys: pause, volume, seek, next, previous, choose, leave.
  def checkMusicKeys(dut: BoardTop, what: String): Unit = {
    val songs = Seq(200, 200, 20).zipWithIndex.map { case (blocks, i) => s"Song ${i + 1}" -> MusicPc.noise(blocks, i) }
    val user = new MusicUser(dut, what, songs)
    import user._
    pc.running = true
    waitUntilMs(1000, pc.asked.size >= 2, "the board has not asked for the list")
    waitMs(150)
    // Where in the song the levels are that follow number `from`. Random samples, so there is only one place.
    def place(song: Int, from: Int, volume: Int, count: Int = 300): Int = {
      waitUntilMs(1000, levels.size >= from + count, s"only ${levels.size} samples have played")
      val at = songs(song)._2.map(MusicPc.level(_, volume)).indexOfSlice(levels.slice(from + 1, from + count - 1))
      assert(at >= 0, s"$what: what plays is not in song ${song + 1}")
      at
    }
    // After a key that starts somewhere else: lets the old samples in the audio FIFO (64 ms) play to their end. The
    // new ones need more than 180 ms to arrive.
    def jump(key: Int): Unit = {
      keys(key)
      waitMs(120)
      levels.clear()
    }

    // Down, Up twice and Down leave the first song chosen; then the second one.
    keys(down, up, up, down, down)
    levels.clear()
    keys(enter)
    waitMs(400)
    keys(space)
    waitMs(100)
    val stopped = levels.size
    check("music_paused", "Paused", playing = Some(1), chosen = 1)
    assert(levels.size == stopped, s"$what: it goes on during the pause")
    val begin = levels.indexOf(MusicPc.level(songs(1)._2.head, 8))
    checkLevels(begin, songs(1)._2.take(stopped - begin), volume = 8, "before the pause")
    assert(stopped - begin > 800, s"$what: only ${stopped - begin} samples played before the pause")

    // Four steps quieter, and on from the very next sample.
    keys(Seq.fill(4)(minus): _*)
    keys(space)
    waitUntilMs(1000, levels.size > stopped + 500, "it does not go on after the pause")
    checkLevels(stopped, songs(1)._2.slice(stopped - begin, stopped - begin + 500), volume = 4, "after the pause")
    println(s"$what: paused after ${stopped - begin} samples, went on with the next one at half the volume")

    // 5 seconds on, back, and back again, which is the start. The position jumps by 156 blocks, and plays on
    // meanwhile.
    val before = place(1, levels.size, 4)
    jump(right)
    val after = place(1, 0, 4)
    assert(after > before + 155 * 256 && after < before + 156 * 256 + 4000, s"$what: Right went from $before to $after")
    jump(left)
    val back = place(1, 0, 4)
    assert(back > before - 256 && back < before + 8000, s"$what: Left went from $after to $back")
    jump(left)
    val start = place(1, 0, 4)
    assert(start == 0, s"$what: Left at $back went to $start, not to the start")
    println(s"$what: Right and Left: $before, $after, $back, $start")

    // Next, next round the end, previous round the start; the bar in the list follows.
    for ((key, song) <- Seq((n, 2), (n, 0), (p, 2))) {
      jump(key)
      assert(place(song, 0, 4) == 0, s"$what: song ${song + 1} does not start at its start")
    }
    check("music_previous", "Playing", playing = Some(2), chosen = 2)

    // Esc is seen when the picture is finished; then the shell clears the screen.
    keys(esc)
    val leaving = simTime()
    waitUntilMs(60, dut.io.led.toInt == 0, "Esc has not ended the music")
    println(f"$what: left ${(simTime() - leaving).toDouble / period / musicCyclesPerMs}%.1f ms after Esc")
    waitMs(20)
    lines.clear()
    command("led 9")
    assert(look(dut, cd).leds == 9, s"$what: after the music the shell does not run commands")
    checkScreen("music_left", cursor = 2)
    // Every block came at the first try: nothing asked for twice in a row.
    assert(pc.asked.zip(pc.asked.tail).forall { case (a, b) => a != b }, s"$what: blocks were asked for again")
    println(s"$what: every key tried")
  }

  // From the shell to other programs and back, over the serial port.
  def checkBoot(dut: BoardTop, what: String): Unit = {
    val user = new ShellUser(dut, what)
    import user._
    val received = mutable.Queue[Int]()
    UartSerial.monitor(dut.io.uart.txd, bitTime, received, s"$what, uart_txd")
    val pc = new UartLoader(dut.io.uart.rxd, received, bitTime, what)

    command("led 5")
    command("color 14 1")
    assert(look(dut, cd).leds == 5, s"$what: the shell from the bitstream does not run")

    pc.load(Program.build("c/hello"))
    pc.expect("Hello from C on miniCPU!\r\n", maxBits = 20000)
    pc.expect("neg: -42\r\n", maxBits = 20000)
    waitFor(dut, cd, Seen(leds = 0xf0, value = 0x3c * 0x3c, dots = 0x01), s"$what, hello")
    println(s"$what: hello loaded from the shell, printed on the serial port and halted")

    pc.load(Program.build("unified/fib_table"))
    for (n <- Seq(10, 47)) {
      dut.io.sw #= n
      waitFor(dut, cd, Seen(leds = n, value = fib(n), dots = 0), s"$what, fib_table, sw=$n")
    }
    println(s"$what: fib_table loaded after the halt")

    pc.load(Program.build("c/shell"))
    started(250000) // the bootloader still clears the rest of the RAM
    assert(look(dut, cd) == Seen(0, 0, 0), s"$what: with the shell back the board shows ${look(dut, cd)}")
    command("led 6")
    command("sw", "0x2f (47)")
    assert(look(dut, cd).leds == 6, s"$what: the loaded shell does not run commands")
    checkScreen("boot_shell", cursor = 2)
    println(s"$what: the shell loaded again and working")
  }

  // keyboard.c: types on the PS/2 pins and reads the screen.
  def checkKeyboard(dut: BoardTop, what: String): Unit = {
    import Ps2Keyboard._
    val cd = ClockDomain(dut.io.clk)
    dut.io.sw #= 0
    dut.io.btn #= 0
    dut.io.uart.rxd #= true
    idle(dut.io.ps2)
    cd.forkStimulus(period = period)
    val monitor = new VgaMonitor(dut.io.vga, cd)

    def send(bytes: Seq[Int]): Unit = sendKeys(dut, bytes)
    cd.waitSampling(100000) // the program draws its first lines

    // A keyboard whose Shift is never seen let go, as on the board: it counts for one key. Tapped; held with a
    // key that repeats; pressed while the key before is still down; the next key pressed before the shifted
    // one is let go; two in a row; for a sign.
    val (a, b, h, one) = (0x1c, 0x32, 0x33, 0x16)
    send(press(leftShift) ++ tap(a) ++ tap(a) ++ tap(b))
    send(press(rightShift) ++ press(a) ++ press(a) ++ press(a) ++ release(a) ++ tap(b))
    send(press(h) ++ press(leftShift) ++ release(h) ++ tap(a) ++ tap(a))
    send(press(leftShift) ++ press(a) ++ press(b) ++ release(a) ++ release(b))
    send(press(leftShift) ++ tap(a) ++ press(leftShift) ++ tap(b) ++ press(leftShift) ++ tap(one) ++ tap(one))
    send(typing("\n"))
    // From here on Shift is let go as it should be, and counts while it is held.
    send(press(leftShift) ++ release(leftShift) ++ press(leftShift) ++ tap(a) ++ tap(b) ++ release(leftShift) ++ tap(a))
    send(typing("\n"))

    // Every key with a character, without and with Shift (once with the left one, once with the right one).
    val ascii = (' ' to '~').mkString
    send(typing(ascii.take(60) + "\n"))
    send(typing(ascii.drop(60) + "\n", shift = rightShift))
    // Backspace.
    send(typing("lz\bs\n"))
    // Caps Lock turns the letters round, and Shift turns them back; holding it (it repeats) switches once.
    send(press(capsLock) ++ press(capsLock) ++ press(capsLock) ++ release(capsLock))
    send(typing("caps LOCK 1!"))
    send(tap(capsLock) ++ typing(" off\n"))
    // A held key repeats. With two Shift keys held, letting go of one leaves the other.
    send(press(0x1c) ++ press(0x1c) ++ press(0x1c) ++ release(0x1c))
    send(press(leftShift) ++ press(rightShift) ++ release(leftShift) ++ tap(0x1c) ++ release(rightShift) ++ tap(0x1c))
    send(typing("\n"))
    // Ctrl, left and right. A frame that breaks a scan code is dropped and does no harm.
    send(press(leftCtrl) ++ tap(0x21) ++ release(leftCtrl))
    send(press(rightCtrl) ++ tap(0x1c) ++ release(rightCtrl))
    Ps2Keyboard.send(dut.io.ps2, 0x1c, bitTime = 120L * period, parityError = true)
    send(typing("c\n"))
    // The keys with a name, F1 to F12, and Esc.
    send(Seq(0x63, 0x60, 0x61, 0x6a, 0x6e, 0x65, 0x6f, 0x6d, 0x67, 0x64).flatMap(tap) ++ typing("\n"))
    val function = Seq(0x07, 0x0f, 0x17, 0x1f, 0x27, 0x2f, 0x37, 0x3f, 0x47, 0x4f, 0x56, 0x5e)
    send(function.flatMap(tap) ++ tap(0x08) ++ typing("\n"))
    // The number pad with its Enter, and keys that give nothing: Alt, Num Lock, and the 0xAA of a keyboard
    // that starts.
    val pad = Seq(0x70, 0x69, 0x72, 0x7a, 0x6b, 0x73, 0x74, 0x6c, 0x75, 0x7d, 0x71, 0x7c, 0x84, 0x7e, 0x77)
    send(pad.flatMap(tap) ++ tap(0x19) ++ tap(0x39) ++ tap(0x76) ++ Seq(0xaa) ++ tap(0x79))
    send(typing("ls"))
    cd.waitSampling(3000)

    val expected = Seq(
      " Baiyulan miniCPU: keyboard",
      "",
      "Plug a USB keyboard into J4 and type.",
      "> AabAAAbhAaAbAB!1",
      "> ABa",
      "> " + ascii.take(60),
      "> " + ascii.drop(60),
      "> ls",
      "> CAPS lock 1! off",
      "> aaaAa",
      "> ^C^Ac",
      "> <Up><Down><Left><Right><Home><End><Page Up><Page Down><Insert><Delete>",
      "> " + (1 to 12).map(i => s"<F$i>").mkString + "^[",
      "> 0123456789.+-*/",
      "> ls"
    )
    val picture = takePicture(monitor, "keyboard", what)
    checkText(picture, 0, expected ++ Seq.fill(30 - expected.size)(""), what)
    // The last four bytes: the end of "l", all of "s".
    assert(look(dut, cd) == Seen(leds = 's', value = 0x4b1bf01bL, dots = 0), s"$what: the board shows ${look(dut, cd)}")
    println(
      s"$what: every character, the modifier keys and the named keys typed on the PS/2 pins and read off the VGA pins"
    )
  }

  for (kind <- CoreKind.all if parts.contains(kind.name)) {
    // 1. Fibonacci.
    compile("programs/fib", kind).doSim(seed = 42) { dut =>
      checkFib(dut, s"${kind.name} core, fib")
      println(s"BoardTopSim fib passed on the ${kind.name} core")
    }

    // 2. Halt: the values stay and the halt dot lights. The switches do not matter here.
    compile("programs/led_halt", kind).doSim(seed = 42) { dut =>
      val cd = ClockDomain(dut.io.clk)
      dut.io.sw #= 0xff
      dut.io.btn #= 0
      dut.io.uart.rxd #= true
      Ps2Keyboard.idle(dut.io.ps2)
      cd.forkStimulus(period = period)
      val expected = Seen(leds = 0x5555, value = 0xffffaaaaL, dots = 0x01)
      val cycles = waitFor(dut, cd, expected, s"${kind.name} core, led_halt")
      println(s"${kind.name} core, led_halt: halted, display FFFFAAAA with the halt dot, within $cycles cycles")
      println(s"BoardTopSim led_halt passed on the ${kind.name} core")
    }

    // 3. Serial echo.
    compile("programs/echo", kind).doSim(seed = 42) { dut =>
      val cd = ClockDomain(dut.io.clk)
      dut.io.sw #= 0
      dut.io.btn #= 0
      dut.io.uart.rxd #= true // the line idles high
      Ps2Keyboard.idle(dut.io.ps2)
      cd.forkStimulus(period = period)
      val echoed = mutable.Queue[Int]()
      UartSerial.monitor(dut.io.uart.txd, bitTime, echoed, s"${kind.name} core, echo, uart_txd")
      cd.waitSampling(10)

      val bytes = 0 until 256
      for (b <- bytes) UartSerial.send(dut.io.uart.rxd, b, bitTime)
      val cycles = waitFor(dut, cd, Seen(leds = 0xff, value = bytes.size, dots = 0), s"${kind.name} core, echo")
      cd.waitSampling(UartPort.cyclesPerBit(uartDivider) * 12) // the last byte is still going out
      assert(
        echoed.toSeq == bytes,
        s"${kind.name} core, echo: sent 0..255, ${echoed.size} came back" +
          echoed
            .zip(bytes)
            .find(p => p._1 != p._2)
            .fold("")(p => f", first difference: 0x${p._1}%02x for 0x${p._2}%02x")
      )
      println(s"${kind.name} core, echo: 256 bytes echoed back in order; LEDs FF, display 00000100")
      println(s"BoardTopSim echo passed on the ${kind.name} core")
    }

    // 4. Buttons: hold each combination of S0..S4 in turn. 0 comes late: right after reset the
    //    board already shows 0. The switches must not matter.
    compile("programs/buttons", kind).doSim(seed = 42) { dut =>
      val cd = ClockDomain(dut.io.clk)
      dut.io.sw #= 0xff
      dut.io.btn #= 0
      dut.io.uart.rxd #= true
      Ps2Keyboard.idle(dut.io.ps2)
      cd.forkStimulus(period = period)
      for (v <- (1 until 32) :+ 0) {
        dut.io.btn #= v
        waitFor(dut, cd, Seen(leds = v, value = v, dots = 0), f"${kind.name} core, buttons, btn=0x$v%02x")
      }
      println(s"${kind.name} core, buttons: all 32 combinations of S0..S4 shown on the LEDs and the display")
      println(s"BoardTopSim buttons passed on the ${kind.name} core")
    }

    // 5. Tone: with step 7 on the switches the samples are ((7 k) mod 128) + 64 for k = 1, 2, ...
    compile("programs/tone", kind).doSim(seed = 42) { dut =>
      val cd = ClockDomain(dut.io.clk)
      val step = 7
      dut.io.sw #= step
      dut.io.btn #= 0
      dut.io.uart.rxd #= true
      Ps2Keyboard.idle(dut.io.ps2)
      cd.forkStimulus(period = period)

      val samples = 40
      val levels = audioLevels(dut, cd, samples + 1, maxCycles = 4L * samples * audioDivider)
      assert(dut.io.audio_sd.toBoolean, s"${kind.name} core, tone: the amplifier is not enabled")
      val expected = 0x80 +: (1 to samples).map(k => (k * step) % 128 + 64)
      assert(
        levels == expected,
        s"${kind.name} core, tone: the pin played ${levels.mkString(" ")}, expected ${expected.mkString(" ")}"
      )
      assert(dut.io.led.toInt == step, s"${kind.name} core, tone: the LEDs do not show the step")
      println(s"${kind.name} core, tone: $samples samples of the sawtooth played in order")
      println(s"BoardTopSim tone passed on the ${kind.name} core")
    }

    // 6. Music streamed over the serial port.
    compile("programs/play", kind).doSim(seed = 42) { dut =>
      checkPlay(dut, ignore = 0, s"${kind.name} core, play")
      println(s"BoardTopSim play passed on the ${kind.name} core")
    }
  }

  // 6b. The PC is not listening at first: the 8 requests that fill the FIFO's worth are lost.
  if (parts.contains(CoreKind.PipelineRv32i.name)) compile("programs/play", CoreKind.PipelineRv32i).doSim(seed = 42) {
    dut =>
      checkPlay(dut, ignore = 8, "rv32i core, play, PC late")
      println("BoardTopSim play with a late PC passed on the rv32i core")
  }

  // 7. Fibonacci from a table, in the unified layout.
  val kind = CoreKind.PipelineRv32i
  if (parts.contains("fib_table")) compile("unified/fib_table", kind, MemoryLayout.unified()).doSim(seed = 42) { dut =>
    checkFib(dut, s"unified layout, ${kind.name} core, fib_table")
    println(s"BoardTopSim fib_table passed in the unified layout on the ${kind.name} core")
  }

  // 8. The VGA screen.
  if (parts.contains("vga")) compile("c/vga", kind, MemoryLayout.unified()).doSim(seed = 42) { dut =>
    checkVga(dut, s"unified layout, ${kind.name} core, vga")
    println(s"BoardTopSim vga passed in the unified layout on the ${kind.name} core")
  }

  // 9. The keyboard.
  if (parts.contains("keyboard")) compile("c/keyboard", kind, MemoryLayout.unified()).doSim(seed = 42) { dut =>
    checkKeyboard(dut, s"unified layout, ${kind.name} core, keyboard")
    println(s"BoardTopSim keyboard passed in the unified layout on the ${kind.name} core")
  }

  // 10. The command line.
  if (parts.contains("shell")) compile("c/shell", kind, MemoryLayout.unified()).doSim(seed = 42) { dut =>
    checkShell(dut, s"unified layout, ${kind.name} core, shell")
    println(s"BoardTopSim shell passed in the unified layout on the ${kind.name} core")
  }

  if (parts.contains("shell_edit")) compile("c/shell", kind, MemoryLayout.unified()).doSim(seed = 42) { dut =>
    checkShellEdit(dut, s"unified layout, ${kind.name} core, shell editing")
    println(s"BoardTopSim shell_edit passed in the unified layout on the ${kind.name} core")
  }

  if (parts.contains("shell_color")) compile("c/shell", kind, MemoryLayout.unified()).doSim(seed = 42) { dut =>
    checkShellColor(dut, s"unified layout, ${kind.name} core, shell colours")
    println(s"BoardTopSim shell_color passed in the unified layout on the ${kind.name} core")
  }

  if (parts.contains("shell_time")) compile("c/shell", kind, MemoryLayout.unified()).doSim(seed = 42) { dut =>
    checkShellTime(dut, s"unified layout, ${kind.name} core, shell time")
    println(s"BoardTopSim shell_time passed in the unified layout on the ${kind.name} core")
  }

  if (parts.contains("snake"))
    compile("c/shell", kind, MemoryLayout.unified(), cyclesPerMs = snakeCyclesPerMs).doSim(seed = 42) { dut =>
      checkSnake(dut, s"unified layout, ${kind.name} core, snake")
      println(s"BoardTopSim snake passed in the unified layout on the ${kind.name} core")
    }

  if (parts.contains("tetris"))
    compile("c/shell", kind, MemoryLayout.unified(), cyclesPerMs = tetrisCyclesPerMs).doSim(seed = 42) { dut =>
      checkTetris(dut, s"unified layout, ${kind.name} core, tetris")
      println(s"BoardTopSim tetris passed in the unified layout on the ${kind.name} core")
    }

  if (parts.contains("tetris_time"))
    compile("c/shell", kind, MemoryLayout.unified(), cyclesPerMs = tetrisTimeCyclesPerMs).doSim(seed = 42) { dut =>
      checkTetrisTime(dut, s"unified layout, ${kind.name} core, tetris time")
      println(s"BoardTopSim tetris_time passed in the unified layout on the ${kind.name} core")
    }

  def compileMusic() = compile(
    "c/shell",
    kind,
    MemoryLayout.unified(),
    cyclesPerMs = musicCyclesPerMs,
    uartDivider = musicUartDivider,
    audioDivider = musicAudioDivider
  )
  if (parts.contains("music")) compileMusic().doSim(seed = 42) { dut =>
    checkMusic(dut, s"unified layout, ${kind.name} core, music")
    println(s"BoardTopSim music passed in the unified layout on the ${kind.name} core")
  }

  if (parts.contains("music_keys")) compileMusic().doSim(seed = 42) { dut =>
    checkMusicKeys(dut, s"unified layout, ${kind.name} core, music keys")
    println(s"BoardTopSim music_keys passed in the unified layout on the ${kind.name} core")
  }

  // 11. The bootloader.
  if (parts.contains("boot")) compile("c/shell", kind, MemoryLayout.unified()).doSim(seed = 42) { dut =>
    checkBoot(dut, s"unified layout, ${kind.name} core, bootloader")
    println(s"BoardTopSim boot passed in the unified layout on the ${kind.name} core")
  }

  println("BoardTopSim passed")
}
