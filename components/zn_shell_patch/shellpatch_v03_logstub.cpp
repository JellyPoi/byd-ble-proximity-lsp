// shellpatch3.cpp — Zygisk Next native module (experiment v0.3)
// Target: com.byd.aeri.caranywhere (incl. subprocesses) on OnePlus 3T / Android 9
// - kill_fn (0x32cf0): jump to our logging stub -> logs cat/magic/caller and returns (no kill)
// - isHooked (0x3380c) and core check (0x338a0): forced return 0
// Only patches after the code pages are decrypted.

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
static const uintptr_t kKillFnOff = 0x32cf0UL;

static uintptr_t g_dh_base = 0;

extern "C" void kill_logger(uint32_t cat, uint32_t magic, uint32_t a3, uint64_t retaddr) {
    unsigned long off = (g_dh_base && retaddr >= g_dh_base) ? (unsigned long)(retaddr - g_dh_base) : 0UL;
    LOGW("KILL cat=%#x magic=%#x a3=%#x caller_off=0x%lx (ret=%lx)", cat, magic, a3, off, (unsigned long) retaddr);
}

extern "C" void kill_stub(void);

__asm__(
    ".text\n"
    ".globl kill_stub\n"
    "kill_stub:\n"
    "sub sp, sp, #64\n"
    "stp x29, x30, [sp, #16]\n"
    "stp x2, x3, [sp, #32]\n"
    "mov x3, x30\n"
    "bl kill_logger\n"
    "ldp x29, x30, [sp, #16]\n"
    "add sp, sp, #64\n"
    "ret\n"
);

struct Item { uint32_t off; uint32_t expect; uint32_t val; };
static Item g_items[16];
static int g_nitems = 0;

static void build_items(uintptr_t stubAddr) {
    g_nitems = 0;
    uint32_t w[5];
    w[0] = 0xd2800000U | ((uint32_t)(stubAddr & 0xffff) << 5) | 16U;
    w[1] = 0xf2a00000U | ((((uint32_t)(stubAddr >> 16)) & 0xffffU) << 5) | 16U;
    w[2] = 0xf2c00000U | ((((uint32_t)(stubAddr >> 32)) & 0xffffU) << 5) | 16U;
    w[3] = 0xf2e00000U | ((((uint32_t)(stubAddr >> 48)) & 0xffffU) << 5) | 16U;
    w[4] = 0xd61f0200U; // br x16
    uint32_t expK[5] = {0xd107c3ffU, 0xf900dbfcU, 0xa91c57f6U, 0xa91d4ff4U, 0xa91e7bfdU};
    for (int i = 0; i < 5; i++) g_items[g_nitems++] = { (uint32_t)(kKillFnOff + i * 4), expK[i], w[i] };
    g_items[g_nitems++] = {0x3380c, 0xa9be4ffcU, 0x52800000U};
    g_items[g_nitems++] = {0x33810, 0xa9017bfdU, 0xd65f03c0U};
    g_items[g_nitems++] = {0x338a0, 0xa9ba6ffcU, 0x52800000U};
    g_items[g_nitems++] = {0x338a4, 0xa90167faU, 0xd65f03c0U};
}

static inline uint32_t rd32(uintptr_t a) { return *(volatile uint32_t *) a; }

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

static void write_word(uintptr_t a, uint32_t v) {
    if (!page_writable(a)) {
        uintptr_t page = a & ~(uintptr_t) 0xfff;
        mprotect((void *) page, 0x1000, PROT_READ | PROT_WRITE | PROT_EXEC);
    }
    *(volatile uint32_t *) a = v;
    __builtin___clear_cache((char *) a, (char *) a + 4);
}

static void apply_all(uintptr_t base, bool logAll) {
    for (int i = 0; i < g_nitems; i++) {
        uintptr_t a = base + g_items[i].off;
        uint32_t cur = rd32(a);
        if (cur == g_items[i].val) continue;
        write_word(a, g_items[i].val);
        if (logAll) LOGI("patched off=%x (was %08x)", g_items[i].off, cur);
    }
}

static bool all_ready(uintptr_t base) {
    for (int i = 0; i < g_nitems; i++) {
        uint32_t w = rd32(base + g_items[i].off);
        if (w != g_items[i].expect && w != g_items[i].val) return false;
    }
    return true;
}

static void *watcher_thread(void *arg) {
    (void) arg;
    uintptr_t stub = (uintptr_t) &kill_stub;
    build_items(stub);
    LOGI("watcher start pid=%d stub=%p", getpid(), (void *) stub);
    uintptr_t base = 0;
    for (int i = 0; i < 30000 && !base; i++) {
        base = find_module_base(kDexHelper);
        if (!base) usleep(2000);
    }
    if (!base) { LOGI("libDexHelper not found in maps, exit"); return nullptr; }
    g_dh_base = base;
    LOGI("libDexHelper base=%p", (void *) base);

    int waited = 0;
    while (waited < 5000) {
        if (all_ready(base)) break;
        if (waited % 200 == 0) LOGI("waiting decrypt [%x]=%08x", g_items[0].off, rd32(base + g_items[0].off));
        usleep(1000);
        waited++;
    }
    LOGI("post-wait words: %08x %08x %08x waited=%dms", rd32(base + g_items[0].off),
         rd32(base + g_items[5].off), rd32(base + g_items[7].off), waited);
    apply_all(base, true);
    int extra = 0;
    for (int i = 0; i < 1500; i++) {
        bool changed = false;
        for (int j = 0; j < g_nitems; j++) {
            if (rd32(base + g_items[j].off) != g_items[j].val) { changed = true; break; }
        }
        if (changed) { apply_all(base, true); extra++; }
        usleep(20000);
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
