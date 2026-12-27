package minicpu

import spinal.core._
import spinal.lib.OHToUInt

// One radix-4 digit per enabled cycle. The output is held until acknowledged.
// A completed division keeps both magnitudes for a matching DIV/REM pair.
case class FastMulDiv() extends ArithmeticUnit {
  val busy, done, cached = RegInit(False)
  val step = Reg(UInt(4 bits))
  val op = Reg(Bits(3 bits))
  val lhs, rhs = Reg(Bits(32 bits))
  val work = Reg(UInt(64 bits))
  val lo = work(31 downto 0)
  val hi = work(63 downto 32)
  val f = io.funct3
  def neg(x: UInt) = (~x) + 1
  val signed = !f(0)
  val a = (signed && io.a.msb) ? neg(io.a.asUInt) | io.a.asUInt
  val b = (signed && io.b.msb) ? neg(io.b.asUInt) | io.b.asUInt

  // Modified Booth. Recode B as signed; for MULHU/MULHSU a negative B
  // needs an initial A << 32 correction. MUL discards the high half.
  val multiplier = Reg(Bits(33 bits))
  val multiplicand = Reg(UInt(64 bits))
  val digit = multiplier(2 downto 0)
  val addend = UInt(64 bits)
  addend := multiplicand
  switch(digit) {
    is(B"000", B"111") { addend := 0 }
    is(B"011", B"100") { addend := multiplicand |<< 1 }
  }
  val productStep = digit.msb ? (work - addend) | (work + addend)

  // Trial subtraction in parallel. The next partial remainder is at most
  // four times the divisor minus one; the top subtraction bit marks borrow.
  val divisor = Reg(UInt(32 bits))
  val triple = Reg(UInt(34 bits))
  val trial = work(61 downto 30).resize(35)
  val d1 = trial - divisor.resize(35)
  val d2 = trial - (divisor << 1).resize(35)
  val d3 = trial - triple.resize(35)
  val rem = !d3.msb ? d3 | (!d2.msb ? d2 | (!d1.msb ? d1 | trial))
  val q = !d3.msb ? U(3, 2 bits) | (!d2.msb ? U(2, 2 bits) | (!d1.msb ? U(1, 2 bits) | U(0, 2 bits)))
  val divisionStep = (rem(31 downto 0) ## lo(29 downto 0) ## q).asUInt
  val hit = cached && lhs === io.a && rhs === io.b && op(0) === f(0)
  val mask = b - 1
  val power = b =/= 0 && (b & mask) === 0
  val shortcut = hit || b === 0 || power || a < b
  val shift = OHToUInt(b.asBits)
  when(io.enable) {
    when(busy) {
      work := op(2) ? divisionStep | productStep
      multiplier := multiplier |>> 2
      multiplicand := multiplicand |<< 2
      step := step + 1
      when(step === 15) {
        busy := False
        done := True
        cached := op(2)
      }
    } elsewhen (done) {
      done := False
    } elsewhen (io.start) {
      op := f
      lhs := io.a
      rhs := io.b
      step := 0
      cached := f(2) && shortcut
      done := f(2) && shortcut
      busy := !(f(2) && shortcut)
      when(f(2)) {
        divisor := b
        triple := b.resize(34) + (b << 1).resize(34)
        when(!hit) {
          when(b === 0 || a < b) {
            work := (a ## B(0, 32 bits)).asUInt
          } elsewhen (power) {
            work := ((a & mask) ## (a |>> shift)).asUInt
          } otherwise {
            work := a.resize(64)
          }
        }
      } otherwise {
        multiplier := io.b ## False
        multiplicand := (f(0) && f(1)) ? io.a.asUInt.resize(64) | io.a.asSInt.resize(64).asUInt
        work := (f(1) && io.b.msb) ? (io.a ## B(0, 32 bits)).asUInt | U(0, 64 bits)
      }
    }
  }
  val magnitude = op(1) ? hi | lo
  val negative = !op(0) && (lhs.msb ^ (!op(1) && rhs.msb))
  io.result := (op === B"000") ? lo.asBits | hi.asBits
  when(op(2)) {
    io.result := (negative ? neg(magnitude) | magnitude).asBits
    when(rhs === 0) { io.result := op(1) ? lhs | B"32'hffffffff" }
  }
  io.busy := busy
  io.done := done
}
