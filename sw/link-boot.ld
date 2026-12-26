/* Linker script for the boot ROM of the unified memory layout (sw/boot/). Address map: README.md,
 * section "地址表".
 *
 * The boot ROM is at address 0, where the core starts after reset. It can be fetched from and
 * loaded from, but stores to it are ignored: code and constants (.rodata) are fine, writable data
 * (.data, .bss) is not.
 *
 * _ram_start is where the program image in RAM begins (UnifiedMemoryMap.ramBase), _ram_end the first
 * address after the RAM. Keep __rom_size and __ram_size equal to UnifiedMemoryMap's romBytes and
 * ramBytes.
 */
OUTPUT_ARCH(riscv)
ENTRY(_start)

__rom_size = 1K;
__ram_size = 16K;
_ram_start = 0x00010000;
_ram_end = _ram_start + __ram_size;

SECTIONS
{
  .text 0x00000000 : { *(.text.start) *(.text .text.*) . = ALIGN(4); }
  .rodata : { *(.rodata .rodata.* .srodata .srodata.*) . = ALIGN(4); }
  ASSERT(. <= __rom_size, "the boot code does not fit in the boot ROM")

  .data : { *(.data .data.* .sdata .sdata.* .bss .bss.* .sbss .sbss.* COMMON) }
  ASSERT(SIZEOF(.data) == 0, "the boot ROM cannot hold writable data (.data, .bss)")
}
