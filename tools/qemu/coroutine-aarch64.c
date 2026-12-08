/*
 * Coroutine backend for aarch64 Android (MAmulator).
 *
 * QEMU's sigaltstack backend switches stacks with sigsetjmp()/siglongjmp(). Android's bionic
 * signs the return address in a jmp_buf with pointer authentication, and the stack trick used
 * there makes authentication fail (SIGILL, ESR "PAC exception") as soon as a block device
 * creates its first coroutine. This backend switches stacks with a few instructions of
 * assembly instead and never touches jmp_buf. QEMU itself is built without branch protection,
 * so no return addresses are signed in the code that runs on the coroutine stacks.
 *
 * Licensed under the GNU LGPL v2.1 or later, like the QEMU backends it replaces.
 */

#include "qemu/osdep.h"
#include "qemu/coroutine_int.h"
#include "qemu/coroutine-tls.h"

#if !defined(__aarch64__)
#error "this coroutine backend only supports aarch64"
#endif

enum { FrameBytes = 160 };

typedef struct {
    Coroutine base;
    void *stack;
    size_t stack_size;
    void *sp;           /* saved stack pointer while the coroutine is not running */
} CoroutineAsm;

QEMU_DEFINE_STATIC_CO_TLS(Coroutine *, current);
QEMU_DEFINE_STATIC_CO_TLS(CoroutineAsm, leader);

/*
 * void *qemu_cm_switch(void **save_sp, void *next_sp, void *value)
 * Saves the callee-saved registers on the current stack, stores the stack pointer in *save_sp,
 * moves to next_sp, restores its registers and returns `value` there.
 */
void *qemu_cm_switch(void **save_sp, void *next_sp, void *value);
void qemu_cm_start(void);
void qemu_cm_main(void);

__asm__(
    ".text\n"
    ".balign 16\n"
    ".global qemu_cm_switch\n"
    ".hidden qemu_cm_switch\n"
    ".type qemu_cm_switch, %function\n"
    "qemu_cm_switch:\n"
    "    sub sp, sp, #160\n"
    "    stp x19, x20, [sp, #0]\n"
    "    stp x21, x22, [sp, #16]\n"
    "    stp x23, x24, [sp, #32]\n"
    "    stp x25, x26, [sp, #48]\n"
    "    stp x27, x28, [sp, #64]\n"
    "    stp x29, x30, [sp, #80]\n"
    "    stp d8, d9, [sp, #96]\n"
    "    stp d10, d11, [sp, #112]\n"
    "    stp d12, d13, [sp, #128]\n"
    "    stp d14, d15, [sp, #144]\n"
    "    mov x3, sp\n"
    "    str x3, [x0]\n"
    "    mov sp, x1\n"
    "    mov x0, x2\n"
    "    ldp x19, x20, [sp, #0]\n"
    "    ldp x21, x22, [sp, #16]\n"
    "    ldp x23, x24, [sp, #32]\n"
    "    ldp x25, x26, [sp, #48]\n"
    "    ldp x27, x28, [sp, #64]\n"
    "    ldp x29, x30, [sp, #80]\n"
    "    ldp d8, d9, [sp, #96]\n"
    "    ldp d10, d11, [sp, #112]\n"
    "    ldp d12, d13, [sp, #128]\n"
    "    ldp d14, d15, [sp, #144]\n"
    "    add sp, sp, #160\n"
    "    ret\n"
    ".size qemu_cm_switch, .-qemu_cm_switch\n"
    ".balign 16\n"
    ".global qemu_cm_start\n"
    ".hidden qemu_cm_start\n"
    ".type qemu_cm_start, %function\n"
    "qemu_cm_start:\n"
    "    mov x29, xzr\n"
    "    mov x30, xzr\n"
    "    bl qemu_cm_main\n"
    "    brk #0\n"
    ".size qemu_cm_start, .-qemu_cm_start\n"
);

/* Runs on the coroutine's own stack; the first switch into a coroutine lands here. */
void qemu_cm_main(void)
{
    Coroutine *co = get_current();

    while (true) {
        co->entry(co->entry_arg);
        qemu_coroutine_switch(co, co->caller, COROUTINE_TERMINATE);
    }
}

Coroutine *qemu_coroutine_new(void)
{
    CoroutineAsm *co = g_malloc0(sizeof(*co));
    uint64_t *frame;

    co->stack_size = COROUTINE_STACK_SIZE;
    co->stack = qemu_alloc_stack(&co->stack_size);

    uintptr_t top = ((uintptr_t)co->stack + co->stack_size) & ~(uintptr_t)15;
    co->sp = (void *)(top - FrameBytes);
    frame = co->sp;
    memset(frame, 0, FrameBytes);
    frame[11] = (uint64_t)(uintptr_t)qemu_cm_start; /* x30: where the first switch "returns" */
    return &co->base;
}

void qemu_coroutine_delete(Coroutine *co_)
{
    CoroutineAsm *co = DO_UPCAST(CoroutineAsm, base, co_);

    qemu_free_stack(co->stack, co->stack_size);
    g_free(co);
}

/* noinline: the TLS accessors must be re-evaluated after the thread-agnostic switch returns. */
CoroutineAction __attribute__((noinline))
qemu_coroutine_switch(Coroutine *from_, Coroutine *to_, CoroutineAction action)
{
    CoroutineAsm *from = DO_UPCAST(CoroutineAsm, base, from_);
    CoroutineAsm *to = DO_UPCAST(CoroutineAsm, base, to_);

    set_current(to_);
    return (CoroutineAction)(uintptr_t)qemu_cm_switch(&from->sp, to->sp, (void *)(uintptr_t)action);
}

Coroutine *qemu_coroutine_self(void)
{
    Coroutine *self = get_current();

    if (!self) {
        CoroutineAsm *leaderp = get_ptr_leader();
        self = &leaderp->base;
        set_current(self);
    }
    return self;
}

bool qemu_in_coroutine(void)
{
    Coroutine *self = get_current();

    return self && self->caller;
}
