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
    :core:common:test \
    :core:domain:test \
    :core:model:test \
    lintDebug \
    detekt \
    ktlintCheck

echo "== apksim (Linux, D12) =="
# Instrumented test berjalan di apksim, BUKAN AVD/emulator. Butuh Docker
# dengan image terpin di APKSIM_IMAGE (versi jangan :latest).
# APKSIM_REQUIRED=1 (dipasang workflow CI) menjadikan tahap ini WAJIB:
# skip/tanpa Docker/junit kosong = GAGAL, bukan lolos diam-diam. Di lokal
# tanpa flag itu, tanpa Docker tahap ini hanya memberi peringatan keras.
APKSIM_IMAGE="${APKSIM_IMAGE:-ghcr.io/aglose/apksim:0.109.0}"
APKSIM_REQUIRED="${APKSIM_REQUIRED:-0}"

fail_apksim() {
    echo "ERROR: $1" >&2
    exit 1
}

# apksim hanya memasangkan APK app + APK androidTest-nya, jadi test
# instrumented Android-specific WAJIB tinggal di modul app agar benar-benar
# berjalan di CI. Test di src/androidTest modul lain akan gagal di sini
# (bukan terabaikan diam-diam) selama APKSIM_REQUIRED=1.
misplaced="$(find core feature -path '*/src/androidTest/*' -name '*.kt' 2>/dev/null || true)"
if [ -n "$misplaced" ]; then
    if [ "$APKSIM_REQUIRED" = "1" ]; then
        echo "$misplaced" >&2
        fail_apksim "instrumented test di luar modul app tidak berjalan di apksim CI; pindahkan ke app/src/androidTest"
    fi
    echo "WARNING: instrumented test di luar modul app TIDAK berjalan di apksim:" >&2
    echo "$misplaced" >&2
fi

if [ "${APKSIM_SKIP:-0}" = "1" ]; then
    if [ "$APKSIM_REQUIRED" = "1" ]; then
        fail_apksim "APKSIM_SKIP=1 tidak diizinkan saat APKSIM_REQUIRED=1"
    fi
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
    if [ "$APKSIM_REQUIRED" = "1" ]; then
        [ -f "$OUT_DIR/junit.xml" ] || fail_apksim "junit.xml apksim tidak ditemukan"
        total_tests="$(grep -o 'tests="[0-9]*"' "$OUT_DIR/junit.xml" | grep -o '[0-9]*' | awk '{s+=$1} END {print s+0}')"
        [ "$total_tests" -ge 1 ] || fail_apksim "apksim menjalankan 0 test (total=$total_tests)"
        echo "apksim tests executed: $total_tests"
    fi
else
    if [ "$APKSIM_REQUIRED" = "1" ]; then
        fail_apksim "docker tidak tersedia padahal APKSIM_REQUIRED=1"
    fi
    echo "WARNING: docker tidak tersedia — tahap apksim DILEWATI." >&2
    echo "WARNING: install Docker (atau tarball rilis apksim) untuk menjalankan" >&2
    echo "WARNING: instrumented test; jangan ganti dengan AVD tanpa ADR baru." >&2
fi

echo "VERIFY OK"
