// shellpatch4.cpp — Zygisk Next native module (experiment v0.4)
// Atomic multi-instruction patches to libDexHelper.so (9.19 build) so no thread ever runs a torn instruction sequence.
//  - kill_fn 0x32cf0: ldr x16, #8 ; br x16   (literal = &kill_stub)  -> logs cat/magic, returns
//  - isHooked 0x3380c: mov w0,#0 ; ret
//  - core check 0x338a0: mov w0,#0 ; ret
// Each site is patched independently as soon as its own original words are decrypted.

#include <jni.h>
#include <pthread.h>
#include <unistd.h>
#include <fcntl.h>
#include <string.h>
#include <stdio.h>
#include <stdlib.h>
#include <stdint.h>
#include <sys/mman.h>
#include <android/log.h>
#include "zygisk.hpp"

#define LOG_TAG "BydShellPatch"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

static const char *kTargetPkg = "com.byd.aeri.caranywhere";
static const char *kDexHelper = "libDexHelper.so";
static uintptr_t g_dh_base = 0;

extern "C" void kill_logger(uint32_t cat, uint32_t magic, uint32_t a3, uint64_t retaddr) {
    unsigned long off = (g_dh_base && retaddr >= g_dh_base) ? (unsigned long)(retaddr - g_dh_base) : 0UL;
    LOGW("KILL cat=%#x magic=%#x a3=%#x caller_off=0x%lx", cat, magic, a3, off);
}

extern "C" void kill_stub(void);

__asm__(
    ".text\n"
    ".globl kill_stub\n"
    "kill_stub:\n"
    "sub sp, sp, #64\n"
    "stp x29, x30, [sp, #16]\n"
    "mov x3, x30\n"
    "bl kill_logger\n"
    "ldp x29, x30, [sp, #16]\n"
    "add sp, sp, #64\n"
    "ret\n"
);

// 32-bit words
#define W_RET       0xd65f03c0U
#define W_MOV0      0x52800000U
#define W_LDRX16_8  0x58000050U
#define W_BRX16     0xd61f0200U

// pack two words into one 64-bit value (little endian: lo word at lower address)
static inline uint64_t pk(uint32_t lo, uint32_t hi) { return (uint64_t) lo | ((uint64_t) hi << 32); }
static inline uint32_t rd32(uintptr_t a) { return *(volatile uint32_t *) a; }
static inline uint64_t rd64(uintptr_t a) { return *(volatile uint64_t *) a; }
static inline void wr64(uintptr_t a, uint64_t v) { *(volatile uint64_t *) a = v; }

struct Site {
    uint32_t off;
    uint64_t exp;     // original (decrypted) pair
    uint64_t val;     // patched pair
    bool literal;     // true if a literal must be written at off+8 first
};

static Site g_sites[] = {
        {0x32cf0, pk(0xd107c3ffU, 0xf900dbfcU), 0, true},
        {0x3380c, pk(0xa9be4ffcU, 0xa9017bfdU), pk(W_MOV0, W_RET), false},
        {0x338a0, pk(0xa9ba6ffcU, 0xa90167faU), pk(W_MOV0, W_RET), false},
};
static const int kNSite = (int) (sizeof(g_sites) / sizeof(g_sites[0]));

static uintptr_t find_module_base(const char *name) {
    FILE *f = fopen("/proc/self/maps", "r");
    if (!f) return 0;
    char line[512];
    uintptr_t base = 0;
    while (fgets(line, sizeof(line), f)) {
        if (!strstr(line, name)) continue;
        unsigned long start = 0, end = 0, off = 0;
        char perms[8] = {0};
        if (sscanf(line, "%lx-%lx %7s %lx", &start, &end, perms, &off) == 4) {
            if (off == 0 && start != 0) { base = (uintptr_t) start; break; }
        }
    }
    fclose(f);
    return base;
}

static bool page_writable(uintptr_t addr) {
    FILE *f = fopen("/proc/self/maps", "r");
    if (!f) return false;
    char line[512];
    bool ok = false;
    while (fgets(line, sizeof(line), f)) {
        unsigned long s = 0, e = 0;
        char perms[8] = {0};
        if (sscanf(line, "%lx-%lx %7s", &s, &e, perms) == 3) {
            if (addr >= s && addr < e) { ok = (perms[1] == 'w'); break; }
        }
    }
    fclose(f);
    return ok;
}

