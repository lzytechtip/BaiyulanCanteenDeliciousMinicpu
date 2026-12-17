# A 线 CPU 核

板级工程仍实例化 `Core()`。下表各核都使用 [CoreIo](CoreBus.scala)，没有新增端口或修改地址表。配置在生成硬件时确定。

| 构造方式 | 指令范围 | 生成文件（hw/gen/minicpu/） |
|---|---|---|
| `Core()` | A1 单周期，13 条 | Core.v |
| `PipelineCore()` | A2 五级流水线，13 条 | PipelineCore.v |
| `PipelineCore(extended = true)` | A3 五级流水线，课程要求的 37 条 | PipelineCoreRv32i.v |

两个基础配置将 13 条之外的编码当作空操作。扩展配置支持 RV32I 的算术、访存、跳转和分支，未实现 fence、ecall、ebreak 陷入、CSR、乘除法和中断。三种配置均由外部在提交 0x00100073 后拉高 stall。程序需保证指令按 4 字节对齐，半字和字按自然边界对齐。没有非对齐拆分或异常处理。寄存器堆沿用 A1 的异步读 RAM，复位清空流水线并重置 PC，不擦除寄存器 RAM。

## 运行

在仓库根目录使用项目的 sbt 1.10.2、Scala 2.13.14 和 SpinalHDL 1.12.3。课程验收环境要求 Linux、JDK 21、Verilator 5.020 以上。还需 GNU Make、C++ 编译器、riscv64-unknown-elf-gcc 和对应 binutils。形式化检查需要 sby、Yosys 和 SMT 求解器。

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
- 当 EX 正在加载且 ID 依赖其结果时，保持 PC 和 ID，向 EX 插入一个气泡。下一拍之后可从 WB 取得加载值。外部 stall 则冻结全部级，并屏蔽访存和提交。
- 默认顺序取指，EX 确认跳转时丢弃 ID 与 IF 两条年轻指令。停机字在 EX 丢弃 IF 与 ID 中的指令，重新从 PC + 4 取指，确保其提交当拍没有年轻指令触发 MMIO。停机决定仍由宿主作出。
- [LoadStore.scala](LoadStore.scala) 保留字节地址，用低两位选择小端通道。MEM 产生总线操作，下一次有效推进时在 WB 提交。调试时不要把同一拍的 dbus 和 commit 视作同一条指令。流水线填充、暂停和冲刷期间允许 commit.valid 为低。

## 如何验证和优化

[CoreSim.scala](CoreSim.scala) 用固定种子 42。每次有效推进先记录总线，等指令提交再与 [CoreModel.scala](CoreModel.scala) 逐条核对。最终还检查寄存器、完整 DMEM、手算期望和停机后冻结。参考模型独立解码，不复用硬件控制信号。基础程序只使用课程汇编语法，扩展程序由 [ExtendedPrograms.scala](ExtendedPrograms.scala) 生成到 sw/gen，统一交给 GCC 汇编。

运行 PipelineSim 时看 [hazards.S](../../../sw/tests/hazards.S) 的逐周期日志或 `simWorkspace/CoreHarness/test/wave.fst`。每次仿真会重新生成波形。

| 周期 | 观察点 |
|---|---|
| 5 | 五级同时有效，PC 依次为 0x10、0x0c、0x08、0x04、0x00。EX 对 x1 同时命中 MEM 和 WB，取 7，得到 x2 = 14 |
| 7、11 | lw 后分别紧跟 add 和 bne，hold 为真，下一拍 EX 为空 |
| 13、16 | bne 和 jal 重定向，错误路径上的 sw 不得写入地址 8 |
| 22、24 | 停机字先清除年轻指令，随后在 WB 提交 |

该用例无外部暂停时共 24 拍，含 14 条提交、4 拍填充、2 次加载等待和 2 次各损失 2 拍的重定向。比较新设计时同时记录周期数、Vivado 时序和资源占用。改变分支解决级或增加预测时，同步更新测试台的气泡计数规则。新增指令时先补译码和源寄存器使用标志，再补执行或访存逻辑、独立模型、手算用例及覆盖检查。

AluFormal 检查 10 种运算在 2 周期内的结果。PipelineFormal 在 9 周期内检查扩展核的总线读写互斥、写掩码、暂停、停机和 x0 约束。两者都是有界检查。

## 复跑上游 rv32ui

```sh
git clone https://github.com/riscv-software-src/riscv-tests.git ../riscv-tests
git -C ../riscv-tests checkout 61d7d4863db26c864aeeb84c8381b614b762085e
sbt "minicpu/runMain minicpu.RiscvTestsSim ../riscv-tests"
```

[RiscvTestsSim.scala](RiscvTestsSim.scala) 直接编译上游汇编和标量测试宏。选取 37 个同名指令程序及 simple、ld_st、st_ld，排除 fence、fence_i、ma_data。测试环境使用 [专用头文件](rv32ui/riscv_test.h) 替代特权启动和退出流程。通过时 x3 为 −1，失败时保留测试编号，两条路径都以课程停机字结束。仅此测试通过 [专用链接脚本](rv32ui/link.ld) 将数据放在 0xf80，并在测试台和模型内预装。上板程序仍遵循原来的零初始化约定。

本次 A 线实现、测试和说明使用 OpenAI Codex 辅助编写及调试。报告需按实际分工记录 AI 使用情况和上游测试来源。
