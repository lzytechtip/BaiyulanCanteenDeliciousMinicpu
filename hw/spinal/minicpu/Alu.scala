package minicpu

import spinal.core._

// The operations the ALU can do. The 13 instructions only need these five.
object AluOp extends SpinalEnum {
  val ADD, SUB, AND, OR, SLT = newElement()
}

// Arithmetic logic unit. Purely combinational: result = a op b in the same cycle.
// Add and subtract wrap around modulo 2^32, like RISC-V requires (no overflow trap).
case class Alu() extends Component {
  val io = new Bundle {
    val op = in(AluOp())
    val a = in Bits (32 bits)
    val b = in Bits (32 bits)
    val result = out Bits (32 bits)
  }

  switch(io.op) {
    is(AluOp.ADD) { io.result := (io.a.asUInt + io.b.asUInt).asBits }
    is(AluOp.SUB) { io.result := (io.a.asUInt - io.b.asUInt).asBits }
    is(AluOp.AND) { io.result := io.a & io.b }
    is(AluOp.OR) { io.result := io.a | io.b }
    // Set if less than: 1 when a < b as signed (two's complement) numbers, else 0.
    is(AluOp.SLT) { io.result := B(0, 31 bits) ## (io.a.asSInt < io.b.asSInt) }
  }
}
