# CPU 核章节

课程第 2.4、2.5、3 和 6 节中涉及 CPU 核的内容集中在 [core.tex](core.tex)。[六页预览](preview.pdf) 使用独立排版，图表均在正文中用 TikZ 与 LaTeX 绘制，无外链图片和绝对路径。[验证记录](evidence.txt) 为主分支 `ca40d11` 完整核级回归的控制台摘录，包括 A2 的 24 拍轨迹、各配置通过数及 A4/A5 基准。

## 合入组长的总报告

如果主文件为 `report/main.tex`，在支持中文的 XeLaTeX 主文档中按以下方式引用。已有宏包不必重复加载。正文从 `\section` 开始，沿用主文档编号。标签以 `siCPU-` 区分，例如 `\ref{fig:siCPU-path}` 和 `\ref{tab:siCPU-perf}`。

```tex
% Preamble
\usepackage{amsmath,booktabs,graphicx,tikz,url}

% Inside the document
\input{cpu/core.tex}
```

若从仓库根目录编译主文件，改用 `\input{report/cpu/core.tex}`。正文默认连续排版。想让六个小节各自起页，可像 [preview.tex](preview.tex) 一样在导言区定义 `\newcommand{\CPUReportBreak}{\clearpage}`。组内总分工请按登记姓名核对文中账号，汇编器、板级内容和全组 AI 使用情况由对应成员补齐。

## 独立编译

进入 `report/cpu`，使用含 ctex、Fandol、PGF/TikZ 的 TeX Live 执行两次 `xelatex -halt-on-error preview.tex`。本次实际使用 Tectonic 0.17.0，执行 `tectonic preview.tex` 会自动复编。预览不需要运行仿真。

## 复跑与提交附件

在仓库根目录按 [核级环境说明](../../hw/spinal/minicpu/README.md) 配置工具和指定版本的 riscv-tests，执行 `bash hw/spinal/minicpu/check.sh ../riscv-tests`。GCC 前缀可通过 `CROSS` 设置。核级测试使用 GCC 汇编。现场用组内 Python 汇编器演示时，应从基础指令用例中选取程序，例如 [hazards.S](../../sw/tests/hazards.S)，对照正文核验机器字。

课程第 5 节要求提交自写程序和机器码。复跑后把 `sw/tests` 与 `sw/gen` 下的汇编源码和 `sw/build/tests`、`sw/build/gen` 下同名的 `.hex` 按目录配对收集，保留 `unsupported` 子目录。手算结果在 `# expect:` 行。随机用例由 CoreModel 逐条生成预期，特殊测试另见 MachineStateSim、FenceSim、BenchmarkSim 的断言及初始化数据。不要将所有用例直接按零初始化的基础程序执行。

最后在 Gradescope 的 Report & Files 中提交小组整合后的报告源码、全部配图、总 PDF、测试材料、Bonus 文件和完整 HDL 工程及复现说明。排除缓存和编译中间物。独立预览只含 CPU 章节。
