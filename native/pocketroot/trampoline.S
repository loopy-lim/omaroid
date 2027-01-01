#include <asm/unistd.h>

#if defined(__x86_64__)

.text
.global _start
.type _start, @function
_start:
    xor %rbp, %rbp
    mov %rsp, %rdi
    and $-16, %rsp
    call pocket_main
    ud2

.global pocket_raw_syscall6
.hidden pocket_raw_syscall6
.type pocket_raw_syscall6, @function
.p2align 4
pocket_raw_syscall6:
    mov %rdi, %rax
    mov %rsi, %rdi
    mov %rdx, %rsi
    mov %rcx, %rdx
    mov %r8, %r10
    mov %r9, %r8
    mov 8(%rsp), %r9
.global pocket_trampoline_start
.hidden pocket_trampoline_start
pocket_trampoline_start:
    syscall
    ret

.global pocket_clone_thread_raw
.hidden pocket_clone_thread_raw
.type pocket_clone_thread_raw, @function
.p2align 4
pocket_clone_thread_raw:
    mov %rcx, %r10
    mov $__NR_clone, %eax
    syscall
    test %rax, %rax
    jz .Lpocket_clone_thread_child
    ret
.Lpocket_clone_thread_child:
    mov (%rsp), %rdi
    and $-16, %rsp
    call pocket_clone_thread_bootstrap
    ud2

.global pocket_trampoline_end
.hidden pocket_trampoline_end
.p2align 4
pocket_trampoline_end:
    ret

.global pocket_sigreturn_trampoline
.hidden pocket_sigreturn_trampoline
.type pocket_sigreturn_trampoline, @function
.p2align 4
pocket_sigreturn_trampoline:
    mov $15, %rax
    syscall

.global pocket_switch_and_call
.hidden pocket_switch_and_call
.type pocket_switch_and_call, @function
.p2align 4
pocket_switch_and_call:
    mov %rdi, %rsp
    and $-16, %rsp
    mov %rdx, %rdi
    call *%rsi
    ud2

.global pocket_enter_guest
.hidden pocket_enter_guest
.type pocket_enter_guest, @function
.p2align 4
pocket_enter_guest:
    mov %rsi, %rsp
    mov %rdi, %r11
    xor %rax, %rax
    xor %rbx, %rbx
    xor %rcx, %rcx
    xor %rdx, %rdx
    xor %rsi, %rsi
    xor %rdi, %rdi
    xor %rbp, %rbp
    xor %r8, %r8
    xor %r9, %r9
    xor %r10, %r10
    xor %r12, %r12
    xor %r13, %r13
    xor %r14, %r14
    xor %r15, %r15
    jmp *%r11

.global pocket_resume_guest
.hidden pocket_resume_guest
.type pocket_resume_guest, @function
.p2align 4
pocket_resume_guest:
    mov 120(%rdi), %rsp
    pushq 136(%rdi)
    popfq
    mov 128(%rdi), %rax
    mov %rax, -8(%rsp)
    lea -8(%rsp), %rsp
    mov 0(%rdi), %rax
    mov 8(%rdi), %rbx
    mov 16(%rdi), %rcx
    mov 24(%rdi), %rdx
    mov 32(%rdi), %rsi
    mov 48(%rdi), %rbp
    mov 56(%rdi), %r8
    mov 64(%rdi), %r9
    mov 72(%rdi), %r10
    mov 80(%rdi), %r11
    mov 88(%rdi), %r12
    mov 96(%rdi), %r13
    mov 104(%rdi), %r14
    mov 112(%rdi), %r15
    mov 40(%rdi), %rdi
    ret

#elif defined(__aarch64__)

.text
.global _start
.type _start, @function
_start:
    mov x29, #0
    mov x30, #0
    mov x0, sp
    bic sp, x0, #15
    bl pocket_main
    brk #1

.global pocket_raw_syscall6
.hidden pocket_raw_syscall6
.type pocket_raw_syscall6, @function
.p2align 4
pocket_raw_syscall6:
    mov x8, x0
    mov x0, x1
    mov x1, x2
    mov x2, x3
    mov x3, x4
    mov x4, x5
    mov x5, x6
.global pocket_trampoline_start
.hidden pocket_trampoline_start
pocket_trampoline_start:
    svc #0
    ret

.global pocket_clone_thread_raw
.hidden pocket_clone_thread_raw
.type pocket_clone_thread_raw, @function
.p2align 4
pocket_clone_thread_raw:
    mov x8, #__NR_clone
    svc #0
    cbz x0, .Lpocket_clone_thread_child
    ret
.Lpocket_clone_thread_child:
    ldr x0, [sp]
    bl pocket_clone_thread_bootstrap
    brk #1

.global pocket_trampoline_end
.hidden pocket_trampoline_end
.p2align 4
pocket_trampoline_end:
    ret

.global pocket_switch_and_call
.hidden pocket_switch_and_call
.type pocket_switch_and_call, @function
.p2align 4
pocket_switch_and_call:
    bic x0, x0, #15
    mov sp, x0
    mov x19, x1
    mov x0, x2
    blr x19
    brk #1

.global pocket_enter_guest
.hidden pocket_enter_guest
.type pocket_enter_guest, @function
.p2align 4
pocket_enter_guest:
    mov sp, x1
    mov x16, x0
    mov x0, #0
    mov x1, #0
    mov x2, #0
    mov x3, #0
    mov x4, #0
    mov x5, #0
    mov x6, #0
    mov x7, #0
    mov x8, #0
    mov x9, #0
    mov x10, #0
    mov x11, #0
    mov x12, #0
    mov x13, #0
    mov x14, #0
    mov x15, #0
    mov x17, #0
    mov x18, #0
    mov x19, #0
    mov x20, #0
    mov x21, #0
    mov x22, #0
    mov x23, #0
    mov x24, #0
    mov x25, #0
    mov x26, #0
    mov x27, #0
    mov x28, #0
    mov x29, #0
    mov x30, #0
    br x16

.global pocket_resume_guest
.hidden pocket_resume_guest
.type pocket_resume_guest, @function
.p2align 4
pocket_resume_guest:
    mov x16, x0
    ldr x17, [x16, #248]
    ldr x9, [x16, #256]
    str x9, [x17, #-8]
    sub sp, x17, #8
    ldr x0, [x16, #0]
    ldr x1, [x16, #8]
    ldr x2, [x16, #16]
    ldr x3, [x16, #24]
    ldr x4, [x16, #32]
    ldr x5, [x16, #40]
    ldr x6, [x16, #48]
    ldr x7, [x16, #56]
    ldr x8, [x16, #64]
    ldr x9, [x16, #72]
    ldr x10, [x16, #80]
    ldr x11, [x16, #88]
    ldr x12, [x16, #96]
    ldr x13, [x16, #104]
    ldr x14, [x16, #112]
    ldr x15, [x16, #120]
    ldr x17, [x16, #136]
    ldr x18, [x16, #144]
    ldr x19, [x16, #152]
    ldr x20, [x16, #160]
    ldr x21, [x16, #168]
    ldr x22, [x16, #176]
    ldr x23, [x16, #184]
    ldr x24, [x16, #192]
    ldr x25, [x16, #200]
    ldr x26, [x16, #208]
    ldr x27, [x16, #216]
    ldr x28, [x16, #224]
    ldr x29, [x16, #232]
    ldr x30, [x16, #240]
    ldr x16, [sp]
    add sp, sp, #8
    br x16

#else
#error "Unsupported architecture"
#endif

.section .note.GNU-stack,"",@progbits
