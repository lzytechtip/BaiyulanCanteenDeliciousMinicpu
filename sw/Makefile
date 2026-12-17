# Assembles and links the programs for the miniCPU with the RISC-V GCC toolchain.
#
#   make                          build every program in tests/ and programs/
#   make build/tests/alu.hex      build one program (this is what Program.build in Scala runs)
#   make clean
#
# For each <dir>/<name>.S the outputs go to build/<dir>/:
#   <name>.elf    the linked program
#   <name>.hex    machine code, one 32-bit word per line as 8 hex digits, loaded into the
#                 instruction memory from address 0 (same format as the course assembler's output)
#   <name>.dump   disassembly with addresses, to read along with a waveform

CROSS   ?= riscv64-unknown-elf-
CC      := $(CROSS)gcc
OBJCOPY := $(CROSS)objcopy
OBJDUMP := $(CROSS)objdump

# Only the 13 base instructions exist in hardware for now. The assembler accepts all of RV32I,
# so the Scala simulations reject any program that uses an instruction outside the 13.
ASFLAGS := -march=rv32i -mabi=ilp32
LDFLAGS := -nostdlib -nostartfiles -Wl,-T,link.ld

SRCS := $(wildcard tests/*.S programs/*.S)
HEXS := $(SRCS:%.S=build/%.hex)

all: $(HEXS)

build/%.elf: %.S link.ld
	@mkdir -p $(@D)
	$(CC) $(ASFLAGS) $(LDFLAGS) -o $@ $<

# od prints each 4-byte group as a number in the host's byte order. RISC-V and x86 are both
# little endian, so the numbers are exactly the instruction words.
build/%.hex: build/%.elf
	$(OBJCOPY) -O binary -j .text $< build/$*.bin
	od -An -v -tx4 -w4 build/$*.bin | tr -d ' ' > $@
	$(OBJDUMP) -d $< > build/$*.dump

clean:
	rm -rf build

.PHONY: all clean
.SECONDARY:
