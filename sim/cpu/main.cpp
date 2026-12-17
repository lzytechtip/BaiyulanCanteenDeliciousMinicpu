#include "VCpu.h"
#include <cstdint>
#include <fstream>
#include <iostream>
#include <map>
#include <vector>

double sc_time_stamp() { return 0; }

int main(int argc, char **argv) {
    if (argc != 3) {
        std::cerr << "Usage: VCpu program.hex expected.txt\n";
        return 2;
    }
    std::ifstream code(argv[1]), expected(argv[2]);
    std::vector<uint32_t> rom;
    std::map<uint32_t, uint32_t> ram;
    uint32_t word;
    while (code >> std::hex >> word) rom.push_back(word);
    if (!code.eof() || rom.empty() || !expected) {
        std::cerr << "Missing or invalid test input\n";
        return 2;
    }

    VCpu cpu;
    auto tick = [&]() {
        cpu.clk = 1;
        cpu.eval();
        cpu.clk = 0;
        cpu.eval();
    };
    cpu.clk = 0;
    cpu.reset = 1;
    cpu.io_instr = 0x00002023; // sw x0,0(x0) must be suppressed
    cpu.io_dRdata = 0;
    cpu.eval();
    tick();
    if (cpu.io_dWrite || cpu.io_dRead || cpu.io_pc != 0) {
        std::cerr << "Reset failed\n";
        return 1;
    }
    cpu.reset = 0;
    cpu.eval();
    unsigned cycles = 0;
    for (;; ++cycles) {
        const uint32_t pc = cpu.io_pc;
        if (cycles >= 100000 || pc % 4 || pc / 4 >= rom.size()) {
            std::cerr << "Timeout or invalid fetch at PC=0x" << std::hex << pc << '\n';
            return 1;
        }
        cpu.io_instr = rom[pc / 4];
        if (cpu.io_instr == 0x00100073) break;
        cpu.eval();
        const uint32_t addr = cpu.io_dAddr;
        if (cpu.io_illegal || (cpu.io_dRead && cpu.io_dWrite) ||
            ((cpu.io_dRead || cpu.io_dWrite) && addr % 4)) {
            std::cerr << "Invalid instruction or bus access at PC=0x" << std::hex
                      << pc << " instr=0x" << cpu.io_instr << " addr=0x" << addr << '\n';
            return 1;
        }
        cpu.io_dRdata = cpu.io_dRead && ram.count(addr) ? ram.at(addr) : 0;
        cpu.eval();
        if (cpu.io_dWrite) ram[addr] = cpu.io_dWdata;
        tick();
    }
    cpu.final();

    unsigned checks = 0;
    bool failed = false;
    uint32_t addr, value;
    while (expected >> std::hex >> addr) {
        if (!(expected >> std::hex >> value)) return 2;
        ++checks;
        if (!ram.count(addr) || ram.at(addr) != value) {
            std::cerr << std::hex << "DMEM[0x" << addr << "] expected 0x" << value;
            if (ram.count(addr)) std::cerr << " actual 0x" << ram.at(addr);
            else std::cerr << " actual 0x0 (never written)";
            std::cerr << '\n';
            failed = true;
        }
    }
    if (!expected.eof() || !checks) return 2;
    if (failed) return 1;
    std::cout << "PASS " << argv[1] << " (" << cycles << " cycles, "
              << checks << " checks)\n";
}
