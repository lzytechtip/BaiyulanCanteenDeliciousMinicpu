#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
sbt "cpu/runMain cpu.CpuVerilog"
obj=target/cpu/obj-sim
verilator --cc --exe --build -j 4 --top-module Cpu --Mdir "$obj" \
  target/cpu/rtl/Cpu.v "$PWD/sim/cpu/main.cpp" -CFLAGS "-std=c++17 -O2"
exe="$obj/VCpu"
if [[ -f "$exe.exe" ]]; then exe="$exe.exe"; fi
"$exe" sim/cpu/core.hex sim/cpu/core.expected
if [[ $# -gt 0 ]]; then
  python3 sim/cpu/public.py "$exe" "$1"
fi
