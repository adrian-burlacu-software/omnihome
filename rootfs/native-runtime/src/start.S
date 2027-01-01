// The kernel supplies the original ELF stack. Keep the runtime independent
// of both Android's libc and the guest's TLS and C library.
.text
.global _start
_start:
    mov x0, sp
    bl launch
    brk 0

.global enter
enter:
    mov sp, x0
    mov x0, xzr
    mov x5, xzr
    mov x29, xzr
    mov x30, xzr
    br x1
