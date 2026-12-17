# SI100B 单周期 CPU

[Cpu.scala](../../hw/spinal/cpu/Cpu.scala) 实现[课程项目说明](https://vsplab.cn/resources/uploads/c0785b1da6a74f0375ca9b7a87da5e0ba6052fa0ac3775996dbf7772f1b418bb/SI100B-miniCPU-Project.pdf)第 2.1、2.2 节的基础指令。顶层名为 `Cpu`。

## Linux 复跑

在仓库根目录执行。使用 JDK 17、sbt 1.10.2、Scala 2.13.14、SpinalHDL 1.12.3、Verilator 5.050、GNU Make 4.4.1、支持 C++17 的 g++ 和 Bash。sbt 会下载 Scala 与 SpinalHDL。跑公开程序另需 Python 3.9+，仅使用标准库。

```bash
# 生成 target/cpu/rtl/Cpu.v，编译 C++ testbench，执行自写测试
bash sim/cpu/test.sh

# 也可附加课程提供的原始 ZIP，一次运行全部五个程序
curl -fL https://vsplab.cn/resources/uploads/90f23a6cb3803cfea0d7c9b4ad99fa7d29774ab19f6e457f205a075da894902d/SI100B_miniCPU_logisim_starter.zip -o target/starter.zip
bash sim/cpu/test.sh target/starter.zip
```

只生成 RTL 可执行 `sbt "cpu/runMain cpu.CpuVerilog"`。接入组内汇编器时，将 [core.s](core.s) 汇编成每行 8 位十六进制的机器码，然后运行以下命令。

```bash
python3 your_assembler.py sim/cpu/core.s target/core.hex
diff -w sim/cpu/core.hex target/core.hex
target/cpu/obj-sim/VCpu target/core.hex sim/cpu/core.expected
```

## 时序与数据通路

| 端口 | 方向 | 约定 |
|---|---|---|
| clk, reset | 输入 | 上升沿更新，高有效异步复位，PC 和寄存器清零 |
| io_pc, io_instr | 输出、输入 | 32 位字节地址，指令存储器组合读 |
| io_dAddr, io_dRead, io_dWrite | 输出 | 32 位字节地址，读写使能互斥，复位时均无效 |
| io_dRdata, io_dWdata | 输入、输出 | 32 位数据，lw 同周期返回，sw 在上升沿提交 |
| io_illegal | 输出 | 未支持的编码置位，禁止写回和写存储器 |

PC → 取指 → 译码和双端口读寄存器 → ALU 或地址计算 → 访存 → 寄存器写回。x0 接常数 0。存储器独立于 CPU，无等待握手，按字索引时使用地址右移两位。外部需保证地址对齐，同步读 RAM 需要额外的时序适配。

- add、sub、and、or、slt 使用两个寄存器。addi、andi、ori、slti 的第二操作数为符号扩展的 12 位立即数。比较按有符号数进行。
- lw 和 sw 分别用 I 型和 S 型立即数计算地址。只有 sw 写内存，只有 lw 将读数据送回寄存器。
- 默认 PC 加 4。bne 不等时和 jal 均以当前 PC 为基址，加上补低位 0 后符号扩展的偏移。jal 写回 PC + 4。
- 仿真在执行 00100073 前结束。CPU 自身遇到该标记时顺序前进，板级若需停机应在外部处理。

## 测试依据

[core.hex](core.hex) 为自写程序的机器码。[core.expected](core.expected) 每行依次为十六进制字节地址和手算的最终值。地址 0 到 0x38 依次保存 x0 到 x14，0x3c 保存 x31。即使期望为零也检查是否发生过写入。

- x31 = −2048，x1 = 2047，和为 −1，取反加一得 1。按位与为 0，按位或为 −1。−2048 < 2047 成立，−1 < −1 不成立。
- 基址 64 加偏移 −4 得 60，读回 0xfffff800。循环从 3 减到 0。PC 为 0x44 和 0x4c 的 jal 分别保存 0x48 和 0x50，回跳后 jal x0 不改变 x0。
- [public.py](public.py) 解读课程 ZIP 的 ROM 和 reference-output.csv。测试台对错误值打印地址、预期和实际结果。非法指令、未对齐访问、取指越界或达到 100000 周期均失败。

Windows MSYS2 下使用 Verilator 实测如下。周期数不含复位和停止标记。

| 程序 | 周期 | 通过检查数 |
|---|---:|---:|
| core | 39 | 16 |
| 01_arithmetic | 26 | 11 |
| 02_memory_offset | 12 | 5 |
| 03_jump_label | 16 | 2 |
| mini_cpu_all | 69 | 30 |

## AI 使用说明

使用 OpenAI Codex 编写 CPU、仿真测试台、测试程序和复跑说明，并辅助运行测试、排查编译和链接问题。课程报告需按实际分工列出 AI 使用情况及后续人工修改。
