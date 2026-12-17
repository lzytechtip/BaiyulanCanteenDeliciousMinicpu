# BaiyulanCanteenDeliciousMinicpu

用 [SpinalHDL](https://github.com/SpinalHDL/SpinalHDL) 写的 miniCPU 课程项目。

[单周期 CPU](hw/spinal/cpu/Cpu.scala) 支持课程要求的 13 条 RV32I 指令。运行 `bash sim/cpu/test.sh` 做 Verilator 自测，详见 [CPU 接口和复跑说明](sim/cpu/README.md)。

独立的斐波那契数计算器演示 SpinalHDL 和 FPGA 综合流程，目标板是 EGo1 开发板（Xilinx Artix-7 `xc7a35tcsg324-1`）。

## 目录结构

```
hw/
├── spinal/
│   ├── cpu/Cpu.scala         单周期 CPU 和 Verilog 生成入口
│   ├── fibcalculator/        斐波那契计算器
│   │   ├── FibCalculator.scala      计算器本体
│   │   ├── FibModel.scala           参考模型（仿真用）
│   │   ├── FibCalculatorSim.scala   计算器仿真
│   │   ├── FibTop.scala             EGo1 板级顶层（开关、LED、数码管）
│   │   └── FibTopSim.scala          板级顶层仿真
│   └── initial/              SpinalHDL 模板自带的示例，留作参考
├── vivado/fibcalculator/     上板用的文件
│   ├── FibTop.xdc                   EGo1 引脚约束
│   ├── FibTop_tb.v                  Vivado 仿真用的 Verilog testbench
│   ├── build.tcl                    命令行综合、实现、生成比特流
│   └── program.tcl                  命令行下载到板子
└── gen/                      生成的 Verilog（不提交）
reference/
├── EGo1.xdc                  EGo1 官方引脚约束（包含板上所有外设）
└── Ego1_UserManual_v2.2.pdf  EGo1 用户手册
```

`hw/spinal/` 下每个文件夹是一个独立的 sbt 子项目，名字和文件夹名、Scala 的 package 名相同。

## 环境

| 工具 | 用途 |
|---|---|
| JDK（本地用 17）和 [sbt](https://www.scala-sbt.org/) | 编译 SpinalHDL、生成 Verilog |
| [Verilator](https://www.veripool.org/verilator/) | SpinalHDL 仿真 |
| Vivado | 综合、实现、下载到板子 |
| GTKWave 或 Surfer（可选） | 看仿真波形 |

仓库里也有 mill 的配置 `build.sc`，但平时用的是 sbt。

## 斐波那契计算器

```
num ──(8 位)──▶ ┌───────────────┐ ──(32 位)──▶ fibresult
                │ FibCalculator │ ──────────▶ done
                └───────────────┘
```

- 每个时钟周期向前算一项，`fibresult` 最终等于 fib(`num`)，此时 `done` 为高。
- `num` 变大时，从当前结果继续往后算；`num` 变小时，从 0 重新开始。
- 结果是 32 位，fib(47) = `0xB11924E1` 是最后一个不溢出的值，更大的 `num` 得到的是对 2³² 取模的结果。

### 仿真

```sh
sbt "fibcalculator/runMain fibcalculator.FibCalculatorSim"   # 计算器本体，和 FibModel 逐周期比对
sbt "fibcalculator/runMain fibcalculator.FibTopSim"          # 板级顶层：数码管扫描、LED、慢速模式
```

波形保存在 `simWorkspace/<模块名>/test/wave.fst`。

### 生成 Verilog

```sh
sbt "fibcalculator/runMain fibcalculator.FibTopVerilog"      # → hw/gen/fibcalculator/FibTop.v
```

## 上板（EGo1）

### 用 Vivado 图形界面

1. 新建 **RTL Project**，器件选 `xc7a35tcsg324-1`。
2. Design Sources 加入 `hw/gen/fibcalculator/FibTop.v`，Constraints 加入 `hw/vivado/fibcalculator/FibTop.xdc`。
3. 依次运行 Run Synthesis → Run Implementation → Generate Bitstream。
4. Open Hardware Manager → Open Target → Auto Connect → Program Device。

在 Vivado 里仿真：把 `FibTop_tb.v` 加到 **Simulation Sources**，运行 Run Behavioral Simulation，再点 **Run All**，Tcl Console 会打印 `FibTop_tb PASSED`。

改了 Scala 代码后，要重新生成 Verilog。如果建工程时勾选了"复制源文件到工程"，还要在 Vivado 里重新添加 `FibTop.v`。

### 用命令行

```sh
vivado -mode batch -source hw/vivado/fibcalculator/build.tcl     # 输出在 hw/vivado/fibcalculator/build/
vivado -mode batch -source hw/vivado/fibcalculator/program.tcl   # 下载 FibTop.bit
```

`build.tcl` 会输出时序报告和资源报告；如果时序不满足（WNS < 0），脚本会直接报错退出。它还会生成 `FibTop.bin`，可以烧进板载 SPI Flash，这样掉电后程序也不会丢。

### 板上操作

| 板上资源 | 作用 |
|---|---|
| 8 个拨码开关 | 输入 `num`，位序和官方 EGo1.xdc 一致：`sw[0]`（P5 引脚）是最低位 |
| 8 位数码管 | 十六进制显示 fib(`num`) |
| LED 0–7 | 显示 `num` |
| LED 15 | `done` |
| DIP 开关第 1 位 | 慢速模式：每秒只算 4 步，能看到数字逐项递推 |

没有用复位键：下载比特流时寄存器就带有初值，而且 `num` 变小时计算器会自动从头开始。

验证用的数值：

| 开关 `sw[7]`…`sw[0]` | num | 数码管显示 |
|---|---|---|
| `00001010` | 10 | `00000037` |
| `00010100` | 20 | `00001A6D` |
| `00101111` | 47 | `B11924E1` |
