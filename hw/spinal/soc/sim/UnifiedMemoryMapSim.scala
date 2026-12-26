package soc

import spinal.core._
import spinal.core.sim._

import scala.util.Random

// Checks UnifiedMemoryMap on its own, without a core: the test drives the core's side of both buses
// directly and compares every cycle with UnifiedMemoryMapModel. Directed cases for each region of
// the address map first, then random accesses:
//   - the boot ROM can be fetched from and loaded from; stores to it are ignored
//   - the RAM reads and writes, with byte masks
//   - ibus cannot reach the peripheral registers
//   - an address reads the same on ibus and on dbus, also right after a store
//   - unmapped addresses read 0
//   - the UART registers work on the streams to the UART (see UartStreams)
//   - the button register reads the buttons and ignores stores
//   - the audio registers work on the stream to the audio output (see AudioStreams)
//   - the VGA scroll register and the stores to the VGA text memory reach the display (see VgaStreams)
//   - the keyboard register works on the stream from the keyboard port (see KeyStreams)
// Runs once with the default sizes and once with other sizes, to check the size parameters.
object UnifiedMemoryMapSim extends App {
  import UnifiedMemoryMap._
  import Peripherals._

  // Images that do not fit are rejected when the hardware is built, with a clear message.
  def rejected(
      boot: Seq[BigInt],
      program: Seq[BigInt],
      romBytes: Int = defaultRomBytes,
      ramBytes: Int = defaultRamBytes
  ): Boolean =
    try { new UnifiedMemoryMapModel(boot, program, romBytes, ramBytes); false }
    catch { case _: IllegalArgumentException => true }
  assert(
    rejected(Seq.fill(defaultRomBytes / 4 + 1)(BigInt(0)), Nil),
    "a boot image longer than the ROM must be rejected"
  )
  assert(rejected(Nil, Seq.fill(defaultRamBytes / 4 + 1)(BigInt(0))), "a program longer than the RAM must be rejected")
  assert(rejected(Nil, Seq(BigInt(1) << 32)), "a word wider than 32 bits must be rejected")
  assert(rejected(Nil, Nil, romBytes = 1000), "a ROM size that is not a power of two must be rejected")
  assert(rejected(Nil, Nil, ramBytes = 0x20000), "a RAM larger than 64 KiB must be rejected")
  assert(!rejected(Seq.fill(256)(BigInt(0)), Seq.fill(2048)(BigInt(0))), "full images must fit")

