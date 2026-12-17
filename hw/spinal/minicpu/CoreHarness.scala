package minicpu

import spinal.core._
import spinal.core.sim._

// The test circuit around the core, like the course's Logisim TOP: Core + IMEM + DMEM.
// The program is plugged in from outside: the testbench writes it into IMEM (and clears DMEM)
// before each run, so one compiled simulation runs any number of programs.
//
//   IMEM: 1024 words (4 KiB) at 0x000-0xFFF, read combinationally at pc
//   DMEM: 1024 words (4 KiB) at 0x000-0xFFF, read combinationally, written per byte at the
//         rising clock edge. Addresses wrap around every 4 KiB (only bits 11..2 are used).
case class CoreHarness() extends Component {
  val io = new Bundle {
    val stall = in Bool ()
    val commit = out(Commit())
    // A copy of the core's data bus, so the testbench can watch every load and store.
    val dbus = out(DBus())
  }

  val core = Core()
  core.io.stall := io.stall
  io.commit := core.io.commit
  io.dbus := core.io.dbus

  val imem = Mem(Bits(32 bits), 1024)
  imem.simPublic()
  core.io.ibus.inst := imem.readAsync(core.io.ibus.pc(11 downto 2), writeFirst)

  val dmem = Mem(Bits(32 bits), 1024)
  dmem.simPublic()
  val dmemIndex = core.io.dbus.addr(11 downto 2)
  core.io.dbus.rdata := dmem.readAsync(dmemIndex, writeFirst)
  dmem.write(
    address = dmemIndex,
    data = core.io.dbus.wdata,
    enable = core.io.dbus.write,
    mask = core.io.dbus.wmask
  )
}
