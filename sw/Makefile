# Assembles, compiles and links the programs for the miniCPU with the RISC-V GCC toolchain.
#
#   make                          build every program in tests/, programs/, boot/, unified/ and c/
#   make build/tests/alu.hex      build one program (this is what Program.build in Scala runs)
#   make clean
#
# Two memory layouts (README.md, section "地址表"), each with its own linker script:
#   harvard   tests/, programs/   link.ld: .text from address 0, no data sections
#   unified   boot/               link-boot.ld: the boot ROM at address 0
#             unified/            link-unified.ld: the program image in RAM from 0x0001_0000,
#                                 with .rodata, .data and .bss
#             c/                  C programs, linked like unified/ with the C runtime in crt/
#                                 (startup code, serial port as stdin/stdout,
#                                 VGA screen as a terminal, keyboard) and picolibc;
#                                 the shell also gets the games in games/ and the music player in player/
#
# For each <dir>/<name>.S (or c/<name>.c) the outputs go to build/<dir>/:
#   <name>.elf    the linked program
#   <name>.hex    the memory image, one 32-bit word per line as 8 hex digits (same format as the
#                 course assembler's output). Harvard: .text, for the instruction memory from
#                 address 0. Unified: every loaded section (.text, .rodata, .data), from the start
#                 of the boot ROM or of the RAM.
#   <name>.dump   disassembly with addresses, to read along with a waveform

# The toolchain built from the TA's GCCNone (README, "工具"): riscv-none-elf-gcc with picolibc.
# Taken from PATH, or else from where GCCNone installs it.
CROSS   ?= $(if $(shell command -v riscv-none-elf-gcc),,/opt/riscv-none-elf/bin/)riscv-none-elf-
CC      := $(CROSS)gcc
OBJCOPY := $(CROSS)objcopy
OBJDUMP := $(CROSS)objdump

# Only the 13 base instructions exist in hardware for now. The assembler accepts all of RV32I,
# so the Scala simulations reject any program that uses an instruction outside the 13.
ASFLAGS := -march=rv32i -mabi=ilp32
LDFLAGS := -nostdlib -nostartfiles -Wl,-T,link.ld

# The unified layout is for the full RV32I core. zifencei only lets programs write fence.i, which
# the core executes as a no-op (README, "程序和链接脚本").
UNIFIED_ASFLAGS := -march=rv32i_zifencei -mabi=ilp32
# Code and data share the RAM on purpose, so the one segment there is readable, writable and
# executable; ld would warn about that on every program.
UNIFIED_LDFLAGS := -nostdlib -nostartfiles -Wl,--no-warn-rwx-segments

# C programs: rv32i, so multiplication and division are calls into libgcc. picolibc's printf and
# scanf are the integer-only versions (no %f), which are about 12 KB smaller than the default ones.
# --gc-sections drops the functions and data no one uses.
C_CFLAGS  := -march=rv32i -mabi=ilp32 -Os -g -Wall -Wextra -ffunction-sections -fdata-sections -Icrt -Igames -Iplayer
C_LDFLAGS := -nostartfiles -Wl,--gc-sections -Wl,--no-warn-rwx-segments -Wl,-T,link-unified.ld \
             -Wl,--defsym=vfprintf=__i_vfprintf -Wl,--defsym=vfscanf=__i_vfscanf
CRT       := crt/crt0.S crt/board.c crt/vga.c crt/keyboard.c

SRCS := $(wildcard tests/*.S programs/*.S boot/*.S unified/*.S)
CSRCS := $(wildcard c/*.c)
HEXS := $(SRCS:%.S=build/%.hex) $(CSRCS:%.c=build/%.hex)

all: $(HEXS)

# Where several pattern rules match, make uses the one with the shortest stem, so the boot/ and
# unified/ rules win over the generic ones for their directories.
build/%.elf: %.S link.ld
	@mkdir -p $(@D)
	$(CC) $(ASFLAGS) $(LDFLAGS) -o $@ $<

build/boot/%.elf: boot/%.S link-boot.ld
	@mkdir -p $(@D)
	$(CC) $(UNIFIED_ASFLAGS) $(UNIFIED_LDFLAGS) -Wl,-T,link-boot.ld -o $@ $<

build/unified/%.elf: unified/%.S link-unified.ld
	@mkdir -p $(@D)
	$(CC) $(UNIFIED_ASFLAGS) $(UNIFIED_LDFLAGS) -Wl,-T,link-unified.ld -o $@ $<

build/c/%.elf: c/%.c $(CRT) crt/board.h link-unified.ld
	@mkdir -p $(@D)
	$(CC) $(C_CFLAGS) $(C_LDFLAGS) -o $@ $(CRT) $< $(EXTRA)

# The shell's games and its music player.
SHELL_PARTS := games/game.c games/snake.c games/tetris.c player/stream.c player/spectrum.c player/music.c
build/c/shell.elf: EXTRA := $(SHELL_PARTS)
build/c/shell.elf: $(SHELL_PARTS) $(SHELL_PARTS:.c=.h)

# od prints each 4-byte group as a number in the host's byte order. RISC-V and x86 are both
# little endian, so the numbers are exactly the instruction words.
build/%.hex: build/%.elf
	$(OBJCOPY) -O binary -j .text $< build/$*.bin
	od -An -v -tx4 -w4 build/$*.bin | tr -d ' ' > $@
	$(OBJDUMP) -d $< > build/$*.dump

# Without -j, objcopy writes every loaded section from the lowest address, gaps filled with zeros.
# .bss is not loaded: the zeros after the image are its contents. -D disassembles .rodata and
# .data too, so instructions copied out of them can be read as well.
build/boot/%.hex: build/boot/%.elf
	$(OBJCOPY) -O binary $< build/boot/$*.bin
	od -An -v -tx4 -w4 build/boot/$*.bin | tr -d ' ' > $@
	$(OBJDUMP) -D -j .text -j .rodata $< > build/boot/$*.dump

build/unified/%.hex: build/unified/%.elf
	$(OBJCOPY) -O binary $< build/unified/$*.bin
	od -An -v -tx4 -w4 build/unified/$*.bin | tr -d ' ' > $@
	$(OBJDUMP) -D -j .text -j .rodata -j .data $< > build/unified/$*.dump

build/c/%.hex: build/c/%.elf
	$(OBJCOPY) -O binary $< build/c/$*.bin
	od -An -v -tx4 -w4 build/c/$*.bin | tr -d ' ' > $@
	$(OBJDUMP) -d -S $< > build/c/$*.dump

clean:
	rm -rf build

.PHONY: all clean
.SECONDARY:
