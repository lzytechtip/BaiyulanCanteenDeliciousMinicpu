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
commands=()
for main in CoreVerilog PipelineVerilog 'PipelineVerilog rv32i' MachineVerilog \
            AluFormal PipelineFormal MulDivFormal MulDivSim CoreSim PipelineSim \
            'PipelineSim rv32i' MachineSim MachineStateSim; do
  commands+=("minicpu/runMain minicpu.$main")
done
if (( $# )); then
  commands+=("minicpu/runMain minicpu.RiscvTestsSim \"$1\" a4")
fi
sbt "${commands[@]}"
# Inspect before technology mapping, while inferred arithmetic cells are visible.
yosys -Q -q -p 'read_verilog hw/gen/minicpu/MachineCore.v; hierarchy -check -top MachineCore; proc; check -assert; select -assert-none t:$mul t:$div t:$mod t:$divfloor t:$modfloor t:$macc'
echo 'CPU checks passed. No inferred multiply, divide or modulo cells in MachineCore.'
