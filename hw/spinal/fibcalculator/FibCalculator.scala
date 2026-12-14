package fibcalculator

import spinal.core._

case class FibCalculator() extends Component {
  val io = new Bundle {
    val num = in UInt (8 bits)
    val fibresult = out UInt (32 bits)
    val done = out Bool ()
  }

  val counter = Reg(UInt(8 bits)) init 0
  val fib0 = Reg(UInt(32 bits)) init 0
  val fib1 = Reg(UInt(32 bits)) init 1

  when(io.num > counter) {
    counter := counter + 1
    fib0 := fib1
    fib1 := fib0 + fib1
  }
  when(io.num < counter) {
    counter := 0
    fib0 := 0
    fib1 := 1
  }

  io.fibresult := fib0
  io.done := counter === io.num
}

object FibCalculatorVerilog extends App {
  Config.spinal.generateVerilog(FibCalculator())
}

object FibCalculatorVhdl extends App {
  Config.spinal.generateVhdl(FibCalculator())
}
