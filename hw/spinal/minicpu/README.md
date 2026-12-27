# A 线 CPU 核

板级工程默认实例化 `PipelineCore(extended = true)`，也可以换成 `PipelineCore()` 或 `Core()`，见 [soc/Soc.scala](../soc/Soc.scala) 的 `CoreKind`。下表各核都使用 [CoreIo](CoreBus.scala)，地址表不变，只有 A4 在 CoreIo 之外另有三位 irq 输入。配置在生成硬件时确定。

| 构造方式 | 指令范围 | 生成文件（hw/gen/minicpu/） |
|---|---|---|
| `Core()` | A1 单周期，13 条 | Core.v |
| `PipelineCore()` | A2 五级流水线，13 条 | PipelineCore.v |
| `PipelineCore(extended = true)` | A3 五级流水线，课程要求的 37 条 | PipelineCoreRv32i.v |
| `PipelineCore(extended = true, machine = true)` | A4 在 A3 上增加 RV32M、六种 CSR 操作和机器模式子集 | MachineCore.v |
| `PipelineCore(extended = true, fast = true)` | [A5](A5.md) 在 A3 上增加 RV32M、FENCE.I、动态预测和存储数据前递 | PerformanceCore.v |

两个基础配置将 13 条之外的编码当作空操作。A3 支持 RV32I 的算术、访存、跳转和分支，未实现 fence、ecall、ebreak 陷入、CSR、乘除法和中断。五种配置均由外部在提交 0x00100073 后拉高 stall。程序需保证指令按 4 字节对齐，半字和字按自然边界对齐。非对齐访问不拆分，也不触发异常。寄存器堆沿用 A1 的异步读 RAM，复位清空流水线并重置 PC，不擦除寄存器 RAM。

## 运行

