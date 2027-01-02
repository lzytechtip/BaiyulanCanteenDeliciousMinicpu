package soc

import spinal.core._
import spinal.core.sim._

import scala.collection.mutable
import scala.util.Random

// The PC's side of the shell's music player in simulation: what sw/host/music.py does, on the pins. The protocol
// is described in sw/player/stream.h. Used by BoardTopSim.
//
//   rxd       the board's uart_rxd, driven here
//   received  the bytes the board sends, filled by UartSerial.monitor
//   bitTime   one bit, in simulation time units
//   songs     titles and samples, a whole number of blocks each
//   damaged   (song, block) -> byte of the answer that is lost (true) or changed (false), the first time
class MusicPc(
    rxd: Bool,
    received: mutable.Queue[Int],
    bitTime: Long,
    songs: Seq[(String, IndexedSeq[Int])],
    damaged: Map[(Int, Int), (Int, Boolean)] = Map.empty
) {
  import MusicPc._

  // Requests are thrown away until this is set, as if the script did not run.
  var running = false
  // The blocks asked for while it was running, in order.
  val asked = mutable.ArrayBuffer[(Int, Int)]()

  private val list = songs
    .flatMap { case (title, samples) =>
      Seq(samples.size / blockSize % 256, samples.size / blockSize / 256) ++ title.map(_.toInt).padTo(30, 0)
    }
    .padTo(2 * blockSize, 0)

  private def answer(song: Int, block: Int): Seq[Int] = {
    val samples = if (song == listSong) list else songs(song)._2
    val data = samples.slice(block * blockSize, (block + 1) * blockSize)
    assert(data.size == blockSize, s"the board asked for block $block of song $song, which does not exist")
    val sums = data.scanLeft(0)((a, x) => (a + x) % 256).tail
    Seq('S'.toInt, song, block % 256, block / 256) ++ data ++ Seq(sums.last, sums.sum % 256)
  }

  fork {
    while (true) {
      while (received.size < 5) sleep(bitTime)
      val r = Seq.fill(5)(received.dequeue())
      assert(r.head == 'R' && r.sum % 256 == 255, s"the board sent $r, which is no request")
      val (song, block) = (r(1), r(2) + 256 * r(3))
      if (running) {
        val good = answer(song, block)
        val bytes = damaged.get((song, block)) match {
          case Some((i, true)) if !asked.contains((song, block))  => good.patch(i, Nil, 1)
          case Some((i, false)) if !asked.contains((song, block)) => good.updated(i, good(i) ^ 0x10)
          case _                                                  => good
        }
        asked += ((song, block))
        for (b <- bytes) UartSerial.send(rxd, b, bitTime)
      }
    }
  }
}

object MusicPc {
  val blockSize = 256
  val listSong = 255

  // Random samples, each far enough from the one before to be told from it on the audio pin at a low volume.
  def noise(blocks: Int, seed: Int): IndexedSeq[Int] = {
    val random = new Random(seed)
    Iterator
      .iterate(1 + random.nextInt(255)) { last =>
        Iterator.continually(1 + random.nextInt(255)).find(x => math.abs(x - last) >= 16).get
      }
      .take(blocks * blockSize)
      .toIndexedSeq
  }
  def sine(blocks: Int, hz: Double, amplitude: Int): IndexedSeq[Int] =
    (0 until blocks * blockSize).map(i => 128 + math.round(amplitude * math.sin(2 * math.Pi * hz * i / 8000)).toInt)

  // What the audio pin shows for a sample at a volume from 0 to 16.
  def level(sample: Int, volume: Int): Int = 128 + Math.floorDiv((sample - 128) * volume + 8, 16)
}
