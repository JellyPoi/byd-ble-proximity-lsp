#!/bin/sh
# build: aarch64 .so for Zygisk Next (needs Magisk zygisk API header zygisk.hpp)
CC="$ANDROID_NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/aarch64-linux-android28-clang++.cmd"
[ -n "$CC_BIN" ] && CC="$CC_BIN"
"$CC" -shared -fPIC -O2 -o arm64-v8a.so shellpatch.cpp -llog
