#!/usr/bin/env bash
# Gerbang mutu lokal (cermin CI) — dijalankan di WSL dari root repo:
#   bash scripts/verify.sh
# Prasyarat: JDK 17, Android SDK Linux 33 via ANDROID_HOME
# (default: /root/android-sdk — pasang cmdline-tools Linux lalu
# `sdkmanager platforms;android-33 build-tools;34.0.0 platform-tools`;
# SDK Windows di /mnt/c TIDAK bisa dipakai build Linux karena
# build-tools-nya hanya berisi biner .exe), jaringan untuk unduhan
# pertama Gradle/dependency.
set -euo pipefail
cd "$(dirname "$0")/.."

export ANDROID_HOME="${ANDROID_HOME:-/root/android-sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"

echo "== Gradle gates =="
./gradlew --no-daemon \
    assembleDebug \
    assembleRelease \
    testDebugUnitTest \
    lintDebug \
    detekt \
    ktlintCheck

echo "== apksim (Linux, D12) =="
# Instrumented test berjalan di apksim, BUKAN AVD/emulator. Butuh Docker
# dengan image terpin di APKSIM_IMAGE (versi jangan :latest). Tanpa Docker
# tahap ini dilewati dengan peringatan keras — gerbang emulator tidak
# otomatis menggantikannya.
APKSIM_IMAGE="${APKSIM_IMAGE:-ghcr.io/aglose/apksim:0.109.0}"
if [ "${APKSIM_SKIP:-0}" = "1" ]; then
    echo "SKIP apksim (APKSIM_SKIP=1)"
elif command -v docker >/dev/null 2>&1 && docker info >/dev/null 2>&1; then
    ./gradlew --no-daemon assembleDebug assembleDebugAndroidTest
    OUT_DIR="$(mktemp -d)"
    cp app/build/outputs/apk/debug/*.apk "$OUT_DIR"/app-debug.apk
    cp app/build/outputs/apk/androidTest/debug/*.apk "$OUT_DIR"/app-debug-androidTest.apk
    docker run --rm -v "$OUT_DIR:/work" --entrypoint instrument.py "$APKSIM_IMAGE" \
        app-debug.apk app-debug-androidTest.apk --shards 2 \
        --xml junit.xml --bundles bundles
    echo "apksim junit: $OUT_DIR/junit.xml"
else
    echo "WARNING: docker tidak tersedia — tahap apksim DILEWATI." >&2
    echo "WARNING: install Docker (atau tarball rilis apksim) untuk menjalankan" >&2
    echo "WARNING: instrumented test; jangan ganti dengan AVD tanpa ADR baru." >&2
fi

echo "VERIFY OK"
