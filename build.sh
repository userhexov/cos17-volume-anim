#!/usr/bin/env bash
# Builds the LSPosed module APK without Gradle.
set -euo pipefail

cd "$(dirname "$0")"

SDK="${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}"
BT="$SDK/build-tools/37.0.0"
PLATFORM="$SDK/platforms/android-37.0/android.jar"
OUT="COS17_VolumeAnim.apk"

rm -rf build
mkdir -p build/classes build/dex build/res

"$BT/aapt2" compile --dir res -o build/res/compiled.zip
"$BT/aapt2" link \
    -o build/base.apk \
    -I "$PLATFORM" \
    --manifest AndroidManifest.xml \
    --min-sdk-version 28 \
    --target-sdk-version 37 \
    build/res/compiled.zip

javac --release 17 \
    -cp "$PLATFORM" \
    -d build/classes \
    $(find stubs src -name '*.java')

"$BT/d8" \
    --lib "$PLATFORM" \
    --min-api 28 \
    --output build/dex \
    $(find build/classes/dev -name '*.class')

cp build/base.apk build/unsigned.apk
(cd build && zip -qj unsigned.apk dex/classes.dex)
(cd build && mkdir -p assets && cp ../assets/xposed_init assets/ && zip -qr unsigned.apk assets)

"$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk
"$BT/apksigner" sign \
    --ks "$HOME/.android/debug.keystore" \
    --ks-pass pass:android \
    --key-pass pass:android \
    --out "$OUT" \
    build/aligned.apk

echo "Built: $(pwd)/$OUT"