  for ((romBytes, ramBytes) <- Seq((defaultRomBytes, defaultRamBytes), (256, 2048))) {
    val romWords = romBytes / 4
    val ramWords = ramBytes / 4
    val ramEnd = ramBase + ramBytes
    val where = s"ROM $romBytes bytes, RAM $ramBytes bytes"

    // Random images almost filling both memories, so the zero padding gets checked too.
    val rand = new Random(42)
    val boot = Seq.fill(romWords - 8)(BigInt(32, rand))
    val program = Seq.fill(ramWords - 24)(BigInt(32, rand))

    Config.sim.compile(UnifiedMemoryMap(boot, program, romBytes, ramBytes)).doSim(seed = 42) { dut =>
      val cd = dut.clockDomain
      val model = new UnifiedMemoryMapModel(boot, program, romBytes, ramBytes)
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

      // One clock cycle on the bus: a fetch at pc and a load (or store) at addr, with the UART
      // streams showing `uart`. Checks the fetched instruction, the read data, the LED/display
      // outputs and the UART streams against the model; then the clock edge does the store, in the
      // DUT and in the model. Returns (fetched word, read data).
      def cycle(
          pc: Long,
          addr: Long,
          write: Boolean = false,
          data: Long = 0,
          mask: Int = 0,
          uart: UartView = UartView.idle,
          audioFree: Int = AudioStreams.depth,
          key: Option[Int] = None
      ): (Long, Long) = {
        dut.io.ibus.pc #= pc
        dut.io.dbus.addr #= addr
        dut.io.dbus.read #= !write
        dut.io.dbus.write #= write
        dut.io.dbus.wdata #= data
        dut.io.dbus.wmask #= mask
        dut.io.sw #= sw
        dut.io.btn #= btn
        dut.io.uartRx.valid #= uart.rx.isDefined
        dut.io.uartRx.payload #= uart.rx.fold(simRandom.nextInt(256): Int)(b => b) // don't-care when not valid
        dut.io.uartTx.ready #= uart.txReady
        dut.io.restarted #= uart.restarted
        dut.io.audioFree #= audioFree
        val keyLine = simRandom.nextInt(1 << 27) | 1L // any value; never 0
        KeyStreams.drive(dut.io, key)
        dut.io.keyLine #= keyLine
        val ms = simRandom.nextLong() & 0xffffffffL | 1L
        dut.io.ms #= ms
        sleep(7) // after the falling edge, at 5, where the RAM reads
        val inst = dut.io.ibus.inst.toLong
        val expectedInst = model.fetch(pc)
        assert(inst == expectedInst, f"$where: fetch at 0x$pc%08x: got 0x$inst%08x, expected 0x$expectedInst%08x")
        val rdata = dut.io.dbus.rdata.toLong
        val expectedData = model.read(addr, sw, btn, uart, audioFree, key, keyLine, ms)
        assert(
          rdata == expectedData,
          f"$where: read at 0x$addr%08x ($uart): got 0x$rdata%08x, expected 0x$expectedData%08x"
        )
        assert(dut.io.led.toLong == model.led, f"$where: led = 0x${dut.io.led.toLong}%04x, expected 0x${model.led}%04x")
        assert(dut.io.seg.toLong == model.seg, f"$where: seg = 0x${dut.io.seg.toLong}%08x, expected 0x${model.seg}%08x")
        UartStreams.check(dut.io, model.peripherals, addr, write, data, mask, f"$where: at 0x$addr%08x")
        AudioStreams.check(dut.io, model.peripherals, addr, write, data, mask, f"$where: at 0x$addr%08x")
        VgaStreams.check(dut.io, model.peripherals, addr, write, data, mask, f"$where: at 0x$addr%08x")
        KeyStreams.check(dut.io, model.peripherals, addr, write, f"$where: at 0x$addr%08x")
        cd.waitSampling()
        if (write) model.write(addr, data, mask)
        (inst, rdata)
      }
      def read(addr: Long): Long = cycle(0, addr)._2
      def write(addr: Long, data: Long, mask: Int = 0xf): Unit =
        cycle(0, addr, write = true, data = data, mask = mask)
      // The same address on both buses in one cycle: both must read the same word.
      def same(addr: Long): Long = {
        val (inst, rdata) = cycle(addr, addr)
        assert(inst == rdata, f"$where: 0x$addr%08x reads 0x$inst%08x on ibus but 0x$rdata%08x on dbus")
        inst
      }

      // Every ROM and RAM word, on both buses at once.
      def scanMemories(): Unit = {
        for (i <- 0 until romWords) same(i * 4L)
        for (i <- 0 until ramWords) same(ramBase + i * 4L)
      }

      // 1. The ROM holds the boot image, the RAM the program image, both padded with zeros;
      //    both buses read the same. The two low address bits are ignored.
      scanMemories()
      for (a <- Seq(1L, 2L, 3L, ramBase + 1, ramBase + 6, ramEnd - 1)) same(a)

      // 2. Stores to the ROM are ignored, whatever the mask; the ROM still reads the same on both buses.
      for (a <- Seq(0L, 4L, romBytes - 4L); mask <- Seq(0xf, 0x1, 0x8)) {
        write(a, 0xffffffffL, mask)
        same(a)
      }

      // 3. RAM byte masks: on a word holding 0x11223344, store 0xAABBCCDD with each of the 16 masks.
      for (mask <- 0 until 16) {
        val a = ramBase + 0x100 + 4 * mask
        write(a, 0x11223344L)
        write(a, 0xaabbccddL, mask)
        same(a)
      }
      // A load in the same cycle as a store to the same word sees the old value; so does a fetch.
      write(ramBase + 0x200, 0x01020304L)
      val (inst, rdata) = cycle(ramBase + 0x200, ramBase + 0x200, write = true, data = 0x05060708L, mask = 0xf)
      assert(inst == 0x01020304L && rdata == 0x01020304L, s"$where: read during store")
      // From the next cycle on, a fetch sees what was stored: this is what lets code written with
      // sw run. Every RAM word in turn, each fetched right after its store.
      for (i <- 0 until ramWords) {
        val a = ramBase + i * 4L
        val v = (0x5a000000L | i) ^ (i.toLong << 12)
        cycle(0, a, write = true, data = v, mask = 0xf)
        val (fetched, _) = cycle(a, 0)
        assert(fetched == v, f"$where: fetch of 0x$a%08x right after storing 0x$v%08x got 0x$fetched%08x")
      }
      // First and last word, and nothing just outside the RAM: no wrap-around.
      write(ramBase, 0xdeadbeefL)
      write(ramEnd - 4, 0xcafef00dL)
      for (a <- Seq(ramBase - 4, ramEnd, ramEnd + ramBytes - 4, ramBase + 0x10000)) {
        write(a, 0x12345678L)
        same(a)
      }
      same(ramBase)
      same(ramEnd - 4)

      // 4. Peripheral registers: they work on dbus, but a fetch at their addresses reads 0.
      sw = 0xa5
      btn = 0x15
      write(ledAddr, 0x0000beefL)
      write(segAddr, 0xb11924e1L)
      write(vgaScrollAddr, 0x13)
      for (a <- Peripherals.all) {
        val (fetched, loaded) = cycle(a, a, uart = UartView(rx = Some(0x42)), key = Some(0x1c))
        assert(fetched == 0, f"$where: a fetch at the peripheral register 0x$a%08x read 0x$fetched%08x")
        if (a != audioDataAddr) // write only: it always reads 0
          assert(loaded != 0, f"$where: the peripheral register 0x$a%08x reads 0 on dbus")
      }
      write(ledAddr, 0xffffffffL, 0x1) // low byte only
      write(ledAddr, 0xffffffffL, 0xc) // bytes 2 and 3 do not exist: no change
      write(swAddr, 0xffffffffL) // read only
      write(btnAddr, 0xffffffffL) // read only
      write(segAddr, 0x00ff00ffL, 0x5)
      for (a <- Seq(ledAddr, swAddr, segAddr, btnAddr)) read(a)
      for (v <- 0 until 32) {
        btn = v
        read(btnAddr)
      }
      UartStreams.directed((addr, write, data, mask, uart) => cycle(0, addr, write, data, mask, uart)._2)
      AudioStreams.directed((addr, write, data, mask, free) => cycle(0, addr, write, data, mask, audioFree = free)._2)
      VgaStreams.directed((addr, write, data, mask) => cycle(0, addr, write, data, mask)._2)
      KeyStreams.directed((addr, write, data, mask, key) => cycle(0, addr, write, data, mask, key = key)._2)
      assert(same(vgaTextBase) == 0, s"$where: the VGA text memory does not read 0")

      // 5. Unmapped addresses read 0 on both buses and ignore stores.
      val unmapped = Seq(
        romBytes.toLong,
        ramBase - 4,
        ramEnd,
        0x00020000L,
        0x7ffffffcL,
        0x80000000L,
        0xfffff7fcL,
        0xffff2000L,
        0xfffff830L,
        0xfffffffcL
      )
      for (a <- unmapped) {
        write(a, 0xffffffffL)
        assert(same(a) == 0, f"$where: unmapped 0x$a%08x does not read 0")
      }

      // 6. Random accesses over the whole map, both buses; now and then both on one address.
      def randomAddr(): Long = simRandom.nextInt(13) match {
        case 0 | 1                 => simRandom.nextInt(romWords) * 4L
        case 2 | 3 | 4 | 5 | 6 | 7 => ramBase + simRandom.nextInt(ramWords) * 4L
        case 8                     => Peripherals.all(simRandom.nextInt(Peripherals.all.size))
        case 9                     => 0xfffff800L + 4 * simRandom.nextInt(512) // peripheral page
        case 10                    => ramEnd + simRandom.nextInt(64) * 4L // just past the RAM
        case 11                    => VgaStreams.randomTextAddr()
        case _                     => simRandom.nextLong() & 0xfffffffcL
      }
      for (_ <- 0 until 20000) {
        if (simRandom.nextInt(50) == 0) sw = simRandom.nextInt(256)
        if (simRandom.nextInt(50) == 0) btn = simRandom.nextInt(32)
        val addr = randomAddr()
        cycle(
          pc = if (simRandom.nextInt(4) == 0) addr else randomAddr(),
          addr = addr,
          write = simRandom.nextBoolean(),
          data = simRandom.nextLong() & 0xffffffffL,
          mask = simRandom.nextInt(16),
          uart = UartStreams.randomView(),
          audioFree = AudioStreams.randomFree(),
          key = KeyStreams.randomKey()
        )
      }

      // 7. Every word still matches: no store went where it should not.
      scanMemories()

      println(s"UnifiedMemoryMapSim passed with $where")
    }
  }

  println("UnifiedMemoryMapSim passed")
}
