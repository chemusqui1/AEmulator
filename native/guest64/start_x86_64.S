// aemu64 (x86_64): entry, raw syscalls, sigreturn trampoline, and the jump into the guest
	.text
	.globl _start
	.type _start,@function
_start:
	xor %rbp, %rbp
	mov %rsp, %rdi
	call aemu_main
	ud2

// long sc_host(long nr, long a, long b, long c, long d, long e, long f)
// SysV AMD64 args: rdi=nr, rsi=a, rdx=b, rcx=c, r8=d, r9=e, 8(%rsp)=f
// Linux syscall:   rax=nr, rdi=a, rsi=b, rdx=c, r10=d, r8=e, r9=f
	.globl sc_host
	.type sc_host,@function
sc_host:
	mov %rdi, %rax
	mov %rsi, %rdi
	mov %rdx, %rsi
	mov %rcx, %rdx
	mov %r8,  %r10
	mov %r9,  %r8
	mov 8(%rsp), %r9
	syscall
	ret

// void enter_guest(void *entry, void *sp)
	.globl enter_guest
	.type enter_guest,@function
enter_guest:
	mov %rdi, %r11
	mov %rsi, %rsp
	xor %rax, %rax
	xor %rbx, %rbx
	xor %rcx, %rcx
	xor %rdx, %rdx
	xor %rsi, %rsi
	xor %rdi, %rdi
	xor %rbp, %rbp
	xor %r8,  %r8
	xor %r9,  %r9
	xor %r10, %r10
	jmp *%r11

// void on_stack(int sig, void *info, void *uc, long idx, void *top, void (*fn)(int, void *, void *, long))
// SysV AMD64 args: rdi=sig, rsi=info, rdx=uc, rcx=idx, r8=top, r9=fn
	.globl on_stack
	.type on_stack,@function
on_stack:
	push %rbp
	mov %rsp, %rbp
	mov %r8, %rsp
	and $-16, %rsp
	call *%r9
	mov %rbp, %rsp
	pop %rbp
	ret

// rt_sigreturn trampoline required by Linux x86_64 rt_sigaction (SA_RESTORER = 0x04000000)
	.globl rt_sigreturn_tramp
	.type rt_sigreturn_tramp,@function
rt_sigreturn_tramp:
	mov $15, %rax
	syscall
	ud2
