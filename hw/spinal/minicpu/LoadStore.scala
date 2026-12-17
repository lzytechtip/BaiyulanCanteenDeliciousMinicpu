package minicpu

import spinal.core._

// The bus returns a whole aligned word. Byte lanes are numbered from the LSB.
// Inputs follow the system's natural-alignment convention (no split transfers).
class LoadStore(bus: DBus, f3: Bits, data: Bits, extended: Boolean) extends Area {
  val loaded = Bits(32 bits)
  val mask = Bits(4 bits)
  loaded := bus.rdata
  mask := B"1111"
  bus.wdata := data
  if (extended) {
    val lane = bus.addr(1 downto 0)
    val byte = bus.rdata.subdivideIn(8 bits)(lane)
    val half = bus.rdata.subdivideIn(16 bits)(lane(1).asUInt)
    def extend(x: Bits): Bits = f3(2) ? x.resize(32) | x.asSInt.resize(32).asBits
    switch(f3(1 downto 0)) {
      is(B"00") {
        loaded := extend(byte)
        mask := (B"0001" |<< lane)
        bus.wdata := data(7 downto 0) #* 4
      }
      is(B"01") {
        loaded := extend(half)
        mask := lane(1) ? B"1100" | B"0011"
        bus.wdata := data(15 downto 0) #* 2
      }
    }
  }
  bus.wmask := bus.write ? mask | B"0000"
}
