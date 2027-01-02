# Instrumen — Klien Android untuk orkestra

Aplikasi Android native (Kotlin + Jetpack Compose) sebagai klien penuh server
**orkestra** (AI LLM API Provider kompatibel OpenAI, Rust + Candle):
Connections & Models, Chat (JSON/SSE, riwayat Room, structured output, tool
calling), playground Completions/Responses/Embeddings, dan Diagnostics.

Roadmap, keputusan arsitektur, dan bukti tiap fase ada di `ROADMAP.md`.
Kontrak API yang menjadi acuan seluruh klien ada di `docs/01-api-contract.md`.

## Prasyarat

| Komponen | Versi | Catatan |
|---|---|---|
| JDK | 17 (Microsoft OpenJDK terverifikasi di host asal) | `JAVA_HOME` ter-set |
| Android SDK | platform + build-tools **33** | `compileSdk`/`targetSdk` 33 terkunci (keputusan D11); **jangan** unduh platform terbaru |
| Emulator | AVD API 33 (`google_apis`, x86_64) | Di Windows untuk UI/instrumented test; CI Linux memakai apksim |
| adb | dari platform-tools SDK | |
| Server orkestra | repo terpisah (`orkestra/`) | Aplikasi ini **tidak** mengubah server; kontrak disinkronkan per SHA (lihat `ROADMAP.md`) |

Tidak ada Android Studio — pengembangan CLI-only (VS Code + Gradle wrapper),
keputusan D10. Tidak ada Compose Preview; verifikasi UI lewat emulator/CI.

## Build & verifikasi

```powershell
# Windows (host asal) — gerbang penuh lokal, termasuk instrumented di AVD:
scripts\verify.ps1

# Tanpa instrumented (lebih cepat):
scripts\verify.ps1 -SkipInstrumented
```

```bash
# Linux/WSL:
bash scripts/verify.sh
```

Perintah di atas menjalankan `assembleDebug`, `assembleRelease`,
`testDebugUnitTest`, `lintDebug`, `detekt`, `ktlintCheck` (+ instrumented
di AVD untuk `verify.ps1` penuh). CI GitHub (job Linux `verify.sh` termasuk
apksim dengan `APKSIM_REQUIRED=1`) adalah required check untuk merge ke `main`.

Target individual yang berguna:

```powershell
.\gradlew.bat :core:network:testDebugUnitTest   # fixture kontrak MockWebServer (P1)
.\gradlew.bat :core:domain:test                 # test domain murni (JVM)
.\gradlew.bat testDebugUnitTest                 # semua unit test
```

## Menjalankan melawan server nyata

Server orkestra hanya bind **loopback** — jangan longgarkan ke `0.0.0.0`.

1. Di WSL, dari repo server: `bash scripts/qa_e2e.sh` menjalankan server
   fixture tiny dua profil (chat `pinned` + embed `pinned-embed`) untuk QA
   server-side. Untuk smoke klien, jalankan binary server dengan profil chat
   (fixture `tiny-random` dari `scripts/gen_tiny_fixture.py` di repo server)
   pada port 3000.
2. Terbitkan API key di host server:
   `orkestra-admin key issue` (CLI admin **tidak** ada di UI aplikasi —
   key ditempel manual di layar Koneksi).
3. Jembatan emulator→host: `adb reverse tcp:3000 tcp:3000` (perangkat fisik)
   atau URL profil `http://10.0.2.2:3000` (AVD Windows). Di Linux/apksim,
   aplikasi sehost dengan server: pakai `http://127.0.0.1:3000` langsung.
4. Smoke otomatis server nyata (manual, bukan CI):
   - buat file `smoke-config.properties` berisi `baseUrl=...` dan `key=...`
     (key dari `orkestra-admin key issue`),
   - push ke `/sdcard/Android/data/id.instrumen.android/files/smoke-config.properties`,
   - jalankan:
     `.\gradlew.bat :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=id.instrumen.android.p4.RealServerSmokeInstrumentedTest`
   - tanpa file itu test ini ter-skip secara terprogram. Jangan pernah
     menaruh key di instrumentation arguments (tercatat di logcat) — itulah
     alasan file.

## Struktur modul

```
app            MainActivity + navigasi + wiring Koin/data
core:domain    tipe domain bersama (JVM murni)
core:common    Clock, dispatcher, AppResult pendukung
core:model     error/enum domain
core:network   Retrofit + SSE parser manual + DTO kontrak
core:database  Room v1 (12 tabel) + DAO
core:datastore DataStore preferensi + kredensial Keystore (AES-GCM)
core:designsystem  tema Material 3
feature:connections  layar Koneksi
feature:chat       layar Chat + Playground (Completions/Responses/Embeddings)
feature:models     layar Model
feature:settings   layar Pengaturan + Diagnostics
```

Aliran dependensi: `presentation -> domain <- data`. Kredensial hanya di
Android Keystore (AES-256-GCM, AAD per entri); tidak pernah di Room,
DataStore biasa, log, atau backup (`allowBackup=false`).

## Batasan yang diketahui

- Server bind loopback saja; akses dari perangkat fisik wajib
  `adb reverse`/tunnel — lihat `docs/00-preparation-architecture.md` §6.
- Kuota server 60 request/menit mencakup `GET /v1/models` dan
  `GET /v1/responses/{id}` — aplikasi men-cache model di Room dan
  mensinkronkan Responses hanya manual.
- Store Responses server in-memory TTL 1 jam: restart server menghapusnya;
  Room adalah cermin lokal (404 → status `EXPIRED` lokal).
- Tool calling hanya hidup pada streaming `tool_choice=required`/function;
  mode `auto` tidak memancarkan `tool_calls` (perilaku aktual server).
- `max_tokens` besar di-*clamp* server, bukan ditolak — klien tidak
  menjanjikan error 400 untuk nilai besar.
- Fixture tiny server mengubah argumen tool/structured output menjadi
  `<unk>` (deviasi harness yang diketahui) — bukti perilaku itu memakai
  MockWebServer, bukan server fixture. Lihat `docs/acceptance-v1.md`.
- `/metrics` server bersifat publik; di aplikasi hanya tampil lewat
  opt-in developer mode di Pengaturan.

Bukti penerimaan v1: `docs/acceptance-v1.md`. Audit keamanan:
`docs/security-audit-v1.md`.