在仓库根目录使用项目的 sbt 1.10.2、Scala 2.13.14 和 SpinalHDL 1.12.3。课程验收环境要求 Linux、JDK 21、Verilator 5.020 以上。还需 GNU Make、C++ 编译器、riscv-none-elf-gcc 和对应 binutils（编译方法见[根目录 README 的“环境”一节](../../../README.md#环境)）。形式化检查需要 sby、Yosys 和 SMT 求解器。

```sh
sbt "minicpu/runMain minicpu.CoreSim" \
    "minicpu/runMain minicpu.PipelineSim" \
    "minicpu/runMain minicpu.PipelineSim rv32i"

sbt "minicpu/runMain minicpu.AluFormal" "minicpu/runMain minicpu.PipelineFormal"

sbt "minicpu/runMain minicpu.CoreVerilog" \
    "minicpu/runMain minicpu.PipelineVerilog" \
    "minicpu/runMain minicpu.PipelineVerilog rv32i"
```

若 Verilator 5.050 编译 SpinalHDL 的仿真包装器时提示缺少 WData，可在运行前设置 `export SPINAL_VERILATOR_FLAGS="-CFLAGS -DWData=EData"`。本地 Windows MSYS2 使用 JDK 17、GCC 16、Verilator 5.050，另传 `-CFLAGS -std=c++17 -CFLAGS -O2`。生成文件含各自依赖的模块，综合时只选一个顶层对应的文件。

### 一键回归

在仓库根目录运行 `bash hw/spinal/minicpu/check.sh`，依次生成五个顶层、运行有界检查与仿真，最后用 Yosys 检查 MachineCore 和 PerformanceCore 的结构和算术单元。加参数 `../riscv-tests` 可以复跑下文的上游测试。脚本遇到失败即退出。脚本优先使用课程工具链，也可设置 `CROSS=riscv64-unknown-elf-` 覆盖工具前缀。未指定且找不到课程工具链时，脚本会尝试该前缀。此兼容选项仅用于核级汇编测试。

单独调试 A4 时可按需选用以下命令。

```sh
sbt "minicpu/runMain minicpu.MachineVerilog" "minicpu/runMain minicpu.MulDivSim"
sbt "minicpu/runMain minicpu.MachineSim" "minicpu/runMain minicpu.MachineStateSim"
sbt "minicpu/runMain minicpu.MulDivFormal"
```

## 数据通路

```text
 IF        ID                EX                 MEM             WB
 PC ───▶ 译码、读寄存器 ───▶ 前递、ALU、跳转 ───▶ 字节通道选择 ───▶ 寄存器写回
 ▲           ▲               ▲    ▲               │              │
 └───────────┼── 重定向 ─────┘    └── MEM / WB ────┘              │
             └──────────────── 同拍读写旁路 ──────────────────────┘
```

- [Decode.scala](Decode.scala) 给出操作数来源、实际读取的寄存器、访存和控制流信号。无效编码保留默认控制值，不产生副作用。
- [PipelineCore.scala](PipelineCore.scala) 中每一级用 valid 表示是否有有效指令。MEM 和 WB 同时命中时选择更新的 MEM 值。分支比较、jalr 基址和 store 数据也使用前递。x0 不参与前递。
- 当 EX 正在加载且 ID 的指令需要在下一拍 EX 使用加载结果时，保持 PC 和 ID，向 EX 插入一个气泡。下一拍之后可从 WB 取得加载值。外部 stall 则冻结全部级，并屏蔽访存和提交。
- A2–A4 顺序取指，EX 确认跳转时丢弃 ID 与 IF 两条年轻指令。停机字在 EX 丢弃 IF 与 ID 中的指令，重新从 PC + 4 取指，确保其提交当拍没有年轻指令触发 MMIO。停机决定仍由宿主作出。
- [LoadStore.scala](LoadStore.scala) 保留字节地址，用低两位选择小端通道。MEM 产生总线操作，下一次有效推进时在 WB 提交。调试时不要把同一拍的 dbus 和 commit 视作同一条指令。流水线填充、暂停和冲刷期间允许 commit.valid 为低。

## 如何验证和优化

[CoreSim.scala](sim/CoreSim.scala) 用固定种子 42。每次有效推进先记录总线，等指令提交再与 [CoreModel.scala](sim/CoreModel.scala) 逐条核对。最终还检查寄存器、完整 DMEM、手算期望和停机后冻结。参考模型独立解码，不复用硬件控制信号。基础程序只使用课程汇编语法，扩展程序由 [ExtendedPrograms.scala](sim/ExtendedPrograms.scala) 生成到 sw/gen，统一交给 GCC 汇编。

运行 PipelineSim 时看 [hazards.S](../../../sw/tests/hazards.S) 的逐周期日志或 `simWorkspace/CoreHarness/test/wave.fst`。每次仿真会重新生成波形。

| 周期 | 观察点 |
|---|---|
| 5 | 五级同时有效，PC 依次为 0x10、0x0c、0x08、0x04、0x00。EX 对 x1 同时命中 MEM 和 WB，取 7，得到 x2 = 14 |
| 7、11 | lw 后分别紧跟 add 和 bne，hold 为真，下一拍 EX 为空 |
| 13、16 | bne 和 jal 重定向，错误路径上的 sw 不得写入地址 8 |
| 22、24 | 停机字先清除年轻指令，随后在 WB 提交 |

该用例无外部暂停时共 24 拍，含 14 条提交、4 拍填充、2 次加载等待和 2 次各损失 2 拍的重定向。比较新设计时同时记录周期数、Vivado 时序和资源占用。改变分支解决级或增加预测时，同步更新测试台的气泡计数规则。新增指令时先补译码和源寄存器使用标志，再补执行或访存逻辑、独立模型、手算用例及覆盖检查。

AluFormal 检查 10 种运算在 2 周期内的结果。PipelineFormal 在 9 周期内检查扩展核的总线读写互斥、写掩码、暂停、停机和 x0 约束。两者都是有界检查。

## A4 乘除法和中断

### 乘除数据通路

[MulDiv.scala](MulDiv.scala) 用同一个 64 位 work 寄存器和 5 位计数器完成八种 [RV32M 运算](https://docs.riscv.org/reference/isa/v20260120/unpriv/m-st-ext.html)。每拍处理一位，减少单拍需要串联的运算。硬件只用加减、移位、拼接和选择逻辑。脚本在 Yosys 技术映射前检查整个核，出现乘、除、取余或乘加单元就报错。仅仿真用的 [BigInt 参考模型](sim/MulDivModel.scala) 直接按数学定义计算期望值。

- MUL 取低 32 位，与有无符号无关。MULH、MULHSU、MULHU 分别按有符号与有符号、有符号与无符号、无符号与无符号处理。先取幅值，work 最低位决定高半部是否加上第二操作数，保留第 33 位进位并整体右移。最后按符号对完整 64 位积取补码，再选高半部。
- DIV、DIVU、REM、REMU 使用恢复余数法。每步移入被除数最高位并试减，借位时保留试减前的余数、商位写 0，否则保留差、商位写 1。商向零截断，非零余数与被除数同号。除数为零时商为全 1，余数为原被除数。最小负数除以 −1 得 0x80000000，余数为 0。
- EX 启动拍锁存前递后的输入，随后迭代 32 个有效拍，done 时结果进入 MEM。每条乘除指令额外等待 33 拍。等待时保持 IF、ID、EX，较老的 MEM、WB 可正常完成。外部 stall 连同迭代和 done 一起冻结。若改为每拍多位，需同时调整单元仿真、形式化倒计时、整核气泡计数和中断测试的等待拍数。

**演示**　单跑 MulDivSim 后查看 `simWorkspace/MulDiv/test/wave.fst` 中的 start、busy、count、work、done 和 result。单元测试覆盖 648 组边界组合、4096 组随机输入，另检查暂停和复位恢复。[MulDivFormal](formal/MulDivFormal.scala) 在 36 拍内检查握手延迟与暂停时的结果保持，算术结果由仿真比对。整核的 [machine_0](sim/MachinePrograms.scala) 先加载 −9，乘 7 后立即存回 −63，再除以 7 得 −9，最后对 7 取余得 −2。这个序列同时检查加载等待、前递和负余数。

### 机器模式子集

[MachineState.scala](MachineState.scala) 实现 [Zicsr 的六种读改写形式](https://docs.riscv.org/reference/isa/v20260120/unpriv/zicsr.html)，以及 [机器模式](https://docs.riscv.org/reference/isa/v20240411/priv/machine.html) 中以下功能。

| 寄存器 | 核内约定 |
|---|---|
| mstatus、mie、mip | MPP 固定为 M，支持 MIE、MPIE。mie 的 11、3、7 位可写，mip 对应位由外部电平驱动 |
| mtvec、mepc、mcause、mtval、mscratch | 支持直接与向量入口，mepc 按 4 字节对齐。ECALL 原因为 11，未知 CSR 或写只读 CSR 原因为 2，后者将指令写入 mtval |
| mcycle、minstret 及高半部 | 支持分半写入和 cycle、instret 的只读别名。前者统计未被外部暂停的周期，后者在 EX 确认指令不可取消时计数，含课程空操作，排除陷入和等待 |
| mhartid | 只读，返回 0 |

A4 独立输入 `irq[2:0]` 依次为外部、软件、定时器中断，优先级由高到低。未使用时接 0。输入须与 CPU 同步，保持到外部清除。向量模式下中断入口为基址加原因码的四倍，同步异常仍进基址。核内不产生定时信号，也不负责清除外部中断源。

EX 发生中断时取消当前指令，保存其 PC，清空年轻指令。已经启动的乘除会先完成。MRET 恢复中断使能并从 mepc 重新取指。同步异常处理程序若要跳过致陷指令，需先将 mepc 加 4。课程停机字仍由外部处理，其他未实现的普通指令沿用空操作约定，未实现完整特权架构。

[MachineStateSim](sim/MachineStateSim.scala) 核对寄存器、提交 PC 序列和写存储次数。七组非零中断输入分别在乘法启动前、迭代中到达。前者返回 PC 24 重做乘法，后者返回 PC 28 执行存储。两种情况下地址 0 都只写入一次 49。

### 比较资源占用

生成 Verilog 后，用以下命令单独映射各 CPU 顶层。Yosys 0.66 的一次结果如下，含完整 A4 的 CSR 和计数器开销。LC 是估算值，具体资源和最高频率仍需 Vivado 布局布线确认。

| 顶层 | 估算 LC | 触发器 | RAM32M | DSP48E1 |
|---|---:|---:|---:|---:|
| PipelineCoreRv32i | 992 | 505 | 12 | 0 |
| MachineCore | 1982 | 937 | 12 | 0 |
| PerformanceCore | 2111 | 935 | 12 | 0 |

```sh
for top in PipelineCoreRv32i MachineCore PerformanceCore; do
  yosys -Q -p "read_verilog hw/gen/minicpu/$top.v; synth_xilinx -family xc7 -top $top -flatten; check -assert; stat -tech xilinx"
done
```

## 复跑上游 rv32ui 和 rv32um

```sh
git clone https://github.com/riscv-software-src/riscv-tests.git ../riscv-tests
git -C ../riscv-tests checkout 61d7d4863db26c864aeeb84c8381b614b762085e
sbt "minicpu/runMain minicpu.RiscvTestsSim ../riscv-tests"
sbt "minicpu/runMain minicpu.RiscvTestsSim ../riscv-tests a4"
sbt "minicpu/runMain minicpu.RiscvTestsSim ../riscv-tests a5"
```

[RiscvTestsSim.scala](sim/RiscvTestsSim.scala) 直接编译上游汇编和标量测试宏。选取 37 个同名指令程序及 simple、ld_st、st_ld，排除 fence、fence_i、ma_data。后两条 sbt 命令分别在 A4 和 A5 上运行上述 40 项及全部 8 项 rv32um。测试环境使用 [专用头文件](sim/rv32ui/riscv_test.h) 替代特权启动和退出流程。通过时 x3 为 −1，失败时保留测试编号，两条路径都以课程停机字结束。此测试通过 [专用链接脚本](sim/rv32ui/link.ld) 将数据放在 0xf80，并在测试台和模型内预装。上板程序仍遵循原来的零初始化约定。

本次 A 线实现、测试和说明使用 OpenAI Codex 辅助编写及调试。报告需按实际分工记录 AI 使用情况和上游测试来源。
