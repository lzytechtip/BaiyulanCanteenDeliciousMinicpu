# BaiyulanCanteenDeliciousMinicpu

用 [SpinalHDL](https://github.com/SpinalHDL/SpinalHDL) 从零写一颗 **miniCPU**，跑在 EGo1 开发板（Xilinx Artix-7 `xc7a35tcsg324-1`）上。

热身项目**斐波那契计算器**已经上板跑通：SpinalHDL → Verilog → Vivado → EGo1，整条工具链都打通了。

**第一个里程碑 M1 已经达成**：我们自己的单周期 CPU 在 EGo1 上运行 GCC 汇编的斐波那契程序，拨开关，数码管上就显示结果。

## 愿景

> **第一步**：拨动 EGo1 上的开关，我们自己的 CPU 把斐波那契数一项项算到数码管上。同样一个斐波那契，今天是一块专用电路，明天是跑在自己 CPU 上的程序。
>
> **终点**：**白玉兰电脑**。上电，VGA 屏幕上打出 `Baiyulan BIOS v0.1`，从 SD 卡启动，用键盘敲 `ls` 列出文件。

## 架构

指令集是 RISC-V RV32I。整个系统分三层，一层包一层：

```
┌──────────────────────────── BoardTop ─────────────────────────────┐
│  时钟（100 MHz 降到 25 MHz）、引脚、开关按键同步、数码管扫描         │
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
- **BoardTop**：和 `FibTop` 同一个角色，只管板子上的事：用 MMCM 把 100 MHz 降到 25 MHz（单周期 CPU 一拍要做完一整条指令，100 MHz 来不及；流水线核暂时也跑 25 MHz），把开关和按键同步进来，扫描数码管，接引脚（包括通往电脑的 USB 串口、VGA 接口和 PS/2 键盘）。

SoC 里用哪颗核在生成硬件时选（[Soc.scala](hw/spinal/soc/Soc.scala) 的 `CoreKind`），三种核端口相同，SoC 其余部分不随之改变：

| 名字 | 核 | |
|---|---|---|
| `rv32i` | `PipelineCore(extended = true)`：五级流水线，课程要求的 37 条 | 默认 |
| `pipeline` | `PipelineCore()`：五级流水线，13 条 | |
| `single` | `Core()`：单周期，13 条，M1 上板用的就是它 | |

存储器的布局也在生成硬件时选（[MemoryLayout.scala](hw/spinal/soc/MemoryLayout.scala)），地址表见下面的[契约](#地址表)：

| 名字 | 布局 | |
|---|---|---|
| `harvard` | 哈佛结构：IMEM 和 DMEM 分开，都从地址 0 开始，和课程模板一致 | 默认 |
| `unified` | 统一内存：Boot ROM 在 0，程序镜像（代码和数据）在 RAM 的 `0x0001_0000`，取指和读写看到同一张地址表 | |

## 路线图

两条线并行推进：**A 线**做 CPU 核，**B 线**做核以外的一切（SoC + BoardTop）。两条线在里程碑处汇合。

整体目标：**跑通 RISC-V GCC 工具链**。从第一个测试程序起，程序都用 GCC 工具链（`riscv-none-elf-gcc -march=rv32i -mabi=ilp32`，见[环境](#环境)）汇编、链接，再导出机器码装进指令存储器，不手工编码指令。

### 课程要求

- 寄存器 `x0` 恒为 0，向它写入无效。
- `lw` 与 `sw` 的访存地址都按 4 字节对齐。
- B 型和 J 型立即数的最低位隐含为 0，表示相对于当前指令 PC 的字节偏移量。
- 测试程序统一以 `.word 0x00100073`（即 `ebreak` 的编码）结尾，测试电路检测到这条指令就自动停机；CPU 本身不需要实现 `ebreak`。我们自己的仿真测试也照这个约定停机。

### 两条线的契约

下面三项是 A、B 两条线的边界。之后要改，两边都要同意，并且同时改两边的代码、测试和这一节。

#### Core 接口

定义在 [hw/spinal/minicpu/CoreBus.scala](hw/spinal/minicpu/CoreBus.scala)。Core 对外只有取指和数据两组总线，外加一个 `stall` 输入和一个 `commit` 输出：

| 端口 | 信号 | 方向 | 含义 |
|---|---|---|---|
| `ibus` 取指 | `pc` | 出 | 要取的指令的字节地址 |
| | `inst` | 入 | `pc` 处的指令，**当拍有效**（组合逻辑读） |
| `dbus` 数据 | `addr` | 出 | 访存字节地址；`lw`、`sw` 的地址都按 4 字节对齐 |
| | `read` | 出 | 本拍执行 `lw` |
| | `write` | 出 | 本拍执行 `sw`，存储器在下一个时钟上升沿写入 |
| | `wdata` | 出 | 写数据，已经放在它要写的字节通道上 |
| | `wmask` | 出 | 字节写使能，第 i 位对应第 i 个字节（小端）；`sw` 时为 `1111` |
| | `rdata` | 入 | `addr` 所在的对齐字，**当拍有效** |
| `stall` | | 入 | 为 1 时 Core 本拍什么都不做：PC 和寄存器保持不变，`read`、`write`、`commit.valid` 都为 0。复位期间 Core 也是这样，不用另外拉高 `stall` |
| `commit` | `valid` | 出 | 本拍有一条指令执行完 |
| | `pc`、`inst` | 出 | 这条指令的地址和编码 |
| | `rdWrite`、`rd`、`rdData` | 出 | 它写了哪个寄存器、写的什么值（写 x0 不算写） |

- 复位（高电平有效）后 PC = `0x0000_0000`。
- 两组总线都是组合逻辑读，单周期 CPU 当拍就能拿到指令和数据。FPGA 上的 BRAM 要到时钟沿才出数据，所以哈佛布局的存储器用 LUT 搭的分布式 RAM；统一布局的 RAM 用 BRAM，但让它在时钟的**下降沿**工作：前半拍送地址，后半拍出数据，Core 看到的仍然是当拍有效。因此在统一布局里，`pc`、`addr`、`write`、`wdata`、`wmask` 要在前半拍（25 MHz 下 20 ns）内稳定。流水线核的地址直接来自寄存器，能满足；单周期核的 `addr` 要先经过 ALU，不保证。
- `commit` 只给测试台、停机检测和调试用，不影响 Core 怎么执行。它对应课程模板里的 `regWriteEnable`、`regWriteAddress`、`regWriteData`。
- **停机**：Core 把停机字 `0x00100073` 当空指令执行。运行 Core 的一方（仿真测试台或 SoC）看到 `commit` 提交了这个字，就认为程序结束了；SoC 之后一直拉高 `stall`，把 Core 冻住。
- 13 条以外的指令，Core 也当空指令执行：不写寄存器、不写存储器，PC + 4。

#### 地址表

存储器有两种布局，生成硬件时选（[MemoryLayout.scala](hw/spinal/soc/MemoryLayout.scala)），默认是哈佛布局。两种布局的外设地址相同，CPU 核也相同，只是存储器的接法不同。

**哈佛布局（`harvard`，默认）**：指令和数据放在两块独立的存储器里，和课程模板一致。课程验收和 `sw/tests/`、`sw/programs/` 里的程序都按这张表写（例如 `led_halt.S` 里的 `sw x2, 256(x0)` 写的是 DMEM）。

| 地址空间 | 地址 | 内容 |
|---|---|---|
| 取指（`ibus`） | `0x0000_0000`–`0x0000_0FFF` | IMEM，4 KB：程序从地址 0 开始放 |
| 数据（`dbus`） | `0x0000_0000`–`0x0000_0FFF` | DMEM，4 KB：初值全为 0 |
| 数据（`dbus`） | `0xFFFF_F800` | LED：写入值的低 16 位点亮 `led[15:0]`；读回低 16 位，高 16 位为 0 |
| 数据（`dbus`） | `0xFFFF_F804` | 开关：只读，低 8 位是 `sw[7:0]`，其余位为 0 |
| 数据（`dbus`） | `0xFFFF_F808` | 数码管：写入的 32 位数以十六进制显示在 8 位数码管上，可读回 |
| 数据（`dbus`） | `0xFFFF_F80C` | UART 数据：`sw` 发送写入值的低 8 位；`lw` 取走最早收到的一个字节（低 8 位），没有收到字节时读出 0 |
| 数据（`dbus`） | `0xFFFF_F810` | UART 状态：只读。第 0 位 rxValid：有收到的字节等着读；第 1 位 txReady：可以发送；第 2 位 restarted：配置 FPGA 以后，CPU 被串口的 break 重启过（见下面的 UART）。其余位为 0 |
| 数据（`dbus`） | `0xFFFF_F814` | 按键：只读，低 5 位是 `btn[4:0]`，第 i 位是按键 S*i*，按住时为 1。其余位为 0 |
| 数据（`dbus`） | `0xFFFF_F818` | 音频数据：`sw` 把写入值的低 8 位作为一个采样放进音频 FIFO；读出 0 |
| 数据（`dbus`） | `0xFFFF_F81C` | 音频空位：只读，音频 FIFO 还能放多少个采样，0 表示满了 |
| 数据（`dbus`） | `0xFFFF_F820` | VGA 滚动：低 5 位是屏幕最上面一行显示字符内存的第几行，可读回，其余位为 0 |
| 数据（`dbus`） | `0xFFFF_F824` | 键盘：只读。`lw` 取走键盘最早发来的一个字节：低 8 位是这个字节，第 8 位为 1；没有字节时读出 0 |
| 数据（`dbus`） | `0xFFFF_F828` | 键盘线路：只读，查故障用。第 15–0 位是键盘时钟线上一共来过多少个脉冲（每位一个，满了回到 0），第 26–16 位是最近收到的 11 位，被丢掉的帧也算 |
| 数据（`dbus`） | `0xFFFF_F82C` | 毫秒定时器：只读，配置 FPGA 以后过了多少毫秒 |
| 数据（`dbus`） | `0xFFFF_0000`–`0xFFFF_1FFF` | VGA 字符内存，8 KB：只写，读出 0。初值全为 0（黑屏） |

- `lw` 读不到 IMEM，所以程序不能有常量表和有初值的变量。
- 取指超出 IMEM 得到 0。

**统一布局（`unified`）**：端口分开、存储统一，和 Cortex-M 类似。`ibus` 和 `dbus` 共用一张地址表，同一个地址从两条总线看到的是同一个东西。串口加载和 C 程序都靠它。

| 地址 | 内容 | `ibus` 取指 | `dbus` 读 | `dbus` 写 |
|---|---|---|---|---|
| `0x0000_0000`–`0x0000_03FF` | Boot ROM，1 KB：启动代码（[sw/boot/boot.S](sw/boot/boot.S)）：上电后直接跳到 RAM 起始地址；被串口的 break 重启后是 bootloader，从串口收一个程序放进 RAM 再跳过去 | ✓ | ✓ | 忽略 |
| `0x0000_0400`–`0x0000_FFFF` | 预留，留给以后变大的 Boot ROM | 0 | 0 | 忽略 |
| `0x0001_0000`–`0x0001_FFFF` | RAM，64 KB：初值是程序镜像（代码和数据都在各自的地址上），其余为 0 | ✓ | ✓ | ✓ |
| `0xFFFF_0000`–`0xFFFF_1FFF` | VGA 字符内存，8 KB，和哈佛布局相同 | 0 | 0 | ✓ |
| `0xFFFF_F800`–`0xFFFF_F82C` | LED、开关、数码管、UART 数据、UART 状态、按键、音频数据、音频空位、VGA 滚动、键盘、键盘线路、定时器，和哈佛布局相同 | 0 | ✓ | ✓（开关、UART 状态、按键、音频空位、键盘、键盘线路、定时器只读） |

- Boot ROM 和 RAM 的大小是 [UnifiedMemoryMap](hw/spinal/soc/UnifiedMemoryMap.scala) 的构造参数 `romBytes`、`ramBytes`（2 的幂，RAM 最大 64 KB），上表是默认值。RAM 是双端口 BRAM，在时钟下降沿读写：`dbus` 一个读写口（读和写共用 `dbus.addr`），`ibus` 一个只读口。64 KB 用 16 块 BRAM（全片 50 块）。Boot ROM 仍用 LUT 搭。
- 代码、常量、数据、bss、栈怎么划分由链接脚本决定，硬件不划分。
- 用 `sw` 写进 RAM 的字，从下一拍起就能被取指读到，所以 bootloader 可以先把程序写进 RAM 再跳过去。

两种布局共同的规则：

- 外设寄存器放在 `0xFFFF_F800` 之后，用 `x0` 加负的立即数就能访问，不需要 `lui`：`lw x1, -2044(x0)` 读开关，`sw x1, -2040(x0)` 写数码管，`-2036(x0)` 是 UART 数据，`-2032(x0)` 是 UART 状态，`-2028(x0)` 是按键，`-2024(x0)` 是音频数据，`-2020(x0)` 是音频空位，`-2016(x0)` 是 VGA 滚动，`-2012(x0)` 是键盘，`-2008(x0)` 是键盘线路，`-2004(x0)` 是定时器。`0xFFFF_F830`–`0xFFFF_FFFF` 留给以后的外设。VGA 字符内存离得远，要先 `lui x5, 0xFFFF0`。
- 表里没有的地址读出 0，写入被忽略。地址按对齐的字精确译码，同一块存储不会在两个地址上重复出现，超出存储器末尾也不会回绕。
- 外设寄存器写入时遵守 `wmask`，`sb`、`sh` 也能用。
- **UART**（[UartPort.scala](hw/spinal/soc/UartPort.scala)，用 SpinalHDL 自带的 `UartCtrl`）：115200 波特，8 个数据位、无校验、1 个停止位（8N1），接板上通往电脑的 USB 串口。收、发两边各有 16 字节的 FIFO。
  - 发送：先查 txReady 为 1，再往数据寄存器 `sw`（或写到第 0 个字节的 `sb`）。txReady 为 0 时写入的字节直接丢掉。
  - 接收：先查 rxValid 为 1，再从数据寄存器 `lw`，每条 `lw` 取走一个字节，读状态寄存器不取走。接收 FIFO 满了以后再到的字节会丢掉，所以程序要及时读。
  - **break 重启**：电脑把数据线拉低超过 13 位的时间再放开，叫发一个 break（正常的字节最多连续低 9 位，不会误判）。硬件在 break 结束时复位 CPU、外设寄存器（LED、数码管、VGA 滚动）和停机状态，CPU 从地址 0 重新开始，不管原来在跑什么、有没有停机。存储器的内容、VGA 字符内存、收发和音频 FIFO 都不变，定时器接着走，restarted 位从此一直为 1，直到重新配置 FPGA。哈佛布局也一样会重启，但那里没有 bootloader，只是原来的程序从头再跑，DMEM 不清零。
- **按键**：板上 5 个按键排成十字，位序和官方 `EGo1.xdc` 的 `btn_pin[4:0]` 一致：

  ```
          S4 (bit 4)
  S3 (bit 3)  S2 (bit 2)  S0 (bit 0)
          S1 (bit 1)
  ```

  读到的是此刻的电平（经过两级触发器同步），硬件不消抖、不锁存：按住多久就读到多久的 1，松开就变回 0。机械按键按下和松开的一瞬间会抖动几毫秒，程序要数按了几次时，得自己消抖（例如连续几次读到同一个值才算数）。
- **音频**（[AudioPwm.scala](hw/spinal/soc/AudioPwm.scala)）：板上没有声卡芯片，FPGA 用 PWM 在 `audio_pwm` 引脚上输出，板上的低通滤波电路把它变成耳机口的声音。`audio_sd` 是功放的开关，一直输出 1。
  - 采样是 8 位无符号数，`0x80` 是中点（静音），每秒 8000 个。硬件从 512 个采样深的 FIFO（约 64 ms）里按这个节奏取，程序不用自己计时，只要先查音频空位不为 0，再往音频数据 `sw` 一个采样。FIFO 满时写入的采样直接丢掉。
  - PWM 一个周期 256 拍（25 MHz 下约 98 kHz），高电平的拍数就是采样值。新采样只在一个 PWM 周期结束时换上。
  - FIFO 空了，声音就停在最后一个采样上，不会爆音；这段时间也不会补回来。上电时是 `0x80`。
- **VGA**（[VgaText.scala](hw/spinal/soc/VgaText.scala)）：文字显示，640×480、60 Hz，一屏 80 列 × 30 行，每个字符 8×16 像素。程序只要把字符写进字符内存，硬件不停地把它画到屏幕上。
  - 字符内存是 32 行 × 128 列的格子，每格 2 字节。第 `row` 行第 `col` 列的地址是 `0xFFFF_0000 + row * 256 + col * 2`，只用移位就能算。屏幕只显示第 0–79 列，右边的 48 列永远看不到。
  - 一个格子和 IBM PC 的文字模式一样：第 7–0 位是字符，第 11–8 位是字的颜色，第 15–12 位是背景色。例如 `0x1F41` 是蓝底白字的 `A`。用 `sh` 写一格，`sw` 一次写相邻两格，`sb` 只改字符或只改颜色。注意初值的颜色是黑底黑字，只写字符是看不见的。
  - 16 种颜色：0 黑、1 蓝、2 绿、3 青、4 红、5 品红、6 棕、7 浅灰，8–15 依次是深灰、浅蓝、浅绿、浅青、浅红、浅品红、黄、白。
  - 字符集是 code page 437：`0x20`–`0x7E` 是 ASCII，其余是制表符、方块、希腊字母等。字模在 [VgaFont.scala](hw/spinal/soc/VgaFont.scala)，来自 u_vga16 字体，许可证写在文件开头。
  - 滚屏：屏幕第 *i* 行显示字符内存的第 (滚动值 + *i*) mod 32 行。滚动值加 1，整屏就上移一行，不用搬数据。30 行在屏幕上，2 行在屏幕外，所以可以先把要进来的那一行清空再滚。滚动值每帧只在画面开始前取一次，画面不会上下错开。
  - 字符内存用 BRAM，它晚一拍才出数据，达不到 `dbus`“当拍有效”的要求，所以 CPU 只能写、不能读。要读屏幕内容的程序自己在 RAM 里留一份。
  - 像素时钟就是 SoC 的 25 MHz（标准是 25.175 MHz，慢 0.7%，约 59.5 Hz，显示器能接受）。以后 SoC 换频率，VGA 要另外给一个 25 MHz 时钟。
- **键盘**（[Ps2Port.scala](hw/spinal/soc/Ps2Port.scala)）：USB 键盘插在板上的 J4 口，板上的 PIC24 单片机把它转换成 PS/2 信号送给 FPGA（用户手册第 10 节）。J4 不支持 USB 集线器，只能直接插一个键盘。
  - 程序读到的是**扫描码**，不是字符：按下 `A` 键收到 `1C`，按住不放会重复收到 `1C`，松开收到 `F0 1C`。
  - EGo1 的 PIC24 发的是**第三套**扫描码（板上实测：Caps Lock 是 `14`，`\` 是 `5C`，F1 是 `07`），网上常见的 PS/2 键码表是第二套。两套的字母和数字相同，Caps Lock、Ctrl、Esc、`\`、方向键、F1–F12 等都不同。第三套每个键只有一个字节，没有 `E0` 前缀。
  - 翻译成字符是程序的事，C 程序用 `kbd_getc()` 就行。
  - 每条 `lw` 取走一个字节。字节本身可以是 `00`，所以看第 8 位才知道有没有收到。
  - PS/2 每个字节是 11 位的一帧：起始位 0、8 个数据位（低位先发）、奇校验位、停止位 1，键盘每发一位就在时钟线上给一个脉冲，数据在时钟的下降沿读。时钟只有 10–16.7 kHz，硬件把它当普通输入来采样，短于 1.28 μs 的毛刺不算。校验位或停止位不对的帧直接丢掉；一帧中途停了 1 ms，就放弃它，从下一帧重新开始。
  - FIFO 有 32 字节，满了以后再到的字节会丢掉。敲一个键是 3 个字节（按着 Shift 是 6 个），所以程序忙的时候大约能攒 5–10 次按键。
  - **Ctrl 收不到，单独按 Shift 收不到松开**：板上实测（只试过一个键盘：惠普 SK-2120），按左、右 Ctrl 收不到任何字节；单独按一下 Shift 只收到 `12` 或 `59`，没有后面的 `F0 12`、`F0 59`，程序没法知道 Shift 松开了。用键盘线路寄存器确认过，这时线上一位数据都没有，不是被硬件丢掉的，是 PIC24 没有发。
  - 只收不发：不能给键盘发命令，所以 Caps Lock 能用，但键盘上的灯不会亮。
- **定时器**（[MsTimer.scala](hw/spinal/soc/MsTimer.scala)）：从 0 开始，每 25000 个时钟（25 MHz 下正好 1 毫秒）加 1，写入无效。数到 2^32 − 1（约 49.7 天）后回到 0，所以程序要比较两次读数的**差**（无符号减法），不要直接比大小。

#### 程序和链接脚本

- 程序放在 `sw/`：`sw/tests/` 是 CPU 测试，`sw/programs/` 是上板运行的程序，都用汇编写（`.S`），用 RISC-V GCC（`-march=rv32i -mabi=ilp32`）汇编、链接，最后一条是 `.word 0x00100073`（上板常驻运行、不停机的程序除外）。
- 每种布局有自己的链接脚本和程序目录：

  | 布局 | 目录 | 链接脚本 | 内容 |
  |---|---|---|---|
  | 哈佛 | `sw/tests/`、`sw/programs/` | [sw/link.ld](sw/link.ld) | 代码段放在地址 0。DMEM 初值全为 0，`lw` 又读不到 IMEM，所以程序不能有已初始化的数据，链接时遇到 `.data`、`.rodata` 会直接报错 |
  | 统一 | `sw/boot/` | [sw/link-boot.ld](sw/link-boot.ld) | Boot ROM 里的启动代码，从地址 0 开始。可以有 `.rodata`，不能有 `.data`、`.bss`（ROM 写不进去）。超过 1 KB 链接时报错 |
  | 统一 | `sw/unified/`（汇编）、`sw/c/`（C） | [sw/link-unified.ld](sw/link-unified.ld) | 程序从 RAM 起始地址 `0x0001_0000` 开始，依次是 `.text`、`.rodata`、`.data`、`.tdata`、`.tbss`、`.bss`，`_stack_top` 是 RAM 末尾，栈从这里往下长。总大小超过 64 KB 链接时报错 |

- 统一布局的程序用完整的 RV32I 写，在 `rv32i` 核上运行，不受课程汇编器的写法限制（可以用 `lui`、`%hi`/`%lo`、`.rodata`、`.data` 等）。`# expect:` 行可以写寄存器，也可以写 `led`、`seg`（停机时 LED 和数码管寄存器的值）。
- C 程序（`sw/c/`）和 C 运行时（`sw/crt/`）一起编译、链接，标准库是 picolibc：
  - `crt0.S` 是启动代码：设栈指针 `sp`、线程指针 `tp`（picolibc 把 `errno` 放在线程局部存储里），把 `.tbss`、`.bss` 清零，再调用 `main`。`main` 返回或调用 `exit()` 后停在停机字上，返回值在 `x10`。
  - `board.c` 把串口接成 `stdin`、`stdout`、`stderr`：`printf` 往串口发，`getchar` 从串口收；输出的 `\n` 变成 `\r\n`，串口终端才会换行。
  - `board.c` 里还有 `sleep_ms(毫秒)`（等一段时间）和 `beep(频率, 毫秒)`（从音频口放方波）。定时器寄存器在 C 里是 `TIMER_MS`。
  - `vga.c` 把屏幕当终端用：`vga_putc`、`vga_color`、`vga_clear`，或者 `fprintf(vga, ...)`，写满一屏自动往上滚。`printf` 仍然走串口。
  - `keyboard.c` 把扫描码翻译成按键（美式键盘布局，支持 Shift、Caps Lock；也处理 Ctrl，但板上收不到，见键盘一节。Shift 在见到松开码之前只对紧接着的一个键有效，见到之后按住多久就有效多久）：`kbd_getc()` 等下一个键，`kbd_poll()` 不等，没有就返回 −1。有字符的键返回字符，方向键、F1–F12 等返回 `KEY_UP`、`KEY_F1` 这样的常量。键盘不是 `stdin`，`getchar` 仍然读串口。
  - `board.h` 定义外设寄存器（`LED`、`SWITCHES`、`DISPLAY`、`UART_DATA`、`BUTTONS`、`VGA_TEXT`、`KEYBOARD` 等），C 程序 `#include "board.h"` 后直接读写。
  - 只有 RV32I，乘除法由编译器换成 libgcc 的函数调用（`__mulsi3`、`__divsi3` 等），比硬件慢得多。
  - `printf`/`scanf` 用 picolibc 的整数版：支持 `%d %u %x %c %s` 等，不支持 `%f`。默认版能打印浮点，但要多占约 12 KB。
- 改了 `romBytes`、`ramBytes`，要同时改 `link-boot.ld`、`link-unified.ld` 开头的 `__rom_size`、`__ram_size`，RAM 大小还要改 `sw/host/load.py` 里的 `RAM_BYTES`。
- **写入指令后再执行**：RISC-V 规定写完指令要执行 `fence.i` 才能保证取到新指令，目前接入 SoC 的核把 `fence.i` 当空指令。独立的 [A5 核](hw/spinal/minicpu/A5.md) 支持冲刷重取。当前 SoC 的实际效果：
  - 写完以后用跳转（`jal`、`jalr`、分支）跳过去执行，总能取到新指令，`sw` 后面紧跟 `jalr` 也可以。这是 bootloader 的用法，`sw/unified/copy_exec.S` 专门测这一点。
  - 流水线核会提前取指：如果 `sw` 写的是紧跟在它后面的第 1–3 条指令，那几条已经取进流水线，执行的是旧内容；第 4 条起才是新内容。`fence.i` 在这里也不起作用。不要这样写程序。
- `make -C sw` 为每个程序生成 `sw/build/<目录>/<名字>.hex`，每行一个 32 位字、写成 8 位十六进制，和课程汇编器的输出格式相同，所以课程汇编器生成的机器码也能直接装进来。哈佛布局的 `.hex` 只有代码段；统一布局的 `.hex` 是从存储器起始地址开始的完整镜像（代码、常量、有初值的数据）。同目录下还有反汇编 `.dump`，看波形时对照用。
- 程序是**外挂**的：CPU 的测试台和 SoC 都在构造时把一个 `.hex` 装进存储器（哈佛布局装进 IMEM，统一布局装进 RAM），换程序不用改硬件代码。Scala 里用 `minicpu.Program.build("tests/alu")` 汇编并读入一个程序。

### A 线：CPU 核

[流水线设计、逐周期示例和复跑命令](hw/spinal/minicpu/README.md)。A2 和 A3 使用独立的 `PipelineCore`，沿用 CoreIo，访存在 MEM 级，提交在 WB 级。扩展模式支持课程第 3.1 节的 37 条指令。SoC 默认用 A3 的核，已上板的单周期 `Core()` 仍可选。

| 阶段 | 内容 | 状态 |
|---|---|---|
| A0. 契约 | 和 B 线一起定 Core 接口 | ✅ |
| A1. 基础指令 | 课程基础分要求的 13 条：`add` `sub` `and` `or` `slt` `addi` `andi` `ori` `slti` `lw` `sw` `bne` `jal`，单周期实现 | ✅ 已上板 |
| A2. 流水线 | 用这 13 条指令做成五级流水线，处理数据冒险（前递、暂停）和控制冒险（冲刷），对外接口不变 | 已接入 SoC，板级仿真通过，未上板 |
| A3. 完整 RV32I | 在流水线上补齐其余指令（`lui` `auipc` `jalr`、全部分支、移位、字节和半字访存等），通过 [riscv-tests](https://github.com/riscv-software-src/riscv-tests) | 已接入 SoC，板级仿真通过，未上板 |
| A4. 扩展指令集 | [自研 RV32M 乘除法、六种 CSR 操作及机器模式中断](hw/spinal/minicpu/README.md#a4-乘除法和中断) | 核级仿真通过，未上板 |
| A5. 性能优化 | [独立 RV32IM 配置、FENCE.I、分支预测、存储数据前递、自研基 4 乘除法和基准对比](hw/spinal/minicpu/A5.md) | 核级仿真通过，未接入 SoC |

### B 线：向单片机迈进

| 阶段 | 内容 | 状态 |
|---|---|---|
| B0. 契约 | 和 A 线一起定 Core 接口和地址表 | ✅ |
| B1. 三层骨架 | SoC + BoardTop：分布式 RAM 存储器，开关、LED、数码管的 MMIO。CPU 还没好时，在仿真里直接驱动总线来测 | ✅ 已上板 |
| B2. 小单片机 | UART + Boot ROM + bootloader，比特流烧进 Flash 后，换程序只需用电脑通过串口下载，不用重新综合 | ⏳ 统一内存布局（Boot ROM + RAM）和 UART（echo 程序）已上板；C 程序（picolibc，`printf` 走串口，hello 程序）已上板；bootloader（[sw/host/load.py](sw/host/load.py) 从串口换程序）已上板；RAM 换成 64 KB 的 BRAM，已上板 |
| B3. 外设 | VGA 文字显示、PS/2 键盘、毫秒定时器、板上 1 MB SRAM 的控制器 | ⏳ VGA 文字显示已上板；PS/2 键盘已上板；毫秒定时器已上板；SRAM 待做 |
| B4. 白玉兰电脑 | Flash 里比特流后面的空间存 BIOS，SD 卡（SPI 模式，接扩展口）当硬盘，开机进命令行 | ⏳ 命令行（shell 程序）已上板；其余 🍰🍰 |

### 汇合点

| 里程碑 | 需要 | 效果 |
|---|---|---|
| M1. 第一次上板 | A1 + B1 | 用 13 条基础指令写、GCC 汇编的斐波那契程序在 EGo1 上运行，开关输入，数码管显示。✅ 已上板跑通 |
| M2. 跑 C 程序 | A3 + B2 | GCC 编译的 C 程序通过串口下载到流水线 CPU 上运行。✅ 已上板跑通（hello，用 load.py 下载） |
| M3. 白玉兰电脑 | A4 + B4 | 终极饼 |

## 验证方式

所有测试都走 SpinalHDL 自带的两条途径：

- **仿真验证**（`spinal.core.sim` + Verilator）：用 Scala 写参考模型当标准答案，逐周期比对，定向用例加随机用例。这是主要手段。
- **形式化验证**（`spinal.core.formal` + SymbiYosys）：对 ALU、译码器这类小部件做有界模型检查（BMC），让工具在所有输入组合里找反例。

A 线用 Scala 写的指令集模拟器（`CoreModel`）作参考模型，逐条指令比对；B 线的每个部件单独仿真，BoardTop 的仿真和 `FibTopSim` 同一个思路。具体怎么跑见下面的 [miniCPU](#minicpu) 一节。

## 目录结构

```
hw/
├── spinal/
│   ├── minicpu/              A 线：CPU 核（设计细节见 hw/spinal/minicpu/README.md）
│   │   ├── CoreBus.scala            两条线的契约：Core 的端口、复位 PC、停机字
│   │   ├── Core.scala               单周期 CPU 核（13 条指令）
│   │   ├── PipelineCore.scala       五级流水线，支持基础和扩展两种配置
│   │   ├── Decode.scala             流水线译码和操作数选择
│   │   ├── LoadStore.scala          小端字节通道、掩码和加载扩展
│   │   ├── Alu.scala                ALU
│   │   ├── MulDiv.scala             自研乘除法器（RV32M）
│   │   ├── MachineState.scala       CSR 和机器模式中断
│   │   ├── Program.scala            调用 GCC 汇编 sw/ 里的程序并读入机器码
│   │   ├── check.sh                 一条命令跑完 A 线的全部检查
│   │   ├── sim/                     仿真，以及只给仿真用的代码
│   │   │   ├── CoreSim.scala            CPU 仿真：定向测试 + 随机程序，逐条指令比对
│   │   │   ├── CoreModel.scala          参考模型：Scala 写的指令集模拟器
│   │   │   ├── CoreHarness.scala        测试电路：Core + IMEM + DMEM，程序从外面装进来
│   │   │   ├── RandomProgram.scala      随机测试程序生成器
│   │   │   ├── ExtendedPrograms.scala   RV32I 扩展指令的测试程序生成器
│   │   │   ├── MachinePrograms.scala    乘除法和中断的测试程序生成器
│   │   │   ├── MulDivSim.scala          乘除法器仿真
│   │   │   ├── MulDivModel.scala        乘除法参考模型
│   │   │   ├── MachineStateSim.scala    CSR、异常和中断仿真
│   │   │   ├── RiscvTestsSim.scala      复跑上游 riscv-tests
│   │   │   └── rv32ui/                  riscv-tests 的仿真专用头文件和链接脚本
│   │   └── formal/                  形式化验证
│   │       ├── AluFormal.scala          ALU
│   │       ├── PipelineFormal.scala     流水线的总线、暂停、停机和 x0 性质
│   │       └── MulDivFormal.scala       乘除法器的握手和结果保持
│   ├── soc/                  B 线：SoC 和 EGo1 板级顶层，依赖 minicpu
│   │   ├── MemoryLayout.scala       选存储器布局（MemoryLayout），两种布局共用的端口
│   │   ├── MemoryMap.scala          哈佛布局：IMEM、DMEM、地址译码
│   │   ├── UnifiedMemoryMap.scala   统一布局：Boot ROM、双端口 RAM、地址译码
│   │   ├── Peripherals.scala        LED/开关/数码管/UART/按键/音频/VGA/键盘/定时器寄存器，两种布局共用
│   │   ├── UartPort.scala           串口：SpinalHDL 的 UartCtrl 加收发 FIFO
│   │   ├── AudioPwm.scala           音频：采样 FIFO、8 kHz 采样节拍、PWM 输出
│   │   ├── VgaText.scala            VGA 文字显示：时序、字符内存、取字模、上色
│   │   ├── VgaFont.scala            8×16 点阵字模，256 个字符
│   │   ├── Ps2Port.scala            PS/2 键盘：滤毛刺、收帧、查校验、FIFO
│   │   ├── MsTimer.scala            毫秒定时器
│   │   ├── Soc.scala                Core + 存储器 + 串口 + 音频 + VGA + 键盘 + 定时器 + 停机，CoreKind 选核
│   │   ├── SevenSegment.scala       数码管扫描
│   │   ├── BoardTop.scala           EGo1 板级顶层：MMCM、复位、开关按键同步、引脚
│   │   └── sim/
│   │       ├── MemoryMapSim.scala       直接驱动总线测 MemoryMap
│   │       ├── MemoryMapModel.scala     哈佛布局地址表的参考模型
│   │       ├── UnifiedMemoryMapSim.scala    直接驱动总线测 UnifiedMemoryMap
│   │       ├── UnifiedMemoryMapModel.scala  统一布局地址表的参考模型
│   │       ├── PeripheralsModel.scala   外设寄存器的参考模型
│   │       ├── UartStreams.scala        两个 MemoryMapSim 共用的 UART 寄存器检查
│   │       ├── UartPortSim.scala        串口仿真：从引脚收发，看有没有丢字节、乱序
│   │       ├── UartSerial.scala         仿真里的电脑一端：按位收发串口帧
│   │       ├── UartLoader.scala         仿真里的 load.py：发 break，按 bootloader 的协议送程序
│   │       ├── MusicPc.scala            仿真里的 music.py：按请求送歌，可以故意丢字节、改字节
│   │       ├── BootSim.scala            bootloader 仿真：break 重启、装满 RAM、错误的长度和 CRC、传到一半断掉
│   │       ├── AudioPwmSim.scala        音频仿真：逐拍比对模型，从引脚量脉宽还原出采样
│   │       ├── AudioPwmModel.scala      AudioPwm 的逐拍参考模型
│   │       ├── AudioStreams.scala       两个 MemoryMapSim 共用的音频寄存器检查
│   │       ├── VgaTextSim.scala         VGA 仿真：每拍检查同步时序，每个像素比对模型
│   │       ├── VgaTextModel.scala       字符内存和画面的参考模型
│   │       ├── VgaMonitor.scala         仿真里的显示器：只看引脚，取出画面、认出文字、存成 PNG
│   │       ├── VgaStreams.scala         两个 MemoryMapSim 共用的 VGA 寄存器和字符内存检查
│   │       ├── Ps2PortSim.scala         键盘接口仿真：好帧一个不丢，坏帧、断帧、毛刺都不出错
│   │       ├── Ps2Keyboard.scala        仿真里的键盘：按位发 PS/2 帧，字符转扫描码
│   │       ├── MsTimerSim.scala         定时器仿真：逐拍检查读数，包括数满回到 0
│   │       ├── KeyStreams.scala         两个 MemoryMapSim 共用的键盘寄存器检查
│   │       ├── SocSim.scala             SoC 仿真：停机后冻结；统一布局跑 sw/unified/ 和 sw/c/
│   │       ├── SevenSegmentSim.scala    数码管仿真
│   │       └── BoardTopSim.scala        板级仿真：从引脚上看斐波那契、串口回显、按键、音频、VGA 和键盘的结果
│   ├── fibcalculator/        热身项目：斐波那契计算器
│   │   ├── FibCalculator.scala      计算器本体
│   │   ├── FibTop.scala             EGo1 板级顶层（开关、LED、数码管）
│   │   └── sim/
│   │       ├── FibCalculatorSim.scala   计算器仿真
│   │       ├── FibModel.scala           参考模型
│   │       └── FibTopSim.scala          板级顶层仿真
│   └── initial/              SpinalHDL 模板自带的示例，留作参考
├── vivado/
│   ├── soc/                  miniCPU 上板用的文件
│   │   ├── BoardTop.xdc             EGo1 引脚约束
│   │   ├── build.tcl                命令行综合、实现、生成比特流
│   │   ├── program.tcl              命令行下载到板子（断电丢失）
│   │   └── flash.tcl                命令行写进 SPI Flash（上电自动加载）
│   └── fibcalculator/        热身项目上板用的文件
│       ├── FibTop.xdc               EGo1 引脚约束
│       ├── FibTop_tb.v              Vivado 仿真用的 Verilog testbench
│       ├── build.tcl                命令行综合、实现、生成比特流
│       └── program.tcl              命令行下载到板子
└── gen/                      生成的 Verilog（不提交）
sw/                           跑在 miniCPU 上的程序
├── Makefile                  用 RISC-V GCC 汇编、编译、链接，导出 .hex 机器码和 .dump 反汇编
├── link.ld                   哈佛布局的链接脚本：代码从地址 0 开始
├── link-boot.ld              统一布局 Boot ROM 的链接脚本：从地址 0 开始
├── link-unified.ld           统一布局程序（汇编和 C）的链接脚本：从 RAM 的 0x0001_0000 开始，允许数据段
├── tests/                    CPU 测试程序，带手算的期望值
├── programs/                 上板运行的程序：fib.S（斐波那契）、echo.S（串口回显）、buttons.S（按键）、tone.S（音调）、
│                             play.S（放电脑串口送来的歌）、led_halt.S（测停机）
├── host/                     电脑端脚本：play.py（把歌转成采样，通过串口送给 play.S）、
│                             music.py（给 shell 的音乐播放器提供歌曲）、load.py（通过串口把程序送到板子上运行）
├── music/                    放歌用的音频文件，自己放进来，不提交
├── boot/                     统一布局的启动代码 boot.S（跳到 RAM，或者从串口收程序）
├── unified/                  统一布局的程序：led_halt、data（.rodata/.data）、copy_exec（写入指令再执行）、
│                             fib_table（查表的斐波那契）
├── c/                        统一布局的 C 程序：hello.c（printf 和 C 运行时的综合测试）、vga.c（屏幕：颜色、字符表、终端）、
│                             keyboard.c（键盘打字，显示在屏幕上）、
│                             shell.c（命令行，上板默认程序）
├── games/                    shell 里的游戏：snake.c（贪吃蛇）、tetris.c（俄罗斯方块）、game.c（共用的声音、随机数）
├── player/                   shell 里的音乐播放器：stream.c（按块向电脑要歌、缓冲、放音）、spectrum.c（FFT 算音柱）、
│                             music.c（界面和按键）
├── crt/                      C 运行时：crt0.S（启动代码）、board.c（串口当 stdin/stdout、延时、蜂鸣）、vga.c（屏幕当终端）、
│                             keyboard.c（扫描码翻译成按键）、board.h（外设寄存器）
└── build/                    make 的输出（不提交）
report/                       课程报告（LaTeX）：main.tex 是总报告，cpu/、soc/ 是各章，生成方法见 report/README.md
reference/
├── EGo1.xdc                  EGo1 官方引脚约束（包含板上所有外设）
├── Ego1_UserManual_v2.2.pdf  EGo1 用户手册
└── SI100B-miniCPU-Project.pdf  课程的项目要求与评分标准
AGENTS.md                     给 AI 编程助手看的项目说明（CLAUDE.md 引用它）
```

`hw/spinal/` 下每个文件夹是一个独立的 sbt 子项目，名字和文件夹名、Scala 的 package 名相同。包根目录只放硬件，仿真（`*Sim` 和它用的参考模型等）放在 `sim/`，形式化验证（`*Formal`）放在 `formal/`。子文件夹不改 package，运行命令照旧。

## 环境

| 工具 | 用途 |
|---|---|
| JDK（本地用 17）和 [sbt](https://www.scala-sbt.org/) | 编译 SpinalHDL、生成 Verilog |
| [Verilator](https://www.veripool.org/verilator/) | SpinalHDL 仿真 |
| RISC-V GCC 工具链（`riscv-none-elf-gcc` + picolibc，按下面的步骤自己编译） | 汇编、编译、链接测试程序和 C 程序 |
| [SymbiYosys](https://github.com/YosysHQ/sby)（例如装 [oss-cad-suite](https://github.com/YosysHQ/oss-cad-suite-build)） | SpinalHDL 形式化验证 |
| Vivado | 综合、实现、下载到板子 |
| GTKWave 或 Surfer（可选） | 看仿真波形 |

仓库里也有 mill 的配置 `build.sc`，但平时用的是 sbt。

**编译 RISC-V GCC 工具链**：用助教的 [GCCNone](https://github.com/liyuxuan3003/GCCNone)，它下载 binutils 2.45、GCC 15.2.0、picolibc 1.8.10 的源码并编译，装到 `/opt/riscv-none-elf`，里面有 `rv32i/ilp32` 的库。

```sh
sudo apt install build-essential libgmp-dev libmpfr-dev libmpc-dev meson ninja-build texinfo
sudo mkdir -p /opt/riscv-none-elf && sudo chown $USER:$USER /opt/riscv-none-elf
git clone https://github.com/liyuxuan3003/GCCNone.git && cd GCCNone
PATH="$PATH:/opt/riscv-none-elf/bin" make JOBS=3     # 编 picolibc 时要在 PATH 上找到刚装好的 gcc
echo 'export PATH="$PATH:/opt/riscv-none-elf/bin"' >> ~/.zprofile   # bash 用 ~/.profile
```

- `JOBS` 是并行编译的任务数。GCC 有几个源文件编译时每个要占好几 GB 内存，并行太多会被系统杀掉（报 `Killed signal terminated program cc1plus`）；WSL 默认 8 GB 内存，用 3。中途失败了改小 `JOBS` 重跑 `make`，会接着编。
- `sw/Makefile` 和 `Program.scala` 先在 PATH 上找 `riscv-none-elf-gcc`，找不到就用 `/opt/riscv-none-elf/bin/` 里的，所以 PATH 没设好也能用。想换别的工具链，`make -C sw CROSS=<前缀>`。

## miniCPU

下面的命令都在仓库根目录运行。仿真和生成 Verilog 时会自动调用 `make -C sw` 汇编要用的程序，不用先手动 make。

### 仿真和形式化验证

```sh
sbt "minicpu/runMain minicpu.CoreSim"         # CPU：sw/tests/ 的定向测试 + 200 个随机程序
sbt "minicpu/runMain minicpu.AluFormal"       # ALU 形式化验证（BMC），需要 sby 在 PATH 上
sbt "soc/runMain soc.MemoryMapSim"            # 哈佛布局的存储器和外设寄存器，直接驱动总线来测
sbt "soc/runMain soc.UnifiedMemoryMapSim"     # 统一布局的 Boot ROM、RAM 和外设寄存器，两组大小各测一遍
sbt "soc/runMain soc.SevenSegmentSim"         # 数码管扫描
sbt "soc/runMain soc.UartPortSim"             # 串口：定向用例、FIFO 满、两个方向同时随机收发
sbt "soc/runMain soc.AudioPwmSim"             # 音频：逐拍比对模型，从引脚的脉宽检查放出的采样和顺序
sbt "soc/runMain soc.VgaTextSim"              # VGA：每拍检查同步时序，整幅画面逐像素比对模型，滚屏
sbt "soc/runMain soc.Ps2PortSim"              # 键盘接口：所有字节、真实键盘的速度、FIFO 满、坏帧、断帧、毛刺
sbt "soc/runMain soc.MsTimerSim"              # 毫秒定时器：逐拍检查，数满后回到 0
sbt "soc/runMain soc.BootSim"                 # bootloader：上电直接运行程序；各种长度的 break；程序装满 RAM；
                                              #   错误的长度和 CRC；传到一半断掉。可以加参数只跑一部分：
                                              #   breaks、images、refused，几部分可以同时跑
sbt "soc/runMain soc.SocSim"                  # SoC 跑 led_halt：停机后 CPU 冻住，输出保持（三种核各一遍）；
                                              #   统一布局跑 sw/unified/ 和 sw/c/ 里带 expect: 的程序（rv32i 核）
sbt "soc/runMain soc.BoardTopSim"             # 板级顶层跑 fib：拨不同开关，从引脚上读出数码管和 LED；
                                              #   跑 echo：从串口发 256 个字节，检查原样发回；
                                              #   跑 buttons：按下 32 种按键组合，看 LED 和数码管；
                                              #   跑 tone：从音频引脚的脉宽还原出锯齿波的采样；
                                              #   跑 play：模拟电脑按请求送 600 个采样，检查音频引脚按顺序全部放出
                                              #   （三种核各一遍；rv32i 核再测一遍电脑晚开、板子超时重新请求）；
                                              #   统一布局跑 fib_table 和 C 程序 vga（rv32i 核）：从 VGA 引脚认出屏幕上的
                                              #   字，再从串口打字直到滚屏，画面存成 simWorkspace/BoardTop/vga*.png；
                                              #   跑 C 程序 keyboard：从 PS/2 引脚敲遍所有字符和功能键，看屏幕；
                                              #   跑 C 程序 shell：敲命令，看屏幕、LED 和数码管上的结果，
                                              #   sleep 等了多久，beep 从音频引脚放出的波形；
                                              #   玩贪吃蛇：看着屏幕把蛇开到食物那里，再撞墙、重开、退出；
                                              #   玩俄罗斯方块：摆到消行为止，每个像素都和 TetrisModel 比对；
                                              #   再测下落和长按的时间、结束、重开、退出；
                                              #   放歌：电脑晚开、传输中丢字节和错字节，音频引脚放出的采样仍然一个不差；
                                              #   纯音只让对应的音柱升起；暂停、音量、快进、切歌、退出；
                                              #   从 shell 通过串口换成 hello、fib_table，再换回 shell
                                              #   可以加参数只跑一部分：single、pipeline、rv32i、fib_table、
                                              #   vga、keyboard、shell、shell_edit、shell_color、shell_time、snake、tetris、
                                              #   tetris_time、music、music_keys、boot，
                                              #   工作目录变成 simWorkspace/parts_<参数>/，几部分可以同时跑
```

统一布局的 `SocSim` 每一拍都拿参考模型 `UnifiedMemoryMapModel` 比对取指、读写，并检查每条执行完的指令就是它所在地址此刻存着的字，所以 CPU 执行了被 `sw` 改写之前的旧指令会直接报错。程序发给串口的字节都记下来。停机后再核对 `expect:` 行（包括串口输出）和整个 RAM。

`CoreSim` 是课程要求的 testbench。每个测试程序装进 `CoreHarness` 的 IMEM 后开始运行：

1. **逐条比对**：CPU 每执行完一条指令，就和参考模型 `CoreModel` 执行同一条指令的结果比对，包括 PC、指令、写回的寄存器和值、`lw`/`sw` 的地址和数据。
2. **停机后比对**：取到停机字后，32 个寄存器和整个 DMEM 都和参考模型比对一遍。
3. **手算期望值**：再核对测试程序里手写的 `# expect:` 行，这是独立于参考模型的第二个答案来源。

不一致时，报错会写出是哪个测试、哪个寄存器或地址，以及期望值和实际值，例如：

```
tests/compare: instruction 3 at pc 0x00000008 (slt x3, x1, x2): x3 expected 0x00000001, actual 0x00000000
```

波形在 `simWorkspace/<组件名>/test/wave.fst`，对照 `sw/build/` 下的 `.dump` 反汇编看。

### 写测试程序

在 `sw/tests/` 里新建一个 `.S` 文件，`CoreSim` 会自动把它加进来。下面的两行 `# expect:` 是手算的期望值：程序停机时 x10 应该等于 55，DMEM 地址 0x100 处的字应该等于 0x37（一行只写一个，后面不能再跟注释）。

```asm
# expect: x10 = 55
# expect: mem[0x100] = 0x37

        addi x10, x0, 55
        addi x1, x0, 0x37
        sw   x1, 0x100(x0)
        .word 0x00100073        # 停机
```

只用课程汇编器也认识的写法：寄存器写成 `x0`–`x31`，只用 13 条指令（不用 `li`、`mv`、`j` 这些伪指令），除了 `.word` 不用其他伪操作，注释用 `#`。这样同一批测试以后也能拿来检查我们自己的 Python 汇编器。用了 13 条以外的指令时，参考模型会直接报错。

### 写 C 程序

在 `sw/c/` 里新建一个 `.c` 文件，`SocSim` 会自动把它加进来，在统一布局的 rv32i 核上运行。仿真里开关是 `0x3c`，按键是 `0x0a`。期望值写在 `//` 注释里，一行一个：

```c
// expect: uart = "sum=55\r\n"
// expect: led = 0x37
// expect: x10 = 0
#include <stdio.h>
#include "board.h"

int main(void) {
  int sum = 0;
  for (int i = 1; i <= 10; i++) sum += i;
  printf("sum=%d\n", sum);
  LED = 0x37;
  return 0;
}
```

- `uart = "..."` 是程序发给串口的内容，可以写好几行，按顺序拼起来比对，必须和实际输出一字不差。转义写法和 C 一样（`\r`、`\n`、`\\`、`\"`、`\x41`）。注意 `printf` 的 `\n` 实际发出的是 `\r\n`。没有 `uart` 行，就要求程序什么都不发。
- `led`、`seg` 是停机时 LED 和数码管寄存器的值，`x10` 是 `main` 的返回值，写法和汇编测试的 `# expect:` 相同。
- `sw/c/hello.c` 是完整的例子：`printf`、有符号乘除法、`.rodata`/`.data`/`.bss`、递归和 `errno` 都用到了。
- 只编译不仿真：`make -C sw build/c/hello.hex`，反汇编（夹着 C 源码）在 `sw/build/c/hello.dump`。

- 往屏幕上显示用 `fprintf(vga, "...")`，`sw/c/vga.c` 是例子。`SocSim` 不检查屏幕内容，屏幕由 `BoardTopSim` 检查。

### 生成 Verilog

```sh
sbt "soc/runMain soc.BoardTopVerilog"               # → hw/gen/soc/BoardTop.v，IMEM 里装 sw/programs/fib.S，默认核 rv32i
sbt "soc/runMain soc.BoardTopVerilog programs/echo" # 串口回显，见下面"板上操作（echo 程序）"
sbt "soc/runMain soc.BoardTopVerilog programs/buttons"  # 按键，见下面"板上操作（buttons 程序）"
sbt "soc/runMain soc.BoardTopVerilog programs/tone"     # 音调，见下面"板上操作（tone 程序）"
sbt "soc/runMain soc.BoardTopVerilog programs/play"     # 放歌，见下面"板上操作（play 程序：放歌）"
sbt "soc/runMain soc.BoardTopVerilog tests/loop"    # 换成别的程序，这里是 sw/tests/loop.S
sbt "soc/runMain soc.BoardTopVerilog single"        # 换核：single、pipeline 或 rv32i，可以和程序名一起写
sbt "soc/runMain soc.BoardTopVerilog unified"       # 统一布局，RAM 里装 sw/c/shell.c，见下面"用串口换程序"
sbt "soc/runMain soc.BoardTopVerilog unified/data unified"   # 统一布局换程序：程序要在 sw/unified/ 或 sw/c/ 里
sbt "soc/runMain soc.BoardTopVerilog c/hello unified"        # C 程序，见下面"板上操作（hello 程序：C）"
sbt "soc/runMain soc.BoardTopVerilog c/vga unified"          # VGA 屏幕，见下面"板上操作（vga 程序）"
sbt "soc/runMain soc.BoardTopVerilog c/keyboard unified"     # 键盘，见下面"板上操作（keyboard 程序）"
sbt "soc/runMain soc.BoardTopVerilog c/shell unified"        # 命令行，见下面"板上操作（shell 程序：命令行）"
sbt "minicpu/runMain minicpu.CoreVerilog"           # → hw/gen/minicpu/Core.v，只有 CPU 核，单独看用
```

程序的机器码直接写进 `BoardTop.v` 里 IMEM（统一布局是 Boot ROM 和 RAM）的初值，所以 Vivado 只需要这一个 Verilog 文件。统一布局的 `fib_table` 在板上的操作和 fib 程序相同。统一布局在板上换程序不用重新综合，见下面的[用串口换程序](#用串口换程序bootloader)；哈佛布局要重新生成 Verilog，再重新综合。

### 上板（EGo1）

和斐波那契计算器的步骤一样，只是文件换成：

- 图形界面：Design Sources 加入 `hw/gen/soc/BoardTop.v`，Constraints 加入 `hw/vivado/soc/BoardTop.xdc`。
- 命令行：

  ```sh
  vivado -mode batch -source hw/vivado/soc/build.tcl     # 输出在 hw/vivado/soc/build/
  vivado -mode batch -source hw/vivado/soc/program.tcl   # 下载 BoardTop.bit，断电后丢失
  vivado -mode batch -source hw/vivado/soc/flash.tcl     # 或者：把 BoardTop.bin 写进板上的 SPI Flash
  ```

`program.tcl` 只把设计装进 FPGA，断电就没了。`flash.tcl` 把它写进板上的 SPI Flash（N25Q32，3.3 V，见用户手册第 5 节），以后每次上电 FPGA 都会自己从 Flash 读出设计，不用再接电脑下载。上电后要等几秒，FPGA 读完 Flash 后 D24 灯亮，程序才开始运行。想换回别的设计，重新跑一次 `flash.tcl` 就会覆盖；用 `program.tcl` 临时下载也可以，但下次上电又会从 Flash 启动。

整个 SoC 跑在 25 MHz 上。如果 `build.tcl` 报时序不满足（WNS < 0），就把 [BoardTop.scala](hw/spinal/soc/BoardTop.scala) 里的 `CLKOUT0_DIVIDE_F` 调大、`socFrequency` 相应调小（例如 50.0 对应 20 MHz），再重新生成 Verilog。

### 用串口换程序（bootloader）

统一布局的设计上板一次以后，换程序只要一条命令，几秒钟，不用 Vivado。比特流里自带 shell，每次上电都先进 shell。

1. 只做一次：`sbt "soc/runMain soc.BoardTopVerilog unified"`，综合，用 `flash.tcl` 写进 Flash（或者用 `program.tcl` 下载）。
2. 电脑上装 pyserial：`pip install pyserial`。串口号见"板上操作（echo 程序）"；占着这个串口的终端要先关掉。
3. 送程序：

   ```sh
   python sw/host/load.py COM3 c/hello --terminal    # Windows；Linux 把 COM3 换成 /dev/ttyUSB0
   python sw/host/load.py COM3 unified/fib_table
   python sw/host/load.py COM3 c/shell               # 换回 shell
   ```

- 板子正在跑什么都行，死循环、已经停机也行：脚本先发一个 break，CPU 就会重启进 bootloader。
- `--terminal` 表示送完以后接着当串口终端用，`printf` 的输出显示在这里，按 Ctrl+] 退出。
- 送过去的程序断电就没了，重新上电又是比特流里的程序（要用 `flash.tcl` 写过 Flash）。
- 有 `make` 的电脑上，脚本会先编译程序。Windows 上一般没有，先在 WSL 里运行 `make -C sw build/c/hello.hex`，再在 Windows 里运行脚本；程序改了忘记重新编译时脚本会提醒。
- 在 WSL 里直接运行脚本，要先用 [usbipd-win](https://github.com/dorssel/usbipd-win) 把板子接进 WSL：
  - 只做一次：Windows 管理员 PowerShell 里 `winget install usbipd`，重新打开后 `usbipd bind --hardware-id 0403:6010`；WSL 里 `sudo usermod -aG dialout $USER`，再重新登录 WSL。
  - 每次插上板子或重启 WSL 后：PowerShell 里 `usbipd attach --wsl --hardware-id 0403:6010`。串口是 `/dev/ttyUSB1`（`ttyUSB0` 是 JTAG 那一路）。
  - JTAG 和串口是同一个 USB 设备，接进 WSL 以后 Windows 上的 Vivado 就找不到板子了。要下载比特流，先 `usbipd detach --hardware-id 0403:6010`。
- 只能送 `sw/c/` 和 `sw/unified/` 里的程序。改了硬件（`hw/spinal/`）或 `boot.S`，还是要重新综合。

数码管显示 bootloader 的状态：

| 数码管 | 意思 |
|---|---|
| `B0070000` | 等电脑送程序 |
| `B007nnnn` | 正在收，已经收了 `nnnn` 字节（十六进制） |
| `B007EEEE` | 长度或校验和不对，程序没有运行。再送一次就行 |

协议写在 [sw/boot/boot.S](sw/boot/boot.S) 开头。程序开始运行时，RAM 里镜像以外的部分和外设寄存器都是 0，和上电时一样；只有屏幕上还留着上一个程序的字。

### 板上操作（fib 程序）

| 板上资源 | 作用 |
|---|---|
| 8 个拨码开关 | 输入 n，`sw[0]`（P5 引脚）是最低位 |
| LED 0–7 | 显示 n |
| 8 位数码管 | 十六进制显示 fib(n)，拨动开关后立刻更新 |
| 最右边数码管的小数点 | 程序停机后点亮（fib 程序不停机，跑测试程序时才会亮） |

开关值和数码管显示的对应关系和斐波那契计算器相同：10 → `00000037`，20 → `00001A6D`，47 → `B11924E1`。

### 板上操作（echo 程序）

用 `programs/echo` 生成 Verilog 再综合、下载。电脑通过 USB 线接板子的 UART 口（和下载比特流的 JTAG 不是同一个口）。

1. 电脑上找到板子的串口：Windows 在设备管理器的"端口 (COM 和 LPT)"里（例如 `COM3`）；Linux 一般是 `/dev/ttyUSB0`。
2. 用串口终端打开它，设置 **115200 波特，8 数据位，无校验，1 停止位，无流控**。Windows 可以用 PuTTY（Connection type 选 Serial）；Linux 可以用 `picocom -b 115200 /dev/ttyUSB0`（退出按 Ctrl-A Ctrl-X）。
3. 敲键盘：每个字符都会被板子原样发回，显示在终端里。

| 板上资源 | 作用 |
|---|---|
| 串口 | 收到的每个字节原样发回 |
| LED 0–7 | 最后收到的字节（例如敲 `A` 是 `0x41`，LED 0 和 LED 6 亮） |
| 8 位数码管 | 一共收到了多少个字节，十六进制 |

终端里看不到字时，看数码管：数字在增加，说明板子收到了，问题在发送方向；数字不动，说明板子没收到，先检查端口和波特率。

### 板上操作（hello 程序：C）

用 `c/hello unified` 生成 Verilog 再综合。程序一开始运行就往串口打印 5 行，然后停机，只打印这一次，所以**先打开串口终端**（设置和 echo 程序相同），再用 `program.tcl` 下载。终端里应该看到：

```
Hello from C on miniCPU!
sw=60 sw*sw=3600 1000/sw=16 1000%sw=40 -1000/sw=-16 -1000%sw=-40
fib(12)=144 sum=140 counter=240
strtol: 2147483647 errno=34
hex: beef 00C0FFEE neg: -42
```

第 2、3 行的数字取决于下载时开关拨成多少，上面是开关为 `0x3c`（`sw[5:2]` 拨上）时的结果。开关全为 0 时第 2 行是 `sw=0 sw*sw=0 1000/sw=-1 1000%sw=1000 -1000/sw=1 -1000%sw=-1000`：C 语言里除以 0 没有规定结果，libgcc 的除法按 RISC-V 除法指令的规定算（商全 1，即 −1；余数等于被除数），被除数是负数时再把符号加回去，所以商变成 1。停机后 LED 显示 `0xf0`（LED 4–7 亮），数码管显示 sw × sw 的十六进制，最右边的小数点亮。

### 板上操作（buttons 程序）

用 `programs/buttons` 生成 Verilog 再综合、下载。

| 板上资源 | 作用 |
|---|---|
| 5 个按键 S0–S4 | 按住哪个，对应的灯就亮，可以同时按几个 |
| LED 0–4 | LED *i* 显示按键 S*i*：右 S0 → LED 0，下 S1 → LED 1，中 S2 → LED 2，左 S3 → LED 3，上 S4 → LED 4 |
| 8 位数码管 | 按键寄存器的值，十六进制（例如同时按住上和右是 `00000011`） |

### 板上操作（tone 程序）

用 `programs/tone` 生成 Verilog 再综合、下载。耳机或有源音箱接板上的音频口。**先把音量调小，耳机先不要戴上**，确认有声音、音量合适再戴。

| 板上资源 | 作用 |
|---|---|
| 8 个拨码开关 | 音高：62.5 Hz × 开关值。例如 7（`sw[0]`–`sw[2]` 拨上）是 437.5 Hz，8 是 500 Hz；全部拨下是静音 |
| LED 0–7 | 开关值 |
| 音频口 | 锯齿波，音量是满幅的一半 |

### 板上操作（play 程序：放歌）

电脑把歌转成每秒 8000 个、8 位、单声道的采样，通过串口一边送，板子一边放。串口每秒能送约 11520 个字节，比板子放的 8000 个多，所以电脑不能想发就发：板子每发一个字节，表示"再送这么多个采样来"（固定 64 个），电脑就只送这么多。板子只在音频 FIFO 放得下时才要，所以送来的采样不会因为 FIFO 满了被丢掉。电脑的脚本还没打开串口时，板子发出的请求会丢掉；板子一段时间（零点几秒）收不到字节，就会重新要，所以先开板子还是先开脚本都行。细节见 [sw/programs/play.S](sw/programs/play.S)。

准备（电脑上，只做一次）：

- 装 ffmpeg，用来把 mp3、aac 等格式转成采样。Windows：`winget install ffmpeg`（装完重新打开终端）；Ubuntu/WSL：`sudo apt install ffmpeg`。
- 装 pyserial：`pip install pyserial`。
- 脚本要直接打开板子的串口。板子插在 Windows 上时，在 Windows 里运行脚本最简单；WSL2 默认看不到 USB 串口，要先用 usbipd-win 把它接进 WSL。

步骤：

1. 用 `programs/play` 生成 Verilog 再综合、下载。耳机或有源音箱接板上的音频口，**先把音量调小**。
2. 把歌放进 `sw/music/`，然后运行（端口号见"板上操作（echo 程序）"）：

   ```sh
   python sw/host/play.py COM3 sw/music/song.mp3            # Windows
   python sw/host/play.py /dev/ttyUSB0 sw/music/song.mp3    # Linux
   ```

   `--volume 0.3` 调音量（默认 0.5，声音失真就调小），`--start 60` 从第 60 秒开始放。

不连板子也能先听听效果：`python sw/host/play.py --preview sw/music/preview.wav sw/music/song.mp3` 把转换结果存成 WAV（放在 `sw/music/` 里就不会被 git 当成新文件），在电脑上播放。板子上听到的就是这个音质。

| 板上资源 | 作用 |
|---|---|
| 串口 | 收采样，发请求 |
| 音频口 | 放歌 |
| LED 0–7 | 当前的采样值，随音乐闪烁 |
| 8 位数码管 | 一共收到了多少个采样，十六进制（每秒增加 8000 = `0x1F40`） |

脚本提示"2 秒没有收到板子的请求"时，先看板子上下载的是不是 `play` 程序，再检查串口号。数码管的数字在增加但没有声音，检查音频线和音量。

### 板上操作（vga 程序）

用 `c/vga unified` 生成 Verilog 再综合、下载。用 VGA 线把显示器接到板子的 VGA 口；显示器要在菜单里选 VGA（模拟）输入。

屏幕上应该看到：

| 位置 | 内容 |
|---|---|
| 最上面一行 | 蓝底白字的标题，蓝条从屏幕最左到最右 |
| 左边 16 行 | 16 种颜色的色条，旁边写着颜色的名字 |
| 右边 16 行 | 256 个字符的字符表 |
| 下面 | `> ` 提示符。用串口终端（设置和 echo 程序相同）打字，字会以绿色出现在屏幕上；按回车换行，打满一屏后往上滚 |

数码管显示一共收到了多少个字节。

色条用来检查接线：色条的颜色和旁边的名字对不上，是红绿蓝接混了；浅灰（7）看起来比深灰（8）还暗，是同一种颜色的 4 根线高低位接反了。

没有画面时，先看显示器提示什么：提示“无信号”，检查线、输入选择和约束里的 `vga_hs`、`vga_vs`；提示“超出范围”，检查时钟是不是 25 MHz。画面左右偏一点，用显示器的“自动调整”。 用转接器接 HDMI 显示器时，要买“VGA 转 HDMI”（VGA 输入、HDMI 输出，带 USB 供电），常见的“HDMI 转 VGA”方向相反，用不了。

### 板上操作（keyboard 程序）

用 `c/keyboard unified` 生成 Verilog 再综合、下载。VGA 口接显示器，**USB 键盘直接插在板上的 J4 口**（USB-A 母口），不要经过集线器。

| 板上资源 | 作用 |
|---|---|
| 屏幕 | 打的字以绿色出现，回车换行，退格删字。方向键、Home、Delete、F1–F12 等显示名字，例如黄色的 `<Up>`；Esc 显示 `^[`，Tab 显示 `^I`。Ctrl、Alt、Num Lock 没有反应 |
| 8 位数码管 | 键盘最近发来的 4 个字节，十六进制，最新的在最右边。敲一下 `A`，右边 6 位应该是 `1CF01C` |
| LED 0–15 | 最近一个键的编码（例如 `a` 是 `0x61`） |

依次试：字母、Shift + 数字、Caps Lock、按住一个键不放（应该重复）、方向键。

没有反应时，先看数码管：

- 数码管不动：FPGA 没收到任何字节。换一个普通的有线键盘试（带灯效、带集线器或无线接收器的键盘，PIC24 不一定认识）；检查约束里的 `ps2_clk`、`ps2_data`。
- 数码管在变但屏幕上没有字：扫描码收到了，问题在翻译。对照 [keyboard.c](sw/crt/keyboard.c) 里的表看扫描码对不对，例如 Caps Lock 应该是 `14F014`，上方向键是 `63F063`。

### 板上操作（shell 程序：命令行）

用 `c/shell unified` 生成 Verilog 再综合、下载。显示器和键盘的接法和 keyboard 程序相同。屏幕上出现 `> ` 和一个方块光标，就可以敲命令了：

| 命令 | 作用 | 例子 |
|---|---|---|
| `help` | 列出所有命令 | |
| `clear` | 清屏 | |
| `echo 文字` | 原样显示文字（连续的空格变成一个） | `echo hello` |
| `led [n]` | 把 n 显示在 LED 上（0–65535）；不写 n 就显示当前值 | `led 0x5555` |
| `seg [n]` | 把 n 以十六进制显示在数码管上；不写 n 就显示当前值 | `seg 0xdeadbeef` |
| `sw` | 显示开关的值 | |
| `btn` | 显示正按着哪些按键 | 按住 S1 再回车，显示 `S1` |
| `fib n` | 第 n 个斐波那契数（n ≤ 47） | `fib 47` → `2971215073` |
| `color 字色 [背景色]` | 换之后输出的颜色，0–15，编号见 VGA 一节；接着 `clear` 能让整屏换背景 | `color 14 1` 是蓝底黄字 |
| `peek 地址 [n]` | 显示从这个地址开始的 n 个字（最多 64 个） | `peek 0x10000 8` 看程序自己的机器码 |
| `poke 地址 值` | 往这个地址写一个字 | `poke 0xfffff800 0xff` 点亮 8 个 LED |
| `uptime` | 上电以后过了多久，时:分:秒.毫秒（用 `load.py` 换程序不会清零） | `0:01:23.456` |
| `sleep 毫秒` | 等一段时间，最多 60000。等的时候敲的字之后才显示，敲多了会丢 | `sleep 1000` |
| `beep [频率 [毫秒]]` | 从音频口放一声，频率 0–4000 Hz（0 是静音），最长 10000 毫秒；不写就是 1000 Hz、200 毫秒。**先把音量调小** | `beep 440 500` |
| `snake` | 贪吃蛇，见下文 | |
| `tetris` | 俄罗斯方块，见下文 | |
| `music` | 音乐播放器，放电脑里的歌，见下文 | |
| `keys` | 显示键盘发来的扫描码，按 Esc 结束。最前面的 `f0 5a` 是松开回车。`[11, 422]` 表示收到了 11 位但不合格被丢掉，后面是最后 11 位的十六进制 | 按一下 `A`，显示 `1c f0 1c` |

- 数字可以写十进制或 `0x` 开头的十六进制，地址必须是 4 的倍数。
- 编辑：左右方向键、Home、End 移动光标，退格和 Delete 删字，上下方向键翻出最近 8 条命令，Esc 清空这一行。能收到 Ctrl 的键盘还可以用 Ctrl+C 放弃这一行。一行最多 77 个字符。
- `poke` 什么都不拦：写到程序自己的地址（从 `0x00010000` 起约 47 KB，还有 RAM 末尾的栈）会把命令行弄坏，重新下载就恢复。`peek` 读键盘和串口的数据寄存器会取走一个字节。
- 加命令：在 [sw/c/shell.c](sw/c/shell.c) 里写一个函数，再在 `commands` 表里加一行。

### 板上操作（贪吃蛇）

在 shell 里敲 `snake`。改了游戏不用重新综合，用 [load.py](#用串口换程序bootloader) 把 `c/shell` 再送一次就行。

| 按键 | 作用 |
|---|---|
| 方向键 | 开始、转弯。一步之内可以连按两下，会依次转 |
| 空格 | 暂停；再按空格或方向键继续；结束后再来一局 |
| Esc | 回到命令行 |

- 黄色是蛇头，绿色是身体，红色是食物，灰色是墙。撞到墙或自己就结束，占满全场就赢。
- 分数显示在屏幕最上面和数码管上（十进制）。最高分记到断电或重新送程序为止。
- 开始时每步 150 毫秒，每吃一个快 2 毫秒，最快 60 毫秒。吃到食物和结束时音频口会响。
- 代码在 [sw/games/snake.c](sw/games/snake.c)，和 shell 编译在一起。

### 板上操作（俄罗斯方块）

在 shell 里敲 `tetris`，按回车开始。

| 按键 | 作用 |
|---|---|
| 左、右 | 移动一格；按住 0.17 秒后连续移动 |
| 上 | 顺时针转。贴着墙、地面或别的方块转不开时，会自动挪开一点 |
| 下 | 按住加速下落，每行 50 毫秒 |
| 空格 | 直接落到底。按住不放也只落一块 |
| P | 暂停，再按一次继续 |
| Esc | 回到命令行 |

- 浅色的点标出方块会落在哪里，右边是下一块。七种方块每七个一轮，一轮里各出现一次。
- 方块落地后还有 0.5 秒可以挪动或旋转，然后固定。新方块没有地方放就结束，按回车再来一局。
- 一次消 1、2、3、4 行得 100、300、500、800 分，再乘以当前级数。按住下键每行 1 分，空格每行 2 分。分数也显示在数码管上（十进制），最高分记到断电或重新送程序为止。
- 每消 10 行升一级。第 1 级每 800 毫秒落一行，第 12 级最快，70 毫秒一行。落地、消行和结束时音频口会响。
- 代码在 [sw/games/tetris.c](sw/games/tetris.c)。

### 板上操作（音乐播放器）

歌在电脑上，通过串口送过来；选歌、暂停、快进、调音量都在板子上用键盘操作。不用重新综合，板子上已经是带 bootloader 的 shell 时，用 [load.py](#用串口换程序bootloader) 把 `c/shell` 再送一次就行。

1. 准备和 play 程序相同：电脑上装好 ffmpeg 和 pyserial。耳机或有源音箱接音频口，**先把音量调小，耳机先不要戴上**。
2. 在电脑上运行，后面写歌或者放歌的文件夹，最多 12 首：

   ```sh
   python sw/host/music.py COM3 sw/music                    # Windows
   python sw/host/music.py /dev/ttyUSB0 a.mp3 b.flac        # Linux
   ```

3. 在板子的 shell 里敲 `music`，屏幕上出现歌单，按回车开始放。先做第 2 步还是第 3 步都行。

| 按键 | 作用 |
|---|---|
| 上、下、回车 | 选歌、从头放选中的歌 |
| 空格 | 暂停，再按一次继续 |
| 左、右 | 后退、前进 5 秒 |
| N、P | 下一首、上一首。一首放完自动放下一首，最后一首之后回到第一首 |
| `+`（或 `=`）、`-` | 音量，0–16 级，开始时是 8 |
| Esc | 回到命令行 |

- 屏幕中间是 16 根音柱，从左到右是 62.5 Hz 到 4000 Hz，越高表示这个音高的声音越强，高两格是两倍。LED 是总音量，数码管左边 4 位是放到了几分几秒，右边 4 位是总长。
- 音质和 play 程序一样，每秒 8000 个采样、8 位，大约是电话的音质。脚本会把每首歌放大到不失真的最大音量，音量只在板子上调。
- 歌名取自文件名。屏幕的字符集里没有汉字，显示不了的字会去掉；全是汉字的就叫 `Song 1`、`Song 2`，想看到歌名就把文件改成拼音或英文名。
- 显示 `Waiting for the PC`：检查脚本是不是在运行、串口号对不对。放到一半把脚本关掉，再打开后会从断的地方接着放。换了歌单，要按 Esc 退出再敲一次 `music`。
- 用 usbipd-win 把板子接进 WSL 后会出现两个口，`/dev/ttyUSB0` 和 `/dev/ttyUSB1`，实测串口是 `/dev/ttyUSB1`。
- 脚本运行时占着串口，`load.py` 和串口终端要等它关掉（Ctrl+C）才能用。

工作方式：板子按编号要数据（第几首歌的第几块，一块 256 个采样），电脑只管回答，不记录放到了哪里。板子在 RAM 里存着约 2 秒，数据丢了或错了就重新要。协议写在 [stream.h](sw/player/stream.h) 开头；音柱是 CPU 用 128 点 FFT 算的，见 [spectrum.c](sw/player/spectrum.c)；界面在 [music.c](sw/player/music.c)。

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
