// libforce_ssbs: keeps ARM64 speculative store bypass enabled (SSBS=1) across Wine and game threads
// when running ARM64EC containers, preventing per-thread SSBD mitigation from throttling memory-heavy code.
#define _GNU_SOURCE
#include <dlfcn.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdlib.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <unistd.h>

#ifndef PR_GET_SPECULATION_CTRL
#define PR_GET_SPECULATION_CTRL 52
#endif
#ifndef PR_SET_SPECULATION_CTRL
#define PR_SET_SPECULATION_CTRL 53
#endif
#ifndef PR_SPEC_STORE_BYPASS
#define PR_SPEC_STORE_BYPASS 0
#endif
#ifndef PR_SPEC_ENABLE
#define PR_SPEC_ENABLE (1UL << 1)
#endif
#ifndef PR_SPEC_DISABLE
#define PR_SPEC_DISABLE (1UL << 2)
#endif
#ifndef PR_SPEC_FORCE_DISABLE
#define PR_SPEC_FORCE_DISABLE (1UL << 3)
#endif
#ifndef PR_SPEC_DISABLE_NOEXEC
#define PR_SPEC_DISABLE_NOEXEC (1UL << 4)
#endif

#define EXPORT __attribute__((visibility("default")))

static int ssbs_enabled_in_env(void) {
    const char *v = getenv("ORION_FORCE_SSBS");
    return !(v && v[0] == '0');
}

static void enable_ssbs(void) {
#ifdef __aarch64__
    if (!ssbs_enabled_in_env()) return;
    // Best effort: kernels that lock ssbd globally or restrict PR_SPEC_PRCTL return an error harmlessly.
    syscall(SYS_prctl, PR_SET_SPECULATION_CTRL, (unsigned long)PR_SPEC_STORE_BYPASS, (unsigned long)PR_SPEC_ENABLE, 0UL, 0UL);
#endif
}

__attribute__((constructor))
static void init_force_ssbs(void) {
    enable_ssbs();
}

struct ssbs_thread_ctx {
    void *(*start_routine)(void *);
    void *arg;
};

static void *ssbs_thread_trampoline(void *raw) {
    struct ssbs_thread_ctx *ctx = (struct ssbs_thread_ctx *)raw;
    void *(*fn)(void *) = ctx->start_routine;
    void *arg = ctx->arg;
    free(ctx);
    enable_ssbs();
    return fn(arg);
}

EXPORT int pthread_create(pthread_t *thread, const pthread_attr_t *attr, void *(*start_routine)(void *), void *arg) {
    static int (*real_pthread_create)(pthread_t *, const pthread_attr_t *, void *(*)(void *), void *) = NULL;
    if (!real_pthread_create) {
        *(void **)&real_pthread_create = dlsym(RTLD_NEXT, "pthread_create");
    }
    if (!real_pthread_create) return -1;

    if (!ssbs_enabled_in_env()) {
        return real_pthread_create(thread, attr, start_routine, arg);
    }

    struct ssbs_thread_ctx *ctx = (struct ssbs_thread_ctx *)malloc(sizeof(*ctx));
    if (!ctx) {
        return real_pthread_create(thread, attr, start_routine, arg);
    }
    ctx->start_routine = start_routine;
    ctx->arg = arg;
    int rc = real_pthread_create(thread, attr, ssbs_thread_trampoline, ctx);
    if (rc != 0) {
        free(ctx);
    }
    return rc;
}

EXPORT int prctl(int option, ...) {
    static int (*real_prctl)(int, ...) = NULL;
    if (!real_prctl) {
        *(void **)&real_prctl = dlsym(RTLD_NEXT, "prctl");
    }

    va_list ap;
    va_start(ap, option);
    unsigned long a2 = va_arg(ap, unsigned long);
    unsigned long a3 = va_arg(ap, unsigned long);
    unsigned long a4 = va_arg(ap, unsigned long);
    unsigned long a5 = va_arg(ap, unsigned long);
    va_end(ap);

#ifdef __aarch64__
    if (ssbs_enabled_in_env() && option == PR_SET_SPECULATION_CTRL && a2 == PR_SPEC_STORE_BYPASS) {
        if (a3 == PR_SPEC_DISABLE || a3 == PR_SPEC_FORCE_DISABLE || a3 == PR_SPEC_DISABLE_NOEXEC) {
            a3 = PR_SPEC_ENABLE;
        }
    }
#endif

    if (real_prctl) {
        return real_prctl(option, a2, a3, a4, a5);
    }
    return (int)syscall(SYS_prctl, option, a2, a3, a4, a5);
}
