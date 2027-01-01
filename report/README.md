# 报告

| 文件 | 内容 |
|---|---|
| `main.tex` → `main.pdf` | 总报告：封面、概述、分工、参考资料、AI 使用说明 |
| `cpu/core.tex` | CPU 核章节。单独预览和说明见 [cpu/README.md](cpu/README.md) |
| `soc/soc.tex`、`soc/img/` | SoC 与上板章节和配图 |
| `soc/evidence.txt` | SoC 仿真日志摘录 |
| `asm/asm.tex` | Python 汇编器章节，还没有。放进来后会自动替换占位页，开头写成 `\section{Python 汇编器}\label{sec:asm}` |

生成 PDF：

```sh
make -C report        # 需要 Tectonic，本次用 0.17.0，第一次运行会联网下载宏包
```

也可以用 TeX Live：在 `report/` 里运行两次 `xelatex main.tex`（没有在本机试过）。

提交前运行 `grep -rn 'todo{' report --include=*.tex`，列出的红色待填项都要填完。

`soc/img/` 的两张图是板级仿真从 VGA 引脚还原的画面，重新生成的方法：

```sh
sbt "soc/runMain soc.BoardTopSim shell"     # simWorkspace/parts_shell/BoardTop/
sbt "soc/runMain soc.BoardTopSim tetris"    # simWorkspace/parts_tetris/BoardTop/
```
