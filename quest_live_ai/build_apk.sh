#!/bin/bash
set -e

DIR="/Users/a1-6/quest_gms/quest_live_ai"
SDK="/opt/homebrew/share/android-commandlinetools"
BUILD_TOOLS="$SDK/build-tools/36.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
KEYSTORE="/Users/a1-6/quest_gms/debug.keystore"

cd "$DIR"
rm -rf build
mkdir -p build/classes build/dex

echo "[1/4] Compiling Java sources against Android 14 (API 34)..."
javac -source 8 -target 8 \
    -cp "$PLATFORM" \
    -d build/classes \
    src/com/quest/liveai/*.java

echo "[2/4] Converting classes to DEX via d8..."
"$BUILD_TOOLS/d8" \
    --lib "$PLATFORM" \
    --min-api 29 \
    --output build/dex \
    $(find build/classes -name "*.class")

echo "[3/4] Packaging APK with aapt2..."
"$BUILD_TOOLS/aapt2" link \
    -I "$PLATFORM" \
    --manifest AndroidManifest.xml \
    -o build/unaligned.apk

cd build/dex
zip -q ../unaligned.apk classes.dex
cd "$DIR"

"$BUILD_TOOLS/zipalign" -f 4 build/unaligned.apk build/aligned.apk

echo "[4/4] Signing APK..."
if [ ! -f "$KEYSTORE" ]; then
    keytool -genkeypair -v -keystore "$KEYSTORE" -alias androiddebugkey \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass android -keypass android \
        -dname "CN=Android Debug,O=Android,C=US"
fi

"$BUILD_TOOLS/apksigner" sign \
    --ks "$KEYSTORE" \
    --ks-pass pass:android \
    --key-pass pass:android \
    --out "$DIR/QuestLiveAI.apk" \
    build/aligned.apk

ls -lh "$DIR/QuestLiveAI.apk"
echo "✅ Build succeeded: $DIR/QuestLiveAI.apk"
