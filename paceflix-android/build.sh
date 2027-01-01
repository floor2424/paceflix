#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
TOOLCHAIN_DIR="${PACEFLIX_TOOLCHAIN:-${HOME}/.cache/paceflix-build}"
export JAVA_HOME="${TOOLCHAIN_DIR}/jdk17"
export ANDROID_SDK_ROOT="${TOOLCHAIN_DIR}/sdk"
export PATH="${JAVA_HOME}/bin:${ANDROID_SDK_ROOT}/cmdline-tools/latest/bin:${PATH}"

BUILD_TOOLS_VER="35.0.0"
PLATFORM_VER="android-35"
BT="${ANDROID_SDK_ROOT}/build-tools/${BUILD_TOOLS_VER}"
ANDROID_JAR="${ANDROID_SDK_ROOT}/platforms/${PLATFORM_VER}/android.jar"

if [[ ! -x "${JAVA_HOME}/bin/javac" ]]; then
    echo "Missing JDK 17 at ${JAVA_HOME}" >&2
    exit 1
fi
if [[ ! -f "${ANDROID_JAR}" || ! -x "${BT}/aapt2" ]]; then
    echo "Missing Android SDK ${PLATFORM_VER} / build-tools ${BUILD_TOOLS_VER} at ${ANDROID_SDK_ROOT}" >&2
    exit 1
fi

WORK="${PROJECT_DIR}/build"
rm -rf "${WORK}"
mkdir -p "${WORK}/compiled_res" "${WORK}/gen" "${WORK}/classes" "${WORK}/dex"

echo "1/6 Compiling resources (aapt2)..."
"${BT}/aapt2" compile --dir "${PROJECT_DIR}/res" -o "${WORK}/compiled_res.zip"

echo "2/6 Linking resources & generating R.java..."
"${BT}/aapt2" link \
    -o "${WORK}/unaligned.apk" \
    -I "${ANDROID_JAR}" \
    --manifest "${PROJECT_DIR}/AndroidManifest.xml" \
    --java "${WORK}/gen" \
    --auto-add-overlay \
    "${WORK}/compiled_res.zip"

echo "3/6 Compiling Java sources..."
mapfile -t JAVA_FILES < <(find "${PROJECT_DIR}/src" "${WORK}/gen" -name "*.java" | sort)
"${JAVA_HOME}/bin/javac" \
    -source 11 -target 11 \
    -Xlint:-options \
    -bootclasspath "${ANDROID_JAR}" \
    -classpath "${ANDROID_JAR}" \
    -d "${WORK}/classes" \
    "${JAVA_FILES[@]}" 2>/dev/null || \
"${JAVA_HOME}/bin/javac" \
    -source 11 -target 11 \
    -Xlint:-options \
    -classpath "${ANDROID_JAR}" \
    -d "${WORK}/classes" \
    "${JAVA_FILES[@]}"

echo "4/6 Converting bytecode to DEX (d8)..."
mapfile -t CLASS_FILES < <(find "${WORK}/classes" -name "*.class" | sort)
"${BT}/d8" \
    --min-api 24 \
    --lib "${ANDROID_JAR}" \
    --output "${WORK}/dex" \
    "${CLASS_FILES[@]}"

echo "5/6 Packaging classes.dex & aligning APK..."
(cd "${WORK}/dex" && zip -q -u "${WORK}/unaligned.apk" classes.dex)
"${BT}/zipalign" -f -p 4 "${WORK}/unaligned.apk" "${WORK}/aligned.apk"

KEYSTORE="${TOOLCHAIN_DIR}/paceflix-release.jks"
if [[ ! -f "${KEYSTORE}" ]]; then
    echo "Generating signing keystore..."
    "${JAVA_HOME}/bin/keytool" -genkeypair -v \
        -keystore "${KEYSTORE}" \
        -alias paceflix \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass paceflix123 -keypass paceflix123 \
        -dname "CN=PaceFlix,O=PaceFlix,C=US" >/dev/null 2>&1
fi

echo "6/6 Signing APK (v1+v2+v3)..."
OUT_APK="${PROJECT_DIR}/PaceFlix.apk"
"${BT}/apksigner" sign \
    --ks "${KEYSTORE}" \
    --ks-pass pass:paceflix123 \
    --key-pass pass:paceflix123 \
    --ks-key-alias paceflix \
    --v1-signing-enabled true \
    --v2-signing-enabled true \
    --v3-signing-enabled true \
    --out "${OUT_APK}" \
    "${WORK}/aligned.apk"

"${BT}/apksigner" verify --verbose "${OUT_APK}" | head -n 10
ls -lh "${OUT_APK}"
echo "Built signed APK: ${OUT_APK}"
