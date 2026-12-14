`timescale 1ns/1ps

// Vivado simulation testbench for FibTop.
// Add it under Simulation Sources (not Design Sources), then Run Behavioral Simulation.
// The whole test takes about 19 us of simulated time: click "Run All" to run it to the end.
module FibTop_tb;
  reg        clk  = 0;
  reg  [7:0] sw   = 0;
  reg        slow = 0;
  wire [15:0] led;
  wire [7:0]  seg0, seg1, an;

  FibTop dut (
    .clk(clk), .sw(sw), .slow(slow),
    .led(led), .seg0(seg0), .seg1(seg1), .an(an)
  );

  always #5 clk = ~clk; // 10 ns period = 100 MHz, like the board

  // The calculator's result before it goes to the display (a signal inside FibTop).
  wire [31:0] result = dut.sys_calc_fib_io_fibresult;
  wire        done   = led[15];

  integer errors = 0;

  // Set the switches to n, wait 300 clock cycles (enough for any n), check the result.
  task check(input [7:0] n, input [31:0] expected);
    begin
      sw = n;
      #3000;
      if (result !== expected || done !== 1'b1 || led[7:0] !== n) begin
        $display("FAIL num=%0d: result=%h expected=%h done=%b", n, result, expected, done);
        errors = errors + 1;
      end else begin
        $display("ok   num=%0d: result=%h", n, result);
      end
    end
  endtask

  initial begin
    #100;
    check(0,  32'h00000000);
    check(1,  32'h00000001);
    check(10, 32'h00000037);
    check(20, 32'h00001A6D);
    check(47, 32'hB11924E1);
    check(3,  32'h00000002); // smaller than before: the calculator restarts from 0
    if (errors == 0) $display("FibTop_tb PASSED");
    else             $display("FibTop_tb FAILED: %0d errors", errors);
    $finish;
  end
endmodule
