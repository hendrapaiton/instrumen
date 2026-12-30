# Instrumen — Klien Android Native (Kotlin) untuk Orkestra

Aplikasi Android native (Kotlin + Jetpack Compose + Material 3) sebagai klien penuh
server AI LLM **Orkestra** (Rust + Candle, kompatibel OpenAI): chat JSON/SSE,
structured output, tool calling, legacy completions, Responses API, embeddings,
models, dan diagnostik.

- **Rencana & keputusan:** [`ROADMAP.md`](ROADMAP.md) dan ADR di
  [`docs/adr/`](docs/adr/) (mulai ADR-0003 — matriks versi Fase 0).
- **Dokumen desain/kontrak:** [`docs/`](docs/) — `00` arsitektur, `01` kontrak API,
  `02` Room/state, `03` roadmap fase, `04` tech stack. Folder
  `docs/architecture/` + `docs/harness/` adalah snapshot historis server
  (lihat `docs/architecture/SNAPSHOT.md`).
- **Server** (repository terpisah, tidak diubah oleh proyek ini): `orkestra/` di
  workspace yang sama (`/root/rustopia/orkestra`).

## Build (CLI-only, tanpa Android Studio — D10)

Prasyarat di host pengembangan ini:

- **JDK 17** — di WSL: JDK 17 (mis. Temurin 17 tarball di `/root/opt/jdk-17*`,
  atau `pacman -S jdk17-openjdk` bila mirror tersedia). Di Windows: JDK 17
  terinstal dan `JAVA_HOME` ter-set.
- **Android SDK Linux 33** — platform `android-33` + build-tools **biner Linux**.
  SDK Windows (`%LOCALAPPDATA%\Android\Sdk`) tidak dapat dipakai untuk build di
  WSL karena build-tools-nya hanya berisi `aapt.exe` dsb. Pasang SDK Linux
  terpisah (di host ini `/root/android-sdk`) via cmdline-tools resmi:
  `sdkmanager "platforms;android-33" "build-tools;34.0.0" platform-tools`, lalu
  arahkan `ANDROID_HOME` (default `scripts/verify.sh`) atau `sdk.dir=` di
  `local.properties` (tidak di-commit) ke sana. SDK Windows tetap untuk
  AVD fallback (D12).
- **compileSdk/targetSdk 33, minSdk 26** (D11). Matriks versi persis:
  `docs/adr/0003-fase0-bootstrap-decisions.md`.

Perintah (jalankan di WSL dari root repo):

```bash
bash scripts/verify.sh        # gerbang penuh: assemble + unit test + lint + detekt + ktlint + apksim
./gradlew assembleDebug       # APK debug saja
./gradlew testDebugUnitTest   # unit test JVM
```

Di Windows (PowerShell, tanpa apksim — D12 hanya untuk Linux):

```powershell
powershell -ExecutionPolicy Bypass -File scripts/verify.ps1
# gerbang yang sama + instrumented test di AVD API 33 (androbalap_api33)
```

`verify.ps1` juga memperbaiki `sdk.dir` di `local.properties` bila masih
menunjuk SDK Linux (`/root/android-sdk`) ke SDK Windows dari `ANDROID_HOME`
atau `%LOCALAPPDATA%\Android\Sdk`.

## Simulator di Linux: apksim/droidsim, bukan AVD (D12)

> Di **Windows**, aturan ini tidak berlaku: apksim tidak dipakai, instrumented
> test berjalan di AVD API 33 (`androbalap_api33`) via `scripts/verify.ps1`,
> dan profil server memakai `10.0.2.2:3000` (emulator) atau `adb reverse`.

Di Linux/WSL, APK dan instrumented test dijalankan dengan **apksim/droidsim**
(headless, satu proses, tanpa VM/KVM), bukan Android Emulator/AVD:

```bash
./gradlew assembleDebug assembleDebugAndroidTest
mkdir -p out
cp app/build/outputs/apk/debug/*.apk app/build/outputs/apk/androidTest/debug/*.apk out/
docker run --rm -v "$PWD/out:/work" --entrypoint instrument.py \
  ghcr.io/aglose/apksim:0.109.0 app-debug.apk app-debug-androidTest.apk \
  --shards 2 --xml junit.xml --bundles bundles
```

Versi image dipin (jangan `:latest`). AVD Windows/physical device hanya fallback
untuk kasus di luar batas simulator (perilaku versi Android lama, Play Services,
multi-proses, timing perangkat nyata). Karena app dan server sama-sama di WSL,
profil server di Linux memakai `127.0.0.1:3000`/`3001` langsung (tanpa `10.0.2.2`).

## Signing

Release ditandatangani hanya bila `keystore.properties` ada (di luar Git; contoh:
`keystore.properties.example`). Tanpa berkas itu `assembleRelease` menghasilkan
artefak unsigned untuk gerbang CI.

## Struktur modul (P0)

`app` (composition root) + `core:common` / `core:model` (JVM murni) +
`core:network` / `core:database` / `core:datastore` / `core:designsystem` +
`:features` (dipecah menjadi `feature:*` sebelum P7). Ketergantungan:
`presentation → domain ← data`.
