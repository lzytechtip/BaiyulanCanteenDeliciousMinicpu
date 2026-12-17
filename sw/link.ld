/* Linker script for miniCPU programs. Address map: README.md, section "地址表".
 *
 * The instruction memory holds .text from address 0. The data memory is a separate memory that
 * starts as all zeros, and lw cannot read the instruction memory, so a program cannot have
 * initialized data: .data, .rodata and .bss must be empty.
 *
 * There is no ENTRY: the core starts at address 0 after reset, so programs need no _start symbol
 * and can stay in the plain syntax the course assembler also accepts.
 */
OUTPUT_ARCH(riscv)

SECTIONS
{
  .text 0x00000000 : { *(.text.start) *(.text .text.*) }
  ASSERT(SIZEOF(.text) <= 4096, "program does not fit in the 4 KiB instruction memory")

  .data : { *(.rodata .rodata.* .srodata .srodata.* .data .data.* .sdata .sdata.* .bss .bss.* .sbss .sbss.* COMMON) }
  ASSERT(SIZEOF(.data) == 0, "data sections are not supported: the data memory starts as all zeros")
}
