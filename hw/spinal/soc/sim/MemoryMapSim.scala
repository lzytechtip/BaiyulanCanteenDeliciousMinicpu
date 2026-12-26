package soc

import spinal.core._
import spinal.core.sim._

import scala.util.Random

// Checks MemoryMap on its own, without a core: the test drives the core's side of both buses
// directly and compares every cycle with MemoryMapModel. First directed cases for each region of
// the address map, then random accesses. The test also plays the UART's side of the two byte
// streams (what is waiting to be read, whether a byte to send is taken), the audio output's side
// (how much room its FIFO has) and the keyboard's (what is waiting to be read), and checks what the registers do with them.
object MemoryMapSim extends App {
  import MemoryMap._
  import Peripherals.{
    audioDataAddr,
    audioFreeAddr,
    btnAddr,
    keyLineAddr,
    keyboardAddr,
    timerAddr,
    uartDataAddr,
    uartStatusAddr,
    vgaScrollAddr
  }

  // A random program almost filling the instruction memory, so every IMEM word gets checked
  // and the zero padding after the program too.
  val program = {
    val rand = new Random(42)
    Seq.fill(imemWords - 24)(BigInt(32, rand))
  }

  // Programs that do not fit are rejected when the hardware is built, with a clear message.
  def rejected(p: Seq[BigInt]): Boolean =
    try { image(p); false }
    catch { case _: IllegalArgumentException => true }
  assert(rejected(Seq.fill(imemWords + 1)(BigInt(0))), "a program longer than the IMEM must be rejected")
  assert(rejected(Seq(BigInt(1) << 32)), "a word wider than 32 bits must be rejected")
  assert(rejected(Seq(BigInt(-1))), "a negative word must be rejected")
  assert(!rejected(Seq.fill(imemWords)(BigInt(0))), "a program of exactly 1024 words must fit")

