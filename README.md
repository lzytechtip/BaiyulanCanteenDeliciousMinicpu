# BaiyulanCanteenDeliciousMinicpu

用 [SpinalHDL](https://github.com/SpinalHDL/SpinalHDL) 从零写一颗 **miniCPU**，跑在 EGo1 开发板（Xilinx Artix-7 `xc7a35tcsg324-1`）上。

热身项目**斐波那契计算器**已经上板跑通：SpinalHDL → Verilog → Vivado → EGo1，整条工具链都打通了。接下来全力攻 CPU。

## 愿景

> **第一步**：拨动 EGo1 上的开关，我们自己的 CPU 把斐波那契数一项项算到数码管上。同样一个斐波那契，今天是一块专用电路，明天是跑在自己 CPU 上的程序。
>
> **终点**：**白玉兰电脑**。上电，VGA 屏幕上打出 `Baiyulan BIOS v0.1`，从 SD 卡启动，用键盘敲 `ls` 列出文件。

## 架构

指令集是 RISC-V RV32I。整个系统分三层，一层包一层：

```
┌──────────────────────────── BoardTop ─────────────────────────────┐
│  100 MHz 时钟、引脚、开关同步                                        │
│  ┌──────────────────────────── SoC ────────────────────────────┐  │
│  │  ┌──────────┐  取指   ┌────────────┐                          │  │
│  │  │          │ ──────▶ │ 指令存储器  │                          │  │
│  │  │   Core   │         └────────────┘                          │  │
│  │  │ (CPU 核) │  读写   ┌──────────┐ ──▶ 数据存储器              │  │
│  │  │          │ ──────▶ │ 地址译码  │ ──▶ 开关 / LED / 数码管     │  │
│  │  └──────────┘         └──────────┘ ──▶ UART / VGA / SD 卡 ...  │  │
│  └──────────────────────────────────────────────────────────────┘  │
└────────────────────────────────────────────────────────────────────┘
```

- **Core**：只管执行指令，对外只有取指和读写数据两组接口，不知道板子上有什么。
- **SoC**：把 Core、存储器和外设接起来。地址译码按地址把读写分给各个部件，外设都是**内存映射**（MMIO）的：程序往 LED 的地址 `sw` 就能点灯，从开关的地址 `lw` 就能读开关。
- **BoardTop**：和 `FibTop` 同一个角色，只负责接线。

## 路线图

两条线并行推进：**A 线**做 CPU 核，**B 线**做核以外的一切（SoC + BoardTop）。两条线在里程碑处汇合。

整体目标：**跑通 RISC-V GCC 工具链**。从第一个测试程序起，程序都用 GCC 工具链（`riscv64-unknown-elf-gcc -march=rv32i -mabi=ilp32`）汇编、链接，再导出机器码装进指令存储器，不手工编码指令。

### 课程要求

- 寄存器 `x0` 恒为 0，向它写入无效。
- `lw` 与 `sw` 的访存地址都按 4 字节对齐。
- B 型和 J 型立即数的最低位隐含为 0，表示相对于当前指令 PC 的字节偏移量。
- 测试程序统一以 `.word 0x00100073`（即 `ebreak` 的编码）结尾，测试电路检测到这条指令就自动停机；CPU 本身不需要实现 `ebreak`。我们自己的仿真测试也照这个约定停机。

### 两条线的契约

开工前两人一起定下来，之后改动要两边都同意：

- **Core 接口**：取指和读写数据各有哪些信号、复位后 PC 从哪里开始。有一个要先想清楚的问题：单周期 CPU 希望读存储器当拍就出结果，而 FPGA 的 BRAM 要晚一拍才出数据。
- **地址表**：存储器和每个外设各占哪段地址。基础指令里没有 `lui`，只能靠 `x0` 加 12 位立即数直接寻址，所以外设的地址要放在 `0xFFFF_F800` 之后，用 `lw t0, -2048(x0)` 这样的指令就能访问。
- **链接脚本**：GCC 链接时用的代码段、数据段起始地址，要和地址表一致。

### A 线：CPU 核

| 阶段 | 内容 | 状态 |
|---|---|---|
| A0. 契约 | 和 B 线一起定 Core 接口 | 🚧 下一步 |
| A1. 基础指令 | 课程基础分要求的 13 条：`add` `sub` `and` `or` `slt` `addi` `andi` `ori` `slti` `lw` `sw` `bne` `jal`，单周期实现 | ⏳ |
| A2. 流水线 | 用这 13 条指令做成五级流水线，处理数据冒险（前递、暂停）和控制冒险（冲刷），对外接口不变 | ⏳ |
| A3. 完整 RV32I | 在流水线上补齐其余指令（`lui` `auipc` `jalr`、全部分支、移位、字节和半字访存等），通过 [riscv-tests](https://github.com/riscv-software-src/riscv-tests) | ⏳ |
| A4. 扩展指令集 | M（乘除法）、Zicsr（CSR 和中断，B 线的外设会用到）…… | 🍰 |

### B 线：向单片机迈进

| 阶段 | 内容 | 状态 |
|---|---|---|
| B0. 契约 | 和 A 线一起定 Core 接口和地址表 | 🚧 下一步 |
| B1. 三层骨架 | SoC + BoardTop：BRAM 存储器，开关、LED、数码管的 MMIO。CPU 还没好时，在仿真里直接驱动总线来测 | ⏳ |
| B2. 小单片机 | UART + Boot ROM + bootloader，比特流烧进 Flash 后，换程序只需用电脑通过串口下载，不用重新综合 | ⏳ |
| B3. 外设 | VGA 文字显示、PS/2 键盘、板上 1 MB SRAM 的控制器 | 🍰 |
| B4. 白玉兰电脑 | Flash 里比特流后面的空间存 BIOS，SD 卡（SPI 模式，接扩展口）当硬盘，开机进命令行 | 🍰🍰 |

### 汇合点

| 里程碑 | 需要 | 效果 |
|---|---|---|
| M1. 第一次上板 | A1 + B1 | 用 13 条基础指令写、GCC 汇编的斐波那契程序在 EGo1 上运行，开关输入，数码管显示 |
| M2. 跑 C 程序 | A3 + B2 | GCC 编译的 C 程序通过串口下载到流水线 CPU 上运行 |
| M3. 白玉兰电脑 | A4 + B4 | 终极饼 |

## 验证方式

所有测试都走 SpinalHDL 自带的两条途径：

- **仿真验证**（`spinal.core.sim` + Verilator）：用 Scala 写参考模型当标准答案，逐周期比对，定向用例加随机用例。这是主要手段。
- **形式化验证**（`spinal.core.formal` + SymbiYosys）：对 ALU、译码器这类小部件做有界模型检查（BMC），让工具在所有输入组合里找反例。

A 线用 Scala 写的 RV32I 指令集模拟器作参考模型，逐条指令比对；B 线的每个外设单独仿真，BoardTop 的仿真和 `FibTopSim` 同一个思路。

## 目录结构

```
hw/
├── spinal/
│   ├── minicpu/              （计划）A 线：CPU 核
│   ├── soc/                  （计划）B 线：SoC 和 EGo1 板级顶层，依赖 minicpu
│   ├── fibcalculator/        热身项目：斐波那契计算器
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
AGENTS.md                     给 AI 编程助手看的项目说明（CLAUDE.md 引用它）
```

`hw/spinal/` 下每个文件夹是一个独立的 sbt 子项目，名字和文件夹名、Scala 的 package 名相同。

## 环境

| 工具 | 用途 |
|---|---|
| JDK（本地用 17）和 [sbt](https://www.scala-sbt.org/) | 编译 SpinalHDL、生成 Verilog |
| [Verilator](https://www.veripool.org/verilator/) | SpinalHDL 仿真 |
| RISC-V GCC 工具链（`riscv64-unknown-elf-gcc`，Ubuntu 上装 `gcc-riscv64-unknown-elf`） | 汇编、编译、链接测试程序 |
| [SymbiYosys](https://github.com/YosysHQ/sby)（例如装 [oss-cad-suite](https://github.com/YosysHQ/oss-cad-suite-build)） | SpinalHDL 形式化验证 |
| Vivado | 综合、实现、下载到板子 |
| GTKWave 或 Surfer（可选） | 看仿真波形 |

仓库里也有 mill 的配置 `build.sc`，但平时用的是 sbt。

## 热身项目：斐波那契计算器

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

### 上板（EGo1）

#### 用 Vivado 图形界面

1. 新建 **RTL Project**，器件选 `xc7a35tcsg324-1`。
2. Design Sources 加入 `hw/gen/fibcalculator/FibTop.v`，Constraints 加入 `hw/vivado/fibcalculator/FibTop.xdc`。
3. 依次运行 Run Synthesis → Run Implementation → Generate Bitstream。
4. Open Hardware Manager → Open Target → Auto Connect → Program Device。

在 Vivado 里仿真：把 `FibTop_tb.v` 加到 **Simulation Sources**，运行 Run Behavioral Simulation，再点 **Run All**，Tcl Console 会打印 `FibTop_tb PASSED`。

改了 Scala 代码后，要重新生成 Verilog。如果建工程时勾选了"复制源文件到工程"，还要在 Vivado 里重新添加 `FibTop.v`。

#### 用命令行

```sh
vivado -mode batch -source hw/vivado/fibcalculator/build.tcl     # 输出在 hw/vivado/fibcalculator/build/
vivado -mode batch -source hw/vivado/fibcalculator/program.tcl   # 下载 FibTop.bit
```

`build.tcl` 会输出时序报告和资源报告；如果时序不满足（WNS < 0），脚本会直接报错退出。它还会生成 `FibTop.bin`，可以烧进板载 SPI Flash，这样掉电后程序也不会丢。

#### 板上操作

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
