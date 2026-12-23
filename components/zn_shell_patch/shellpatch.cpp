// shellpatch.cpp — Zygisk Next native module (experiment)
// Target: com.byd.aeri.caranywhere on OnePlus 3T / Android 9
// Purpose: patch libDexHelper.so kill primitive (offset 0x32cf0) to `ret`
// after its code page is decrypted, so the shell's anti-xposed kill switch is neutralised.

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

static const char *kTargetPkg = "com.byd.aeri.caranywhere";
static const char *kDexHelper = "libDexHelper.so";

struct Patch {
    uint32_t off;     // offset in libDexHelper.so
    uint32_t expect;  // decrypted original word (or already-patched value)
    uint32_t val;     // replacement word
};

// Patches (all offsets from 9.19.0 build, md5 eeeac344...):
//  0x32cf0 kill_fn      -> ret
//  0x3380c isHooked     -> mov w0,#0 ; ret
//  0x338a0 core check   -> mov w0,#0 ; ret
static const Patch kPatches[] = {
        {0x32cf0, 0xd107c3ffU, 0xd65f03c0U},
        {0x3380c, 0xa9be4ffcU, 0x52800000U},
        {0x33810, 0xa9017bfdU, 0xd65f03c0U},
        {0x338a0, 0xa9ba6ffcU, 0x52800000U},
        {0x338a4, 0xa90167faU, 0xd65f03c0U},
};
static const int kPatchCount = (int) (sizeof(kPatches) / sizeof(kPatches[0]));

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

static inline uint32_t rd32(uintptr_t a) { return *(volatile uint32_t *) a; }

static void ensure_rwx(uintptr_t addr) {
    uintptr_t page = addr & ~(uintptr_t) 0xfff;
    mprotect((void *) page, 0x1000, PROT_READ | PROT_WRITE | PROT_EXEC);
}

static void apply_all(uintptr_t base, bool logAll) {
    for (int i = 0; i < kPatchCount; i++) {
        uintptr_t a = base + kPatches[i].off;
        uint32_t cur = rd32(a);
        if (cur == kPatches[i].val) continue;
        ensure_rwx(a);
        *(volatile uint32_t *) a = kPatches[i].val;
        __builtin___clear_cache((char *) a, (char *) a + 4);
        if (logAll) LOGI("patched off=%x (was %08x)", kPatches[i].off, cur);
    }
}

static bool all_ready(uintptr_t base) {
    for (int i = 0; i < kPatchCount; i++) {
        uint32_t w = rd32(base + kPatches[i].off);
        if (w != kPatches[i].expect && w != 0xd65f03c0U && w != 0x52800000U) return false;
    }
    return true;
}

static void *watcher_thread(void *arg) {
    (void) arg;
    LOGI("watcher start pid=%d", getpid());
    uintptr_t base = 0;
    for (int i = 0; i < 30000 && !base; i++) {
        base = find_module_base(kDexHelper);
        if (!base) usleep(2000);
    }
    if (!base) { LOGI("libDexHelper not found in maps, exit"); return nullptr; }
    LOGI("libDexHelper base=%p", (void *) base);

    int waited = 0;
    while (waited < 5000) {
        if (all_ready(base)) break;
        if (waited % 200 == 0) LOGI("waiting decrypt [%x]=%08x", kPatches[0].off, rd32(base + kPatches[0].off));
        usleep(1000);
        waited++;
    }
    LOGI("post-wait words: %08x %08x %08x waited=%dms", rd32(base + kPatches[0].off),
         rd32(base + kPatches[1].off), rd32(base + kPatches[3].off), waited);
    apply_all(base, true);
    for (int i = 0; i < 300; i++) {
        for (int j = 0; j < kPatchCount; j++) {
            uint32_t w = rd32(base + kPatches[j].off);
            if (w != kPatches[j].val) {
                LOGI("word changed off=%x -> %08x, re-patch", kPatches[j].off, w);
                ensure_rwx(base + kPatches[j].off);
                *(volatile uint32_t *) (base + kPatches[j].off) = kPatches[j].val;
                __builtin___clear_cache((char *) (base + kPatches[j].off), (char *) (base + kPatches[j].off) + 4);
            }
        }
        usleep(20000);
    }
    LOGI("watcher done words: %08x %08x %08x", rd32(base + kPatches[0].off),
         rd32(base + kPatches[1].off), rd32(base + kPatches[3].off));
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