  Config.sim.compile(MemoryMap(program)).doSim(seed = 42) { dut =>
    val cd = dut.clockDomain
    val model = new MemoryMapModel(program)
    var sw = 0
    var btn = 0

    dut.io.ibus.pc #= 0
    dut.io.dbus.addr #= 0
    dut.io.dbus.read #= false
    dut.io.dbus.write #= false
    dut.io.dbus.wdata #= 0
    dut.io.dbus.wmask #= 0
    dut.io.sw #= 0
    dut.io.btn #= 0
    dut.io.uartRx.valid #= false
    dut.io.uartRx.payload #= 0
    dut.io.uartTx.ready #= true
    dut.io.restarted #= false
    dut.io.audioFree #= AudioStreams.depth
    KeyStreams.drive(dut.io, None)
    cd.forkStimulus(period = 10)
    cd.waitSampling() // returns once the reset is over

    // One clock cycle on the bus: an instruction fetch at pc and a load (or store) at addr, with
    // the UART streams showing `uart`. Checks the fetched instruction, the read data, the
    // LED/display outputs and the UART streams against the model; then the clock edge does the
    // store, in the DUT and in the model.
    def cycle(
        pc: Long,
        addr: Long,
        write: Boolean = false,
        data: Long = 0,
        mask: Int = 0,
        uart: UartView = UartView.idle,
        audioFree: Int = AudioStreams.depth,
        key: Option[Int] = None
    ): Long = {
      dut.io.ibus.pc #= pc
      dut.io.dbus.addr #= addr
      dut.io.dbus.read #= !write
      dut.io.dbus.write #= write
      dut.io.dbus.wdata #= data
      dut.io.dbus.wmask #= mask
      dut.io.sw #= sw
      dut.io.btn #= btn
      dut.io.uartRx.valid #= uart.rx.isDefined
      dut.io.uartRx.payload #= uart.rx.fold(simRandom.nextInt(256): Int)(b => b) // payload is don't-care when not valid
      dut.io.uartTx.ready #= uart.txReady
      dut.io.restarted #= uart.restarted
      dut.io.audioFree #= audioFree
      val keyLine = simRandom.nextInt(1 << 27) | 1L // any value; never 0
      KeyStreams.drive(dut.io, key)
      dut.io.keyLine #= keyLine
      val ms = simRandom.nextLong() & 0xffffffffL | 1L
      dut.io.ms #= ms
      sleep(1)
      val inst = dut.io.ibus.inst.toLong
      val expectedInst = model.fetch(pc)
      assert(inst == expectedInst, f"fetch at 0x$pc%08x: got 0x$inst%08x, expected 0x$expectedInst%08x")
      val rdata = dut.io.dbus.rdata.toLong
      val expectedData = model.read(addr, sw, btn, uart, audioFree, key, keyLine, ms)
      assert(rdata == expectedData, f"read at 0x$addr%08x ($uart): got 0x$rdata%08x, expected 0x$expectedData%08x")
      assert(dut.io.led.toLong == model.led, f"led = 0x${dut.io.led.toLong}%04x, expected 0x${model.led}%04x")
      assert(dut.io.seg.toLong == model.seg, f"seg = 0x${dut.io.seg.toLong}%08x, expected 0x${model.seg}%08x")
      UartStreams.check(dut.io, model.peripherals, addr, write, data, mask, f"at 0x$addr%08x")
      AudioStreams.check(dut.io, model.peripherals, addr, write, data, mask, f"at 0x$addr%08x")
      VgaStreams.check(dut.io, model.peripherals, addr, write, data, mask, f"at 0x$addr%08x")
      KeyStreams.check(dut.io, model.peripherals, addr, write, f"at 0x$addr%08x")
      cd.waitSampling()
      if (write) model.write(addr, data, mask)
      rdata
    }
    def read(addr: Long): Long = cycle(0, addr)
    def write(addr: Long, data: Long, mask: Int = 0xf): Unit = cycle(0, addr, write = true, data = data, mask = mask)

    // Reads every DMEM word (and fetches every IMEM word at the same time).
    def scanMemories(): Unit = for (i <- 0 until imemWords) cycle(i * 4L, i * 4L)

    // 1. IMEM holds the program, then zeros; DMEM starts all zero.
    scanMemories()
    // Fetches outside IMEM read 0; the two low address bits are ignored.
    for (pc <- Seq(0x1000L, 0x1ffcL, 0x2000L, 0x80000000L, 0xfffff800L, 0xfffffffcL, 5L, 0xffeL))
      cycle(pc, 0)

    // 2. DMEM byte masks: on a word holding 0x11223344, store 0xAABBCCDD with each of the 16 masks.
    for (mask <- 0 until 16) {
      val addr = 0x100L + 4 * mask
      write(addr, 0x11223344L)
      write(addr, 0xaabbccddL, mask)
      read(addr)
    }
    // A load in the same cycle as a store to the same word sees the old value.
    write(0x200, 0x01020304L)
    assert(cycle(0, 0x200, write = true, data = 0x05060708L, mask = 0xf) == 0x01020304L, "read during store")
    read(0x200)
    // First and last word.
    write(0x000, 0xdeadbeefL)
    write(0xffc, 0xcafef00dL)
    read(0x000)
    read(0xffc)
    // Just past DMEM nothing is mapped: no wrap-around onto 0x000 or 0xffc.
    write(0x1000, 0x12345678L)
    write(0x1ffc, 0x12345678L)
    read(0x1000)
    read(0x000)
    read(0xffc)

    // 3. LED: the low 16 bits are kept, read back, and drive io.led.
    write(ledAddr, 0x12345678L)
    read(ledAddr)
    write(ledAddr, 0xffffffffL, 0x1) // low byte only
    write(ledAddr, 0x0000a500L, 0x2) // second byte only
    write(ledAddr, 0xffffffffL, 0xc) // bytes 2 and 3 do not exist: no change
    read(ledAddr)

    // 4. Switches: read only, low 8 bits.
    for (v <- Seq(0x00, 0xff, 0xa5, 0x5a, 0x01, 0x80)) {
      sw = v
      read(swAddr)
    }
    write(swAddr, 0xffffffffL) // ignored
    read(swAddr)

    // 4b. Buttons: read only, low 5 bits; every combination, then a store that must be ignored.
    for (v <- 0 until 32) {
      btn = v
      read(btnAddr)
    }
    write(btnAddr, 0xffffffffL)
    read(btnAddr)
    btn = 0
    read(btnAddr)

    // 5. Display register: 32 bits, read back, drive io.seg.
    write(segAddr, 0xb11924e1L)
    read(segAddr)
    write(segAddr, 0x00ff00ffL, 0x5)
    write(segAddr, 0x12000000L, 0x8)
    read(segAddr)

    // 6. UART registers (see UartStreams.directed).
    UartStreams.directed((addr, write, data, mask, uart) => cycle(0, addr, write, data, mask, uart))

    // 6b. Audio registers (see AudioStreams.directed).
    AudioStreams.directed((addr, write, data, mask, free) => cycle(0, addr, write, data, mask, audioFree = free))

    // 6c. VGA scroll register and text memory (see VgaStreams.directed).
    VgaStreams.directed((addr, write, data, mask) => cycle(0, addr, write, data, mask))

    // 6d. Keyboard register (see KeyStreams.directed).
    KeyStreams.directed((addr, write, data, mask, key) => cycle(0, addr, write, data, mask, key = key))

    // 6e. Keyboard line register: read only; `cycle` puts a new value on it every time.
    for (_ <- 0 until 100) read(keyLineAddr)
    write(keyLineAddr, 0xffffffffL)
    read(keyLineAddr)

    // 6f. Timer register, likewise.
    for (_ <- 0 until 100) read(timerAddr)
    write(timerAddr, 0xffffffffL)
    read(timerAddr)

    // 7. Unmapped addresses read 0 and ignore stores.
    val unmapped = Seq(0x00001000L, 0x00002000L, 0x7ffffffcL, 0x80000000L, 0xfffff000L, 0xfffefffcL, 0xffff2000L,
      0xfffff7fcL, 0xfffff830L, 0xfffffffcL)
    for (a <- unmapped) {
      write(a, 0xffffffffL)
      read(a)
    }
    read(ledAddr)
    read(segAddr)

    // 8. Random accesses: mostly DMEM, often the peripherals, sometimes unmapped addresses; the
    //    UART streams change at random too.
    def randomAddr(): Long = simRandom.nextInt(20) match {
      case 0 | 1 | 2 | 3 | 4 => simRandom.nextInt(dmemWords) * 4L
      case 5                 => ledAddr
      case 6                 => swAddr
      case 7                 => segAddr
      case 8                 => uartDataAddr
      case 9                 => uartStatusAddr
      case 10                => btnAddr
      case 11                => audioDataAddr
      case 12                => audioFreeAddr
      case 13                => vgaScrollAddr
      case 14                => VgaStreams.randomTextAddr()
      case 15                => keyboardAddr
      case 16                => keyLineAddr
      case 17                => timerAddr
      case 18                => (0xfffff800L + 4 * simRandom.nextInt(512)) // peripheral page
      case _                 => simRandom.nextLong() & 0xfffffffcL
    }
    def randomPc(): Long =
      if (simRandom.nextInt(8) == 0) simRandom.nextLong() & 0xfffffffcL else simRandom.nextInt(imemWords) * 4L
    for (_ <- 0 until 20000) {
      if (simRandom.nextInt(50) == 0) sw = simRandom.nextInt(256)
      if (simRandom.nextInt(50) == 0) btn = simRandom.nextInt(32)
      cycle(
        pc = randomPc(),
        addr = randomAddr(),
        write = simRandom.nextBoolean(),
        data = simRandom.nextLong() & 0xffffffffL,
        mask = simRandom.nextInt(16),
        uart = UartStreams.randomView(),
        audioFree = AudioStreams.randomFree(),
        key = KeyStreams.randomKey()
      )
    }

    // 9. Every DMEM word still matches: no store went where it should not.
    scanMemories()

    println("MemoryMapSim passed")
  }
}
