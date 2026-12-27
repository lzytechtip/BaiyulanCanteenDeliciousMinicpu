package minicpu

import java.io.File
import spinal.core.sim._
import scala.language.reflectiveCalls

// Identical GCC binaries on A4 and A5. No external stalls in timed runs.
// Each benchmark is also checked against CoreModel and a known signature.
object BenchmarkSim extends App {
  def program(name: String, body: String, data: Map[Int, Long] = Map.empty): TestProgram = {
    val file = MachinePrograms.source("bench_" + name, body.stripMargin)
    val expected = Expectation.parse(new File(Program.swDir, s"$file.S"))
    require(expected.nonEmpty)
    TestProgram(name, Program.build(file), expected, initial = data)
  }
  val fib = program(
    "fib",
    """
    |# expect: x1 = 102334155
    |li x1,0
    |li x2,1
    |li x3,40
    |loop: add x4,x1,x2
    |mv x1,x2
    |mv x2,x4
    |addi x3,x3,-1
    |bnez x3,loop
    |sw x1,0(x0)
    |"""
  )
  val copyWords = (0 until 128).map(i => i -> (17L * i + 1)).toMap
  val copy = program(
    "copy",
    """
    |# expect: mem[1020] = 2160
    |li x1,0
    |li x2,512
    |loop: lw x3,0(x1)
    |sw x3,512(x1)
    |addi x1,x1,4
    |bne x1,x2,loop
    |""",
    copyWords
  )
  val gcd = program(
    "gcd",
    """
    |# expect: x1 = 1
    |li x1,832040
    |li x2,514229
    |loop: divu x4,x1,x2
    |remu x3,x1,x2
    |mv x1,x2
    |mv x2,x3
    |bnez x2,loop
    |"""
  )
  // A and B are both row-major matrices containing 1 through 16.
  val matrices = (0 until 32).map(i => i -> (1L + (i % 16))).toMap
  val matrix = program(
    "mat4",
    """
    |# expect: mem[128] = 90
    |# expect: mem[188] = 600
    |li x1,0
    |li x2,128
    |li x3,64
    |row: li x4,64
    |col: mv x5,x1
    |mv x6,x4
    |li x7,4
    |li x8,0
    |dot: lw x9,0(x5)
    |lw x10,0(x6)
    |addi x5,x5,4
    |mul x11,x9,x10
    |add x8,x8,x11
    |addi x6,x6,16
    |addi x7,x7,-1
    |bnez x7,dot
    |sw x8,0(x2)
    |addi x2,x2,4
    |addi x4,x4,4
    |li x12,80
    |bne x4,x12,col
    |addi x1,x1,16
    |bne x1,x3,row
    |""",
    matrices
  )
  // Recursive Lomuto partition with duplicates and negative numbers.
  val input = Vector(6, -9, 2, 8, 3, 6, 1, -2, 21, 10, 4, 0)
  val sorted = input.sorted.zipWithIndex.map { case (v, i) => s"# expect: mem[${4 * i}] = $v" }.mkString("\n")
  val sort = program(
    "quick",
    sorted + "\n" + """
    |li sp,2048
    |li a0,0
    |li a1,44
    |jal ra,sort
    |j finish
    |sort: bge a0,a1,done
    |addi sp,sp,-16
    |sw ra,0(sp)
    |sw a1,4(sp)
    |mv t0,a0
    |mv t1,a0
    |lw t2,0(a1)
    |loop: lw t3,0(t1)
    |bge t3,t2,skip
    |lw t4,0(t0)
    |sw t4,0(t1)
    |sw t3,0(t0)
    |addi t0,t0,4
    |skip: addi t1,t1,4
    |blt t1,a1,loop
    |lw t4,0(t0)
    |sw t4,0(a1)
    |sw t2,0(t0)
    |sw t0,8(sp)
    |addi a1,t0,-4
    |jal ra,sort
    |lw a0,8(sp)
    |lw a1,4(sp)
    |addi a0,a0,4
    |jal ra,sort
    |lw ra,0(sp)
    |addi sp,sp,16
    |done: ret
    |finish:
    |""",
    input.zipWithIndex.map { case (v, i) => i -> (v.toLong & 0xffffffffL) }.toMap
  )
  // Load-to-address must still stall. Bypass raw payloads before byte lane selection.
  val lanes = program(
    "lanes",
    """
    |# expect: mem[8] = 0xfedcdc00
    |# expect: mem[64] = 64
    |lw x1,0(x0)
    |sw x1,0(x1)
    |lh x2,4(x0)
    |sh x2,10(x0)
    |lb x2,4(x0)
    |sb x2,9(x0)
    |lw x0,4(x0)
    |sw x0,12(x0)
    |""",
    Map(0 -> 64L, 1 -> 0x8001fedcL)
  )
  // Branches at 8 and 264 share a counter. The second must recover
  // from a taken prediction without allowing the wrong-path store.
  val alias = program(
    "alias",
    """
    |# expect: x2 = 9
    |# expect: mem[0] = 0
    |li x1,8
    |again: addi x1,x1,-1
    |bnez x1,again
    |j next
    |.org 264
    |next: bne x0,x0,wrong
    |li x2,9
    |j end
    |wrong: sw x2,0(x0)
    |mul x2,x2,x2
    |end:
    |"""
  )
  val cases = Seq(fib, copy, gcd, matrix, sort)
  val base = scala.collection.mutable.Map.empty[String, (Int, Int)]
  for (fast <- Seq(false, true)) {
    val label = if (fast) "A5" else "A4"
    Config.sim.compile(CoreHarness(pipeline = true, extended = true, machine = !fast, fast = fast)).doSim(seed = 42) {
      dut =>
        if (!fast) dut.io.irq #= 0
        dut.io.stall #= true
        dut.clockDomain.forkStimulus(10)
        dut.clockDomain.waitSampling()
        val bench = new CoreBench(dut, 20000, 0xdeadbeefL)
        if (fast) {
          for (stall <- Seq(0, 15, 50)) {
            val dep = bench.run(lanes.copy(stallPercent = stall))
            assert(dep.hazards == 1 && dep.bypasses == 2)
            val shared = bench.run(alias.copy(stallPercent = stall))
            assert(shared.misses == 3 && shared.operations == 0)
          }
          println("A5 store lanes, base dependencies and BHT alias recovery passed")
        }
        for (p <- cases) {
          val r = bench.run(p)
          val cpi = r.cycles.toDouble / r.instructions
          val accuracy = 100.0 * (r.branches - r.misses) / r.branches
          val avg = if (r.operations == 0) 0.0 else r.waits.toDouble / r.operations
          if (!fast) base(p.name) = (r.instructions, r.cycles)
          val (count, cycles) = base(p.name)
          assert(r.instructions == count)
          val speed = cycles.toDouble / r.cycles
          println(
            f"BENCH $label ${p.name} N=$count cycles=${r.cycles} CPI=$cpi%.3f IPC=${1 / cpi}%.3f accuracy=$accuracy%.2f%% misses=${r.misses}/${r.branches} loadUse=${r.hazards} storeBypass=${r.bypasses} flush=${r.flushes} Mwait=$avg%.2f speed=$speed%.3f"
          )
          if (fast) {
            if (p == copy) assert(r.hazards == 0 && r.bypasses == 128)
            if (p == fib) assert(r.misses == 2)
            if (p == matrix) assert(r.waits == 64 * 17)
            if (p == gcd) assert(r.waits <= 9 * r.operations)
            bench.run(p.copy(stallPercent = 30))
          }
        }
    }
  }
  println("BenchmarkSim passed: five A4/A5 comparisons")
}
