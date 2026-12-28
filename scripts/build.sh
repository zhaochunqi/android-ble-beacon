#!/usr/bin/env bash
# Build a debug-signed APK using only the Android SDK build-tools (no Gradle/AGP needed).
set -euo pipefail

REPO="$(cd "$(dirname "$0")/.." && pwd)"
cd "$REPO"

SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT="$SDK/build-tools/35.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
JAVAC="$JAVA_HOME/bin/javac"
JAR="$JAVA_HOME/bin/jar"
KEYTOOL="$JAVA_HOME/bin/keytool"
OUT="$REPO/build"
SRC="$REPO/app/src/main"

rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "[1/6] aapt2 compile"
"$BT/aapt2" compile --dir "$SRC/res" -o "$OUT/res.zip"

echo "[2/6] aapt2 link"
"$BT/aapt2" link -o "$OUT/base.apk" \
  -I "$PLATFORM" \
  --manifest "$SRC/AndroidManifest.xml" \
  -R "$OUT/res.zip" --auto-add-overlay \
  --java "$OUT/gen" \
  --min-sdk-version 26 --target-sdk-version 34

echo "[3/6] javac"
"$JAVAC" --release 17 -cp "$PLATFORM" -d "$OUT/classes" $(find "$SRC/java" -name '*.java') $(find "$OUT/gen" -name '*.java')

echo "[4/6] d8"
(cd "$OUT/classes" && "$JAR" cf "$OUT/classes.jar" .)
"$BT/d8" --lib "$PLATFORM" --min-api 26 --output "$OUT/dex" "$OUT/classes.jar"

echo "[5/6] package"
python3 - "$OUT/base.apk" "$OUT/dex/classes.dex" <<'PY'
import sys, zipfile, shutil
apk, dex = sys.argv[1], sys.argv[2]
shutil.copy(apk, apk + ".tmp")
with zipfile.ZipFile(apk + ".tmp", "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
shutil.move(apk + ".tmp", apk)
PY
"$BT/zipalign" -f 4 "$OUT/base.apk" "$OUT/aligned.apk"

echo "[6/6] sign"
KS="$REPO/debug.keystore"
if [ ! -f "$KS" ]; then
  "$KEYTOOL" -genkeypair -keystore "$KS" -alias androiddebugkey -storepass android -keypass android \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --out "$OUT/ble-beacon-debug.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify "$OUT/ble-beacon-debug.apk"
echo "APK: $OUT/ble-beacon-debug.apk"
ls -l "$OUT/ble-beacon-debug.apk"
