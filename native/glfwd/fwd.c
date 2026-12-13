/* Added for OneAEmu (2026-12-13). libGLES_fwd.so: the split names of the GL bridge (libEGL_aemu.so, libGLESv1_CM_aemu.so,
 * libGLESv2_aemu.so) for firmware whose libEGL loads them one by one. Samsung's 4.3 libEGL (GT-I9300 4.3) does, and the 4.3 linker
 * maps a library once per file name: three copies of the bridge, each with its own thread state. SurfaceFlinger's context was current
 * in the EGL copy only; its GL calls reached the GLES copy, which had no context (GL_MAX_TEXTURE_SIZE = 0, every layer refused,
 * black screen). Every function here jumps to the same name in the one bridge, /system/lib/egl/libGLES_aemu.so, looked up on its
 * first call. thunks.S (written by build.sh from the bridge's export list) holds one entry per function. */
#include <stddef.h>
extern void *dlopen(const char *, int);
extern void *dlsym(void *, const char *);
extern const char *const fwd_names[];
static void *slots[2048];
static void *bridge;
__attribute__((visibility("hidden"))) void *fwd_resolve(unsigned i) {
    void *f = __atomic_load_n(&slots[i], __ATOMIC_ACQUIRE);
    if (f) return f;
    void *h = __atomic_load_n(&bridge, __ATOMIC_ACQUIRE);
    if (!h) {
        h = dlopen("/system/lib/egl/libGLES_aemu.so", 2 /* RTLD_NOW */);
        if (!h) h = dlopen("libGLES_aemu.so", 2);
        __atomic_store_n(&bridge, h, __ATOMIC_RELEASE);
    }
    f = h ? dlsym(h, fwd_names[i]) : 0;
    __atomic_store_n(&slots[i], f, __ATOMIC_RELEASE);
    return f;   /* (every name here is one the bridge exports: build.sh takes them from it) */
}
