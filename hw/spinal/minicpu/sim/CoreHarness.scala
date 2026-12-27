package minicpu

import spinal.core._
import spinal.core.sim._

// The test circuit around the core, like the course's Logisim TOP: Core + IMEM + DMEM.
// In unified mode both ports share one array for self-modifying code.
// The testbench loads IMEM and initializes DMEM (zero unless a test image is provided)
// before each run, so one compiled simulation runs any number of programs.
//
//   IMEM: 1024 words (4 KiB) at 0x000-0xFFF, read combinationally at pc
//   DMEM: 1024 words (4 KiB) at 0x000-0xFFF, read combinationally, written per byte at the
//         rising clock edge. Addresses wrap around every 4 KiB (only bits 11..2 are used).
case class CoreHarness(
    pipeline: Boolean = false,
    extended: Boolean = false,
    machine: Boolean = false,
    fast: Boolean = false,
    unified: Boolean = false
) extends Component {
  val io = new Bundle {
    val stall = in Bool ()
    val irq = if (machine) in Bits (3 bits) else null
    val commit = out(Commit())
    // A copy of the core's data bus, so the testbench can watch every load and store.
    val dbus = out(DBus())
  }

  require(pipeline || (!extended && !machine && !fast))
  val core: Component with CorePorts = if (pipeline) PipelineCore(extended, machine, fast) else Core()
  core match {
    case p: PipelineCore =>
      if (machine) {
        p.irq := io.irq
      }
      if (machine || fast) p.holdEx.simPublic()
      p.miss.simPublic()
      p.branch.simPublic()
      if (fast) p.storeBypass.simPublic()
      p.id.simPublic()
      p.ex.simPublic()
      p.mem.simPublic()
      p.pc.simPublic()
      p.loadUse.simPublic()
      p.flush.simPublic()
    case _ =>
  }
  core.io.stall := io.stall
  io.commit := core.io.commit
  io.dbus := core.io.dbus

  val imem = Mem(Bits(32 bits), 1024)
  imem.simPublic()
  core.io.ibus.inst := imem.readAsync(core.io.ibus.pc(11 downto 2), writeFirst)

  val dmem = if (unified) imem else Mem(Bits(32 bits), 1024)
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
