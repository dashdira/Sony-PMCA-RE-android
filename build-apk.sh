#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
APP_DIR="$ROOT_DIR/app"
MAIN_DIR="$APP_DIR/src/main"
BUILD_DIR="$ROOT_DIR/build"

ANDROID_SDK="${ANDROID_HOME:-/opt/android-sdk}"
BUILD_TOOLS="${ANDROID_BUILD_TOOLS:-$ANDROID_SDK/build-tools/35.0.0}"
PLATFORM_JAR="${ANDROID_PLATFORM_JAR:-$ANDROID_SDK/platforms/android-35/android.jar}"

AAPT2="$BUILD_TOOLS/aapt2"
D8="$BUILD_TOOLS/d8"
ZIPALIGN="$BUILD_TOOLS/zipalign"
APKSIGNER="$BUILD_TOOLS/apksigner"

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/res" "$BUILD_DIR/gen" "$BUILD_DIR/classes" "$BUILD_DIR/dex" "$BUILD_DIR/apk"

echo "[1/6] Compiling resources with aapt2..."
"$AAPT2" compile --dir "$MAIN_DIR/res" -o "$BUILD_DIR/res/resources.zip"

echo "[2/6] Linking resources and manifest with aapt2..."
"$AAPT2" link \
  -o "$BUILD_DIR/apk/unaligned.apk" \
  -I "$PLATFORM_JAR" \
  --manifest "$MAIN_DIR/AndroidManifest.xml" \
  -A "$MAIN_DIR/assets" \
  --min-sdk-version 26 \
  --target-sdk-version 35 \
  --version-code 1 \
  --version-name "1.0.0" \
  --java "$BUILD_DIR/gen" \
  -R "$BUILD_DIR/res/resources.zip" \
  --auto-add-overlay

echo "[3/6] Compiling Java sources..."
JAVA_SOURCES=$(find "$MAIN_DIR/java" "$BUILD_DIR/gen" -name "*.java" | sort)
javac \
  --release 11 \
  -encoding UTF-8 \
  -Xlint:unchecked \
  -classpath "$PLATFORM_JAR" \
  -d "$BUILD_DIR/classes" \
  $JAVA_SOURCES

echo "[4/6] Translating bytecode to DEX with d8..."
CLASS_FILES=$(find "$BUILD_DIR/classes" -name "*.class")
"$D8" \
  --release \
  --min-api 26 \
  --lib "$PLATFORM_JAR" \
  --output "$BUILD_DIR/dex" \
  $CLASS_FILES

echo "[5/6] Packaging and zipaligning APK..."
cp "$BUILD_DIR/apk/unaligned.apk" "$BUILD_DIR/apk/with-dex.apk"
(cd "$BUILD_DIR/dex" && zip -q -j "$BUILD_DIR/apk/with-dex.apk" classes*.dex)
"$ZIPALIGN" -f -p 4 "$BUILD_DIR/apk/with-dex.apk" "$BUILD_DIR/apk/aligned.apk"

echo "[6/6] Signing APK..."
KEYSTORE="$ROOT_DIR/debug.keystore"
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -alias androiddebugkey \
    -storepass android \
    -keypass android \
    -keyalg RSA \
    -keysize 2048 \
    -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi

OUT_APK="$BUILD_DIR/SonyPMCA.apk"
"$APKSIGNER" sign \
  --ks "$KEYSTORE" \
  --ks-key-alias androiddebugkey \
  --ks-pass pass:android \
  --key-pass pass:android \
  --out "$OUT_APK" \
  "$BUILD_DIR/apk/aligned.apk"

"$APKSIGNER" verify --verbose "$OUT_APK" >/dev/null
ls -lh "$OUT_APK"
echo "APK built successfully: $OUT_APK"
