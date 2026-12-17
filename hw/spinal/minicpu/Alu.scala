package minicpu

import spinal.core._

// The operations the ALU can do. The single-cycle core uses the first five.
object AluOp extends SpinalEnum {
  val ADD, SUB, AND, OR, SLT, XOR, SLTU, SLL, SRL, SRA = newElement()
}

// Arithmetic logic unit. Purely combinational: result = a op b in the same cycle.
// Add and subtract wrap around modulo 2^32, like RISC-V requires (no overflow trap).
case class Alu(extended: Boolean = false) extends Component {
  val io = new Bundle {
    val op = in(AluOp())
    val a = in Bits (32 bits)
    val b = in Bits (32 bits)
    val result = out Bits (32 bits)
  }

  val amount = io.b(4 downto 0).asUInt
  switch(io.op) {
    is(AluOp.ADD) { io.result := (io.a.asUInt + io.b.asUInt).asBits }
    is(AluOp.SUB) { io.result := (io.a.asUInt - io.b.asUInt).asBits }
    is(AluOp.AND) { io.result := io.a & io.b }
    is(AluOp.OR) { io.result := io.a | io.b }
    is(AluOp.SLT) { io.result := B(0, 31 bits) ## (io.a.asSInt < io.b.asSInt) }
    if (extended) {
      is(AluOp.XOR) { io.result := io.a ^ io.b }
      is(AluOp.SLTU) { io.result := (io.a.asUInt < io.b.asUInt).asBits.resize(32) }
      is(AluOp.SLL) { io.result := io.a |<< amount }
      is(AluOp.SRL) { io.result := io.a |>> amount }
      is(AluOp.SRA) { io.result := (io.a.asSInt >> amount).asBits }
    } else {
      default { io.result := 0 }
    }
  }
}
