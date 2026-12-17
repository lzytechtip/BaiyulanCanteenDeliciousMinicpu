/* Test harness only. Keep instruction and data images in separate ELF segments. */
OUTPUT_ARCH(riscv)
ENTRY(_start)
PHDRS {
  code PT_LOAD FLAGS(5);
  data PT_LOAD FLAGS(6);
}
SECTIONS {
  .text 0 : { *(.text .text.*) } :code
  .data dmem_base : { *(.data .data.*) } :data
  ASSERT(SIZEOF(.text) <= dmem_base, "test code overlaps data")
  ASSERT(dmem_base + SIZEOF(.data) <= 4096, "test data exceeds DMEM")
}
