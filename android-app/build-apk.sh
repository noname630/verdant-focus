#!/usr/bin/env bash
set -euo pipefail

SDK="/opt/android-sdk"
BT="${SDK}/build-tools/35.0.0"
PLATFORM="${SDK}/platforms/android-35/android.jar"
APP_DIR="$(cd "$(dirname "$0")" && pwd)/app"
BUILD_DIR="${APP_DIR}/build/sdk-apk"
OUT_APK="/home/antigravity/verdant-focus-android.apk"

rm -rf "${BUILD_DIR}"
mkdir -p "${BUILD_DIR}/res-compiled" "${BUILD_DIR}/gen" "${BUILD_DIR}/classes" "${BUILD_DIR}/dex"

echo "1/5 Compiling Android resources with aapt2..."
"${BT}/aapt2" compile --dir "${APP_DIR}/src/main/res" -o "${BUILD_DIR}/res-compiled/resources.zip"

echo "2/5 Linking APK manifest, resources, and offline web assets..."
"${BT}/aapt2" link \
  -I "${PLATFORM}" \
  --manifest "${APP_DIR}/src/main/AndroidManifest.xml" \
  -A "${APP_DIR}/src/main/assets" \
  --java "${BUILD_DIR}/gen" \
  --min-sdk-version 26 \
  --target-sdk-version 35 \
  --version-code 2 \
  --version-name "1.0.1" \
  -o "${BUILD_DIR}/unaligned.apk" \
  "${BUILD_DIR}/res-compiled/resources.zip"

echo "3/5 Compiling Java sources against Android SDK 35..."
JAVA_FILES=$(find "${APP_DIR}/src/main/java" "${BUILD_DIR}/gen" -name "*.java")
javac --release 17 -cp "${PLATFORM}" -d "${BUILD_DIR}/classes" ${JAVA_FILES}

echo "4/5 Converting bytecode to Dalvik DEX with d8..."
CLASS_FILES=$(find "${BUILD_DIR}/classes" -name "*.class")
"${BT}/d8" --min-api 26 --lib "${PLATFORM}" --output "${BUILD_DIR}/dex" ${CLASS_FILES}

# Add classes.dex into unaligned.apk
python3 - "${BUILD_DIR}/unaligned.apk" "${BUILD_DIR}/dex/classes.dex" <<'EOF'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], 'a', compression=zipfile.ZIP_DEFLATED) as zf:
    zf.write(sys.argv[2], 'classes.dex')
EOF

echo "5/5 Aligning and signing APK..."
"${BT}/zipalign" -f -p 4 "${BUILD_DIR}/unaligned.apk" "${BUILD_DIR}/aligned.apk"

KEYSTORE="${HOME}/.android/verdant-debug.keystore"
mkdir -p "${HOME}/.android"
if [ ! -f "${KEYSTORE}" ]; then
  keytool -genkeypair -v \
    -keystore "${KEYSTORE}" \
    -storepass android \
    -keypass android \
    -alias verdantdebug \
    -keyalg RSA \
    -keysize 2048 \
    -validity 10000 \
    -dname "CN=Verdant Focus,O=Verdant Local,C=IN" >/dev/null 2>&1
fi

"${BT}/apksigner" sign \
  --ks "${KEYSTORE}" \
  --ks-pass pass:android \
  --key-pass pass:android \
  --ks-key-alias verdantdebug \
  --out "${OUT_APK}" \
  "${BUILD_DIR}/aligned.apk"

"${BT}/apksigner" verify --verbose "${OUT_APK}"
ls -lh "${OUT_APK}"
