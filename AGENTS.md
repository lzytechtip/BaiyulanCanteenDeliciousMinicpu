# AGENTS.md

用 SpinalHDL（Scala）写的 miniCPU 课程项目（SI100B），目标板 EGo1（Xilinx Artix-7 `xc7a35tcsg324-1`）。指令集 RISC-V RV32I。斐波那契计算器已经上板跑通，用来打通工具链。现在两条线并行：A 线做 CPU 核（`hw/spinal/minicpu/`），B 线做 SoC 和板级顶层（`hw/spinal/soc/`，依赖 minicpu）。跑在 CPU 上的程序在 `sw/`。路线图、三层架构和两条线的契约（Core 接口、地址表、程序约定）都在 [README.md](README.md) 里，构建、仿真、上板的命令也在那里。

两条线的契约是 A、B 两线共同的边界：改动 Core 接口或地址表时，同时更新 README 里的契约一节，并把影响到的另一条线的代码和测试一起改好、跑通。

## 项目结构

- `hw/spinal/<pkg>/`：每个文件夹是一个独立的 sbt 子项目，文件夹名 = 子项目名 = Scala package 名。每个包有自己的 `Config.scala`，把 Verilog 输出到 `hw/gen/<pkg>/`。
  - 新增一个包要改三处：`build.sbt` 里加 `lazy val` 并放进 `root` 的 `aggregate`；`build.sc` 里加同名 `object`（两个构建文件保持同步，日常用 sbt）；新建该包的 `Config.scala`。
  - 文件按角色命名：`X.scala` 硬件，`XModel.scala` 参考模型，`XSim.scala` 仿真，`XFormal.scala` 形式化，`XTop.scala` 板级顶层。
  - 包根目录只放硬件和生成 Verilog 要用的代码。`XSim`、`XModel` 和其他只给仿真用的代码（测试电路、随机程序生成器等）放进包下的 `sim/`，`XFormal` 放进 `formal/`。子文件夹里的文件 package 不变（仍是包名），构建会递归扫描，所以 `runMain <pkg>.<对象名>` 的写法不受影响。
  - `initial/` 是 SpinalHDL 模板自带的示例，留作写法参考。
- `hw/gen/`：生成的 Verilog，不提交；要改电路就改 Scala 再重新生成。
- `hw/vivado/<pkg>/`：上板用的引脚约束（`.xdc`）、Vivado Tcl 脚本，以及给 Vivado 仿真器用的 Verilog testbench。
- `reference/`：官方资料，只读的事实来源，见下一节。

## reference/ 的作用

`reference/` 存放 EGo1 的官方资料，是板子相关事实的唯一权威，原样保留。

- `EGo1.xdc`：官方引脚约束，覆盖板上全部外设。写或改任何 `hw/vivado/*/*.xdc` 时，每个引脚号和总线位序都逐条对照它。板上丝印的编号顺序和它相反，项目曾因照丝印接线把开关和 LED 的位序接反过。
- `Ego1_UserManual_v2.2.pdf`：查外设的电气细节（例如数码管是共阴、段和位选都是高电平有效）、时钟频率（100 MHz）等。
- `SI100B-miniCPU-Project.pdf`：课程的项目要求和评分标准：13 条指令的编码和语义、testbench 必须做到的事、上板验收的内容。

## 验证

测试只走 SpinalHDL 自带的两条途径：仿真验证和形式化验证。一项硬件改动的完成标准：相关的 `XSim`（以及已有的 `XFormal`）运行通过，进程正常退出。运行方式是 `sbt "<pkg>/runMain <pkg>.<对象名>"`。

### 仿真验证（主要手段）

`spinal.core.sim` + Verilator。仓库里的写法（参照 `fibcalculator/sim/FibCalculatorSim.scala`）：

- `Config.sim.compile(...).doSim(seed = 42)`，固定种子，失败可复现。
- 用纯 Scala 写的参考模型（`XModel`）当标准答案，`fork` 一个监视器逐周期比对。
- 先跑定向用例（边界值、每条路径），再跑大量随机用例；用 `assert` 报错，最后打印 `... passed`。
- 波形在 `simWorkspace/<组件名>/test/wave.fst`。

CPU 的整体验证同样走这条路：`minicpu/sim/CoreSim.scala` 拿指令集模拟器 `CoreModel` 当参考模型，逐条指令比对寄存器和内存写入。CPU 必须满足 README“课程要求”一节的约定，其中两条直接决定测试怎么写：

- 测试程序用 RISC-V GCC 工具链（`-march=rv32i -mabi=ilp32`）汇编、链接后导出机器码再装入，不手工编码指令。
- 测试程序以 `.word 0x00100073` 结尾；仿真测试台在取到这条指令时停机，再检查寄存器和内存。CPU 不实现 `ebreak`。

`sw/tests/` 和 `sw/programs/` 里的程序只用课程汇编器也认识的写法：寄存器写成 `x0`–`x31`，只用 13 条真指令，伪操作只有 `.word`（`sw/tests/unsupported/` 专测 13 条以外的指令，是唯一的例外）。这样同一批程序以后也能检查我们自己写的 Python 汇编器。测试程序另带手算的 `# expect:` 行，格式见 README“写测试程序”一节。

### 形式化验证

`spinal.core.formal` + SymbiYosys（`sby`、`yosys` 需在 PATH 上，例如来自 oss-cad-suite）。写法参照 `initial/formal/MyTopLevelFormal.scala`：`FormalDut` 包住被测模块，`anyseq` 放开输入，`assert`/`past` 写性质。

- 用 `FormalConfig.withBMC(深度)`。本机 yosys 0.71 上，`withProve`（k 归纳）对本身成立的归纳性质也会报失败，所以 prove 失败先用 BMC 复现，复现不了就不当作设计 bug；结论只说"在 N 个周期内成立"。
- 适合状态少的部件：ALU、译码器、寄存器堆、各种小控制逻辑。

`hw/vivado/*/X_tb.v` 只是给 Vivado 仿真器的冒烟测试，正式的检查都在上面两条途径里。

## 硬件写法约定

- 板级顶层（`XTop`）用 `resetKind = BOOT`，不接复位键，寄存器靠 `init` 值在下载比特流时初始化。用了 MMCM 的顶层例外：MMCM 锁定前输出的时钟不稳，它驱动的时钟域要一直复位到 LOCKED 之后，写法见 `soc/BoardTop.scala`。
- 开关、按键等异步输入先过 `BufferCC` 再用。
- 只为了让仿真跑得快的参数（分频系数、扫描位宽）做成顶层的构造参数，默认值是上板值，仿真里传小值。
- 代码注释用英文；README 等文档用中文。格式按 `.scalafmt.conf`（`sbt scalafmtAll`）。

## Vivado

综合、实现、下载需要装了 Vivado 的机器，由人来操作；`vivado` 不在 PATH 上时，agent 的工作做到"仿真通过 + Verilog 已生成"为止。
