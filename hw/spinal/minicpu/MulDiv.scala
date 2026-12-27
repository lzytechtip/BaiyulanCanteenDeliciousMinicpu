package minicpu

import spinal.core._

case class MulDivPort() extends Bundle {
  val enable, start = in Bool ()
  val funct3 = in Bits (3 bits)
  val a, b = in Bits (32 bits)
  val busy, done = out Bool ()
  val result = out Bits (32 bits)
}

abstract class ArithmeticUnit extends Component { val io = MulDivPort() }

// Iterative RV32M. Accept a request on an enabled idle edge, perform 32
// one-bit steps, then hold the result until the next enabled edge.
// No combinational path from a forwarded operand through an entire operation.
case class MulDiv() extends ArithmeticUnit {
  val busy = RegInit(False)
  val done = RegInit(False)
  val count = Reg(UInt(5 bits))
  val work = Reg(UInt(64 bits))
  val operand = Reg(UInt(32 bits))
  val op = Reg(Bits(3 bits))
  val negative = Reg(Bool())
  val zeroDivisor = Reg(Bool())
  val dividend = Reg(Bits(32 bits))
  io.busy := busy
  io.done := done

  // MUL low bits are identical for signed and unsigned operands.
  val f = io.funct3
  val signA = io.a.msb && (f === B"001" || f === B"010" || f === B"100" || f === B"110")
  val signB = io.b.msb && (f === B"001" || f === B"100" || f === B"110")
  def negate(x: UInt): UInt = (~x) + 1
  val magA = signA ? negate(io.a.asUInt) | io.a.asUInt
  val magB = signB ? negate(io.b.asUInt) | io.b.asUInt

  // Multiply: the bottom bit selects the addend. Carry is retained across the shift.
  val lo = work(31 downto 0)
  val hi = work(63 downto 32)
  val sum = hi +^ (lo(0) ? operand | U(0, 32 bits))
  val productStep = (sum ## lo(31 downto 1)).asUInt

  // Restoring division: shift the dividend into the remainder from the MSB.
  // The extra subtraction bit is the borrow. Restore by selecting the old trial.
  val trial = work(62 downto 31)
  val difference = trial.resize(33) - operand.resize(33)
  val fits = !difference.msb
  val remainder = fits ? difference(31 downto 0) | trial
  val divisionStep = (remainder ## lo(30 downto 0) ## fits).asUInt

  when(io.enable) {
    when(busy) {
      work := op(2) ? divisionStep | productStep
      count := count + 1
      when(count === 31) {
        busy := False
        done := True
      }
    } elsewhen (done) {
      done := False
    } elsewhen (io.start) {
      busy := True
      count := 0
      op := f
      work := magA.resize(64)
      operand := magB
      dividend := io.a
      zeroDivisor := io.b === 0
      negative := (f(2) && f(1)) ? signA | (signA ^ signB)
    }
  }

  // Negate the whole product before selecting its high half. For division,
  // INT_MIN divided by -1 already has the required wrapped 32-bit magnitude.
  val product = negative ? negate(work) | work
  val magnitude = op(1) ? hi | lo
  val signedResult = negative ? negate(magnitude) | magnitude
  io.result := (op === B"000") ? lo.asBits | product(63 downto 32).asBits
  when(op(2)) {
    io.result := signedResult.asBits
    when(zeroDivisor) { io.result := op(1) ? dividend | B"32'hffffffff" }
  }
}
