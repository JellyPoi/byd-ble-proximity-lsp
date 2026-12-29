#!/bin/bash
# Build ProxGuard (v0.11+ MERGED app: guard G + LSPosed module BydProxMod in ONE APK, pkg com.byd.proxguard)
#   javac (G + module + compile-only Xposed stubs) -> d8 (com.byd.proxguard + com.byd.proxmod only)
#   -> aapt2 link -> add classes.dex + assets/xposed_init -> zipalign -> apksigner
# Usage: bash build.sh [versionName]
# Env: ANDROID_SDK, JDK_HOME, BYDPROX_KEY (PKCS12 keystore), BYDPROX_KEYPASS (password; never stored in repo)
#      GUARD_DEBUG=1 -> debug build (BuildFlags.DEBUG=true, enables CtlReceiver debug commands); default release
set -euo pipefail
: "${ANDROID_SDK:?set ANDROID_SDK to your Android SDK dir}"
: "${JDK_HOME:?set JDK_HOME to your JDK 17+ dir}"
: "${BYDPROX_KEY:?set BYDPROX_KEY to the PKCS12 keystore path}"
: "${BYDPROX_KEYPASS:?set BYDPROX_KEYPASS to the keystore password (never store in the repo)}"

ROOT="$(cd "$(dirname "$0")" && pwd)"
MOD="$(cd "$ROOT/../lsp_module" && pwd)"
# Version scheme (v0.17.0+): versionName major.minor.patch; versionCode = major*10000 + minor*100 + patch
# (0.21.1 -> 2101). Since 2026-12-27 06:55 every behavior/code change bumps patch (0.21.0 -> 0.21.1 -> 0.21.2 ...);
# only builds that passed unit tests + real-world drive tests are released.
VER="${1:-0.21.6}"
VERCODE="${VERCODE:-2106}"
DEBUG_BUILD="${GUARD_DEBUG:-0}"
SDK="$ANDROID_SDK"
BT="$SDK/build-tools/34.0.0"
AJ="$SDK/platforms/android-34/android.jar"
JDK="$JDK_HOME"
KEY="$BYDPROX_KEY"
KPASS="$BYDPROX_KEYPASS"
ALIAS="${BYDPROX_ALIAS:-bydprox}"

B="$ROOT/build"
rm -rf "$B"; mkdir -p "$B/classes" "$B/dex" "$B/apk"
echo "== javac (debug=${DEBUG_BUILD}; merged G + BydProxMod; Xposed stubs compile-only)"
SRCS="$(find "$ROOT/src" -name '*.java')"
if [ "$DEBUG_BUILD" = "1" ]; then
  mkdir -p "$B/gen/com/byd/proxguard"
  printf 'package com.byd.proxguard;\npublic final class BuildFlags { public static final boolean DEBUG = true; private BuildFlags() { } }\n' \
    > "$B/gen/com/byd/proxguard/BuildFlags.java"
  SRCS="$(echo "$SRCS" | tr ' ' '\n' | grep -v '/BuildFlags.java' | tr '\n' ' ') $B/gen/com/byd/proxguard/BuildFlags.java"
fi
MODSRC="$(find "$MOD/src" -name '*.java')"
if [ "$DEBUG_BUILD" = "1" ]; then
  # v0.21.0 D9: debug build uses debug_src/ModDebug.java (outbound frame probe); release keeps the no-op stub.
  MODSRC="$(echo "$MODSRC" | tr ' ' '\n' | grep -v '/ModDebug.java' | tr '\n' ' ') $(find "$MOD/debug_src" -name '*.java')"
fi
STUBS="$(find "$MOD/stub" -name '*.java')"
"$JDK/bin/javac.exe" -encoding UTF-8 -source 8 -target 8 -nowarn \
  -bootclasspath "$AJ" -cp "$AJ" -d "$B/classes" $SRCS $MODSRC $STUBS
echo "== d8 (guard + module classes only; no de.robv stubs)"
find "$B/classes/com/byd/proxguard" "$B/classes/com/byd/proxmod" -name '*.class' > "$B/dex/classes.list"
"$JDK/bin/java.exe" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
  --min-api 26 --lib "$AJ" --output "$B/dex" $(cat "$B/dex/classes.list")
echo "== aapt2 compile resources (v0.21.6: BYD Beacon launcher icons)"
# aapt2 compile cannot open non-ASCII input dirs on Windows (repo lives under 中文路径);
# stage res/ into an ASCII temp dir first.
RES_WORK="${TMPDIR:-/tmp}/guardapp-res-$$"
mkdir -p "$RES_WORK" && cp -r "$ROOT/res/." "$RES_WORK/"
"$BT/aapt2.exe" compile --dir "$RES_WORK" -o "$RES_WORK/res.zip"
echo "== aapt2 link"
"$BT/aapt2.exe" link -o "$B/apk/base.apk" -I "$AJ" \
  --manifest "$ROOT/AndroidManifest.xml" --min-sdk-version 26 --target-sdk-version 34 \
  --version-code "$VERCODE" --version-name "$VER" "$RES_WORK/res.zip"
rm -rf "$RES_WORK"
echo "== add classes.dex + assets/xposed_init"
python - "$B/apk/base.apk" "$B/dex/classes.dex" "$MOD/assets/xposed_init" "$B/apk/unsigned.apk" <<'PY'
import sys, zipfile
base, dex, init, out = sys.argv[1:5]
zin = zipfile.ZipFile(base, 'r'); zout = zipfile.ZipFile(out, 'w')
for item in zin.infolist():
    data = zin.read(item.filename)
    zi = zipfile.ZipInfo(item.filename, date_time=item.date_time)
    zi.compress_type = zipfile.ZIP_STORED if item.filename == 'resources.arsc' else zipfile.ZIP_DEFLATED
    zout.writestr(zi, data)
zout.writestr(zipfile.ZipInfo('classes.dex', (2026, 1, 1, 0, 0, 0)), open(dex, 'rb').read(), zipfile.ZIP_DEFLATED)
zout.writestr(zipfile.ZipInfo('assets/xposed_init', (2026, 1, 1, 0, 0, 0)), open(init, 'rb').read(), zipfile.ZIP_DEFLATED)
zout.close(); zin.close()
print('apk entries:', [i.filename for i in zipfile.ZipFile(out).infolist()])
PY
echo "== zipalign + sign"
"$BT/zipalign.exe" -f -p 4 "$B/apk/unsigned.apk" "$B/apk/aligned.apk"
OUT="$B/BYDBeacon-v$VER.apk"
"$JDK/bin/java.exe" -jar "$BT/lib/apksigner.jar" sign \
  --ks "$KEY" --ks-type PKCS12 --ks-pass "pass:$KPASS" --ks-key-alias "$ALIAS" --key-pass "pass:$KPASS" \
  --out "$OUT" "$B/apk/aligned.apk"
"$JDK/bin/java.exe" -jar "$BT/lib/apksigner.jar" verify --print-certs "$OUT" | head -3
echo "BUILT: $OUT"
