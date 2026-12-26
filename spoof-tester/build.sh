#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

TMPDIR="/storage/emulated/0/projects/.tmp"
mkdir -p "$TMPDIR"
export TMPDIR

ANDROID_JAR="${ANDROID_JAR:-/storage/emulated/0/projects/toolkit/android-sdk/platforms/android-34/android.jar}"
BUILD_TOOLS="${BUILD_TOOLS:-/storage/emulated/0/projects/toolkit/android-sdk/build-tools/36.0.0}"
D8_JAR="$BUILD_TOOLS/lib/d8.jar"
APKSIGNER_JAR="$BUILD_TOOLS/lib/apksigner.jar"

KEYSTORE="${KEYSTORE:?Set KEYSTORE path}"
KEYSTORE_PASS="${KEYSTORE_PASS:?Set KEYSTORE_PASS}"
KEY_ALIAS="${KEY_ALIAS:?Set KEY_ALIAS}"
KEY_PASS="${KEY_PASS:?Set KEY_PASS}"

echo "========================================="
echo " Building Spoof Tester (Material Design)"
echo "========================================="

OUT=".build_tmp"
rm -rf "$OUT"
mkdir -p "$OUT/compiled_res" "$OUT/gen" "$OUT/obj" release

echo "==> [1/6] Compiling resources with aapt2..."
aapt2 compile --dir res -o "$OUT/compiled_res/res.zip"

echo "==> [2/6] Linking resources with aapt2..."
aapt2 link -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml \
  -o "$OUT/base.apk" \
  --java "$OUT/gen" \
  --auto-add-overlay \
  "$OUT/compiled_res/res.zip"

echo "==> [3/6] Compiling Java sources with javac..."
javac -source 8 -target 8 -Xlint:-options -bootclasspath "$ANDROID_JAR" \
  -d "$OUT/obj" \
  $(find src "$OUT/gen" -name '*.java')

echo "==> [4/6] Dexing classes with D8..."
java -cp "$D8_JAR" com.android.tools.r8.D8 \
  --min-api 26 \
  --lib "$ANDROID_JAR" \
  --output "$OUT" \
  $(find "$OUT/obj" -name '*.class')

echo "==> [5/6] Adding classes.dex to APK..."
(cd "$OUT" && zip -u base.apk classes.dex >/dev/null)

FINAL_APK="release/SpoofTester-release.apk"
echo "==> [6/6] Signing APK with apksigner ($KEYSTORE)..."
java -jar "$APKSIGNER_JAR" sign \
  --ks "$KEYSTORE" \
  --ks-pass "pass:$KEYSTORE_PASS" \
  --ks-key-alias "$KEY_ALIAS" \
  --key-pass "pass:$KEY_PASS" \
  --min-sdk-version 26 \
  --out "$FINAL_APK" \
  "$OUT/base.apk"

echo "==> Verifying signature..."
java -jar "$APKSIGNER_JAR" verify --verbose "$FINAL_APK"

mkdir -p /storage/emulated/0/projects/release /storage/emulated/0/Download
cp -f "$FINAL_APK" /storage/emulated/0/projects/release/SpoofTester-release.apk
cp -f "$FINAL_APK" /storage/emulated/0/Download/SpoofTester-release.apk

rm -rf "$OUT"
echo "========================================="
echo " Build successful: $FINAL_APK"
echo " Exported to /storage/emulated/0/Download/SpoofTester-release.apk"
echo "========================================="
