#!/usr/bin/env bash
# Run from the repository root. Optional argument: a local riscv-tests checkout.
set -euo pipefail
if (( $# > 1 )) || [[ ! -f hw/spinal/minicpu/PipelineCore.scala ]]; then
  echo 'From the repository root: bash hw/spinal/minicpu/check.sh [../riscv-tests]' >&2
  exit 2
fi
if (( $# )) && [[ ! -f "$1/isa/rv32um/mul.S" ]]; then
  echo "Missing rv32um sources under $1/isa" >&2
  exit 2
fi
# Respect the same CROSS override as sw/Makefile, including on MSYS2.
if [[ -z "${CROSS:-}" ]] && ! command -v riscv-none-elf-gcc >/dev/null &&
   [[ ! -x /opt/riscv-none-elf/bin/riscv-none-elf-gcc ]] && command -v riscv64-unknown-elf-gcc >/dev/null; then
  export CROSS=riscv64-unknown-elf-
fi
commands=()
for main in CoreVerilog PipelineVerilog 'PipelineVerilog rv32i' MachineVerilog PerformanceVerilog \
            AluFormal PipelineFormal 'PipelineFormal a5' MulDivFormal 'MulDivFormal fast' \
            MulDivSim 'MulDivSim fast' CoreSim PipelineSim 'PipelineSim rv32i' \
            MachineSim MachineStateSim PerformanceSim FenceSim BenchmarkSim; do
  commands+=("minicpu/runMain minicpu.$main")
done
if (( $# )); then
  for profile in '' ' a4' ' a5'; do
    commands+=("minicpu/runMain minicpu.RiscvTestsSim \"$1\"$profile")
  done
fi
sbt "${commands[@]}"
# Inspect before technology mapping, while inferred arithmetic cells are visible.
for top in MachineCore PerformanceCore; do
  yosys -Q -q -p "read_verilog hw/gen/minicpu/$top.v; hierarchy -check -top $top; proc; check -assert;"' select -assert-none t:$mul t:$div t:$mod t:$divfloor t:$modfloor t:$macc'
done
echo 'CPU checks passed. Neither M core inferred multiply, divide or modulo cells.'