static void apply_site(uintptr_t base, int i, bool logIt) {
    Site &s = g_sites[i];
    uintptr_t a = base + s.off;
    if (!page_writable(a)) {
        mprotect((void *) (a & ~(uintptr_t) 0xfff), 0x1000, PROT_READ | PROT_WRITE | PROT_EXEC);
    }
    if (s.literal) {
        uint64_t target = (uint64_t) &kill_stub;
        wr64(a + 8, target);
        __builtin___clear_cache((char *) (a + 8), (char *) (a + 8) + 8);
    }
    wr64(a, s.val);
    __builtin___clear_cache((char *) a, (char *) a + 8);
    if (logIt) LOGI("patched off=%x atomic", s.off);
}

static void *watcher_thread(void *arg) {
    (void) arg;
    g_sites[0].val = pk(W_LDRX16_8, W_BRX16);
    LOGI("watcher start pid=%d", getpid());
    uintptr_t base = 0;
    for (int i = 0; i < 30000 && !base; i++) {
        base = find_module_base(kDexHelper);
        if (!base) usleep(2000);
    }
    if (!base) { LOGI("libDexHelper not found in maps, exit"); return nullptr; }
    g_dh_base = base;
    LOGI("libDexHelper base=%p", (void *) base);

    bool done[3] = {false, false, false};
    int waited[3] = {0, 0, 0};
    for (int it = 0; it < 6000; it++) {
        bool all_done = true;
        for (int i = 0; i < kNSite; i++) {
            if (done[i]) continue;
            uint64_t cur = rd64(base + g_sites[i].off);
            if (cur == g_sites[i].exp) {
                apply_site(base, i, true);
                done[i] = true;
            } else if (cur == g_sites[i].val) {
                done[i] = true;
            } else {
                all_done = false;
            }
        }
        if (all_done) break;
        if (it % 200 == 0) LOGI("waiting decrypt: off0=%08x off1=%08x off2=%08x",
                                rd32(base + 0x32cf0), rd32(base + 0x3380c), rd32(base + 0x338a0));
        usleep(1000);
    }
    for (int i = 0; i < kNSite; i++) LOGI("site off=%x done=%d", g_sites[i].off, (int) done[i]);

    // re-patch if overwritten
    int extra = 0;
    for (int it = 0; it < 3000; it++) {
        for (int i = 0; i < kNSite; i++) {
            uint64_t cur = rd64(base + g_sites[i].off);
            if (cur != g_sites[i].val) {
                apply_site(base, i, true);
                extra++;
            }
        }
        usleep(10000);
    }
    LOGI("watcher done extra=%d", extra);
    return nullptr;
}

class ShellPatchModule : public zygisk::ModuleBase {
public:
    void onLoad(zygisk::Api *api, JNIEnv *env) override {
        this->api = api;
        this->env = env;
    }
    void preAppSpecialize(zygisk::AppSpecializeArgs *args) override {
        const char *name = nullptr;
        if (args && args->nice_name) name = env->GetStringUTFChars(args->nice_name, nullptr);
        is_target_ = name && strncmp(name, kTargetPkg, strlen(kTargetPkg)) == 0;
        if (name) env->ReleaseStringUTFChars(args->nice_name, name);
        if (!is_target_) {
            api->setOption(zygisk::Option::DLCLOSE_MODULE_LIBRARY);
        }
    }
    void postAppSpecialize(const zygisk::AppSpecializeArgs *) override {
        if (!is_target_) return;
        LOGI("postAppSpecialize target -> start watcher");
        pthread_t t;
        if (pthread_create(&t, nullptr, watcher_thread, nullptr) == 0) pthread_detach(t);
    }
private:
    zygisk::Api *api = nullptr;
    JNIEnv *env = nullptr;
    bool is_target_ = false;
};

REGISTER_ZYGISK_MODULE(ShellPatchModule)
