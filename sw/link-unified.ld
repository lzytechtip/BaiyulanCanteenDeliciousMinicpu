/* Linker script for programs in the unified memory layout (sw/unified/ in assembly, sw/c/ in C).
 * Address map: README.md, section "地址表".
 *
 * The boot ROM jumps to the start of the RAM, so .text starts there. The RAM starts with the
 * program image, so code (.text), constants (.rodata), initialized variables (.data) and the
 * initial values of thread-local variables (.tdata) are loaded where they are linked and need no
 * copying. .tbss and .bss follow; the C startup code (sw/crt/crt0.S) zeroes them from _bss_start
 * to _bss_end. Everything after them, up to the end of the RAM, is free; the stack grows down from
 * _stack_top.
 *
 * Thread-local storage: picolibc keeps errno and a few other variables in it. There is only one
 * thread, so its TLS block is .tdata and .tbss themselves, and tp points at _tls_base for the
 * whole run (crt0.S). Assembly programs have no TLS; the symbols are still defined.
 *
 * Keep __ram_size equal to UnifiedMemoryMap's ramBytes.
 */
OUTPUT_ARCH(riscv)
ENTRY(_start)

__ram_start = 0x00010000;
__ram_size = 16K;

SECTIONS
{
  .text __ram_start : { *(.text.start) *(.text .text.*) . = ALIGN(4); }
  .rodata : { *(.rodata .rodata.* .srodata .srodata.*) . = ALIGN(4); }
  .data : { *(.data .data.* .sdata .sdata.* .got .got.*) . = ALIGN(4); }

  .tdata : { *(.tdata .tdata.*) . = ALIGN(4); }
  .tbss : { *(.tbss .tbss.*) . = ALIGN(4); }
  /* The TLS block starts at the first of the two that is not empty (tp-relative offsets count
   * from there). */
  _tls_base = SIZEOF(.tdata) ? ADDR(.tdata) : ADDR(.tbss);
  /* ld lets the next section overlap .tbss, as if it took no room: reserve its room here. */
  .tbss_space (NOLOAD) : { . = ADDR(.tbss) + SIZEOF(.tbss); }

  .bss (NOLOAD) : {
    *(.sbss .sbss.* .bss .bss.* COMMON)
    . = ALIGN(4);
  }
  _bss_start = ADDR(.tbss);
  _bss_end = ADDR(.bss) + SIZEOF(.bss);
  _end = _bss_end;
  _stack_top = __ram_start + __ram_size;
  ASSERT(_end <= _stack_top, "the program (code, constants, data and bss) does not fit in the RAM")
}
