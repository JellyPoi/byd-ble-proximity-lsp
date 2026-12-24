#!/bin/bash
# Build BydProxModule (LSPosed module) with the local standalone toolchain:
#   javac (Xposed stubs, compile only) -> d8 -> aapt2 link -> add classes.dex + assets -> zipalign -> apksigner
# Usage: bash build.sh [versionName]
# Required env: ANDROID_SDK, JDK_HOME, BYDPROX_KEY (PKCS12 keystore), BYDPROX_KEYPASS (password; not stored in repo)
set -euo pipefail

: "${ANDROID_SDK:?set ANDROID_SDK to your Android SDK dir}"
: "${JDK_HOME:?set JDK_HOME to your JDK 17+ dir}"
: "${BYDPROX_KEY:?set BYDPROX_KEY to the PKCS12 keystore path}"
: "${BYDPROX_KEYPASS:?set BYDPROX_KEYPASS to the keystore password (never store it in the repo)}"

ROOT="$(cd "$(dirname "$0")" && pwd)"
VER="${1:-0.1}"
SDK="$ANDROID_SDK"
BT="$SDK/build-tools/34.0.0"
AJ="$SDK/platforms/android-34/android.jar"
JDK="$JDK_HOME"
KEY="$BYDPROX_KEY"
KPASS="$BYDPROX_KEYPASS"
ALIAS="${BYDPROX_ALIAS:-bydprox}"

B="$ROOT/build"
rm -rf "$B"
mkdir -p "$B/classes" "$B/dex" "$B/apk"

echo "== 1) javac (stubs + module; stubs are compile-only and NOT put into the dex)"
"$JDK/bin/javac.exe" -encoding UTF-8 -source 8 -target 8 -nowarn \
  -bootclasspath "$AJ" -cp "$AJ" -d "$B/classes" \
  $(find "$ROOT/stub" -name '*.java') \
  $(find "$ROOT/src" -name '*.java')

echo "== 2) d8 (module classes only)"
find "$B/classes/com/byd/proxmod" -name '*.class' > "$B/dex/classes.list"
"$JDK/bin/java.exe" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
  --min-api 24 --lib "$AJ" --output "$B/dex" $(cat "$B/dex/classes.list")

echo "== 3) aapt2 link (manifest only, no res dir)"
"$BT/aapt2.exe" link -o "$B/apk/base.apk" -I "$AJ" \
  --manifest "$ROOT/AndroidManifest.xml" \
  --min-sdk-version 24 --target-sdk-version 34 \
  --version-code 1 --version-name "$VER"

echo "== 4) add classes.dex + assets/xposed_init"
python - "$B/apk/base.apk" "$B/dex/classes.dex" "$ROOT/assets/xposed_init" "$B/apk/unsigned.apk" <<'PY'
import sys, zipfile
base, dex, init, out = sys.argv[1:5]
zin = zipfile.ZipFile(base, 'r')
zout = zipfile.ZipFile(out, 'w')
for item in zin.infolist():
    data = zin.read(item.filename)
    zi = zipfile.ZipInfo(item.filename, date_time=item.date_time)
    zi.compress_type = zipfile.ZIP_STORED if item.filename == 'resources.arsc' else zipfile.ZIP_DEFLATED
    zout.writestr(zi, data)
zout.writestr(zipfile.ZipInfo('classes.dex', (2026, 1, 1, 0, 0, 0)), open(dex, 'rb').read(), zipfile.ZIP_DEFLATED)
zout.writestr(zipfile.ZipInfo('assets/xposed_init', (2026, 1, 1, 0, 0, 0)), open(init, 'rb').read(), zipfile.ZIP_DEFLATED)
zout.close()
zin.close()
print('apk entries:', [i.filename for i in zipfile.ZipFile(out).infolist()])
PY

echo "== 5) zipalign"
"$BT/zipalign.exe" -f -p 4 "$B/apk/unsigned.apk" "$B/apk/aligned.apk"

echo "== 6) apksigner"
"$JDK/bin/java.exe" -jar "$BT/lib/apksigner.jar" sign \
  --ks "$KEY" --ks-type PKCS12 --ks-pass "pass:$KPASS" --ks-key-alias "$ALIAS" --key-pass "pass:$KPASS" \
  --out "$B/BydProxModule-v$VER.apk" "$B/apk/aligned.apk"

"$JDK/bin/java.exe" -jar "$BT/lib/apksigner.jar" verify --print-certs "$B/BydProxModule-v$VER.apk" | head -5
echo "BUILT: $B/BydProxModule-v$VER.apk"
