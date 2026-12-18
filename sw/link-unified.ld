/* Linker script for programs in the unified memory layout (sw/unified/). Address map: README.md,
 * section "地址表".
 *
 * The boot ROM jumps to the start of the RAM, so .text starts there. The RAM starts with the
 * program image, so code (.text), constants (.rodata) and initialized variables (.data) are
 * loaded where they are linked and need no copying. .bss follows; it is zero because the rest
 * of the RAM starts as zeros. Everything after it, up to the end of the RAM, is free; the stack
 * can grow down from _stack_top.
 *
 * Keep __ram_size equal to UnifiedMemoryMap's ramBytes.
 */
OUTPUT_ARCH(riscv)
ENTRY(_start)

__ram_start = 0x00010000;
__ram_size = 8K;

SECTIONS
{
  .text __ram_start : { *(.text.start) *(.text .text.*) . = ALIGN(4); }
  .rodata : { *(.rodata .rodata.* .srodata .srodata.*) . = ALIGN(4); }
  .data : { *(.data .data.* .sdata .sdata.*) . = ALIGN(4); }
  .bss (NOLOAD) : {
    _bss_start = .;
    *(.sbss .sbss.* .bss .bss.* COMMON)
    . = ALIGN(4);
    _bss_end = .;
  }
  _end = .;
  _stack_top = __ram_start + __ram_size;
  ASSERT(_end <= _stack_top, "the program (code, constants, data and bss) does not fit in the RAM")
}
