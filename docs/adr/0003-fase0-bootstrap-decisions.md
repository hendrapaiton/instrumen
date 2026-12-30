# ADR-0003 — Keputusan Bootstrap Fase 0 (Repository `instrumen`)

> Status: **Diterima** · Tanggal: 2026-12-29
> Konteks: Fase 0 roadmap (`ROADMAP.md` §4 Fase 0, audit QA §2.6). ADR ini **asli repo
> `instrumen`** (folder `docs/adr/`), bukan salinan server — salinan server berada di
> `docs/architecture/` (lihat `docs/architecture/SNAPSHOT.md`).

## 1. Lokasi proyek & repository (Q1, D9)

Proyek Android dibangun **di root repository ini** (`instrumen/`, branch `main`). Tidak ada
tugas membuat repository baru; yang terpisah adalah server `orkestra` di repo lain, dan
server tidak diubah oleh proyek ini. Keputusan lama di `docs/00`, `docs/03`, ADR-0002
salinan yang berbunyi "repository Android terpisah/baru di luar `orkestra`" telah
diselaraskan ke framing ini pada Fase 0 (kode Android tetap tidak pernah masuk repo server).

Hosting remote + CI (D9): repo saat ini masih lokal tanpa remote. Target hosting adalah
**GitHub (privat dengan nama `instrumen`)**; remote dan branch protection `main` dibuat
bersamaan bootstrap Fase 1, sebelum PR pertama. Gerbang mutu Fase 1 dijalankan sebagai
script lokal (`gradlew`) yang sama persis dengan langkah CI, sehingga tidak ada gerbang
yang hanya hidup di CI. Bila hosting final berbeda (GitLab), ADR ini direvisi — keputusan
yang tidak berubah: nama repo `instrumen`, branch utama `main`, tanpa wildcard versi.

## 2. Tooling & SDK (terkunci D10/D11, dipropagasikan ke dokumen hulu)

- **D10 — CLI-only:** tanpa Android Studio. VS Code + JDK 17 + Android SDK + AVD yang
  sudah terinstal; build/test/lint lewat Gradle wrapper. Konsekuensi diterima: tidak ada
  Compose Preview (verifikasi UI lewat emulator). Prasyarat "Android Studio" di `docs/03`
  §1 **dihapus**.
- **D11 — SDK 33:** `compileSdk = targetSdk = 33`, `minSdk = 26`. Platform, build-tools,
  system-image, dan AVD API 33 yang sudah terinstal dipakai apa adanya; tidak ada unduhan
  platform/system-image terbaru. Instrumented test lokal berjalan di `androbalap_api33`.
  Semua bunyi "stabil terbaru/API terbaru" di `docs/00` §10, `docs/03` §1/P0/kriteria
  penerimaan, dan `docs/04` §1/§7 diganti ke batas ini.

## 3. Identitas aplikasi (D1)

- `applicationId` **terkunci `id.instrumen.android`** (satu-satunya nilai yang diusulkan
  dokumen hulu; tidak diubah setelah rilis pertama tanpa migrasi).
- `namespace` AGP **ditetapkan `id.instrumen.android`** (disamakan dengan `applicationId`,
  konvensi AGP modern). Keduanya wajib ditulis eksplisit di `build.gradle.kts` modul `app`
  saat bootstrap; paket Kotlin mengikuti struktur Clean modul masing-masing.

> **Revisi 2026-12-30 — rename proyek:** nama proyek dan seluruh referensi di
> repo utama diganti dari nama sebelumnya menjadi **Instrumen**
> (`applicationId`/`namespace` `id.instrumen.android`, paket `id.instrumen.*`,
> nama tampil "Instrumen", repo target GitHub `instrumen`). Rename dilakukan
> **sebelum** remote/rilis pertama dibuat, sehingga tidak ada migrasi pengguna
> atau data. Snapshot historis server (`docs/architecture/`, `docs/harness/`)
> tidak diubah.

## 4. Matriks versi (D2) — hanya pasangan resmi compileSdk 33 + JDK 17

Host hanya memiliki **JDK 17.0.21.1** (JDK 21 tidak terinstal). AGP/Kotlin/Compose/Room
"terbaru" mensyaratkan compileSdk ≥ 34/35 sehingga **ditolak** untuk proyek ini. Pasangan
terkunci berikut adalah generasi yang resmi mendukung compileSdk 33 dan saling kompatibel;
semua dipin di `gradle/libs.versions.toml` tanpa wildcard:

| Komponen | Versi terkunci | Catatan kompatibilitas |
|---|---|---|
| JDK | 17 (toolchain) | Satu-satunya JDK di host; AGP 8.2 mensyaratkannya |
| Gradle wrapper | 8.2.1 | Minimum AGP 8.2; memakai daemon JDK 17 |
| Android Gradle Plugin | 8.2.2 | compileSdk 33 didukung (maksimum teruji 34); build-tools default 34.0.0 sudah terinstal |
| Kotlin | 1.9.20 | Pasangan Compose Compiler 1.5.4 (revisi Fase 1, lihat catatan di bawah) |
| Compose Compiler | `kotlinCompilerExtensionVersion 1.5.4` | Pasangan wajib untuk Kotlin 1.9.20 (bukan plugin, bukan terpisah) |
| KSP | 1.9.20-1.0.14 | Untuk Room 2.5.2 (dipakai mulai P2) |
| Compose BOM | 2023.10.01 | Memetakan UI 1.5.4 / Material 3 1.1.2 (terkompilasi terhadap SDK 33) |
| Room | 2.5.2 | `exportSchema` untuk migration test; mulai dipakai di P2 |
| Navigation Compose | 2.6.0 | Terkompilasi terhadap SDK 33 (2.7.x mensyaratkan 34, terbukti Fase 1) |
| Lifecycle / ViewModel Compose | 2.6.2 | Terverifikasi lolos metadata SDK 33 pada Fase 1 |
| Activity Compose | 1.7.2, Core-ktx 1.10.1 | Terkompilasi terhadap SDK 33 (1.8.2/1.12.0 mensyaratkan 34) |
| Koin | 3.5.3 (`koin-android`, `koin-androidx-compose`) | Kompatibel Kotlin 1.9 |
| Retrofit / OkHttp / MockWebServer | 2.9.0 / 4.12.0 | `okhttp-sse` 4.12.0 untuk evaluasi D4 |
| kotlinx.serialization (plugin + json) | 1.6.2 | Kompatibel Kotlin 1.9.22 |
| DataStore | 1.0.0 | Preferensi non-rahasia saja |
| WorkManager | 2.8.1 | Retensi P7; generasi compileSdk 33 |
| Coroutines | 1.7.3 | `DispatcherProvider` dapat diuji |
| Test | JUnit 4.13.2, AndroidX Test Ext JUnit 1.1.5, Espresso 3.5.1, Robolectric 4.11.1, Turbine 1.0.0 | Robolectric 4.11.1 mendukung SDK 33; Ext JUnit 1.1.5 berpasangan dengan Espresso 3.5.1 (versi "1.5.0" yang semula tertulis tidak ada) |

**Revisi matriks Fase 1 (2026-12-29, bukti `checkDebugAarMetadata`):** versi semula
(Kotlin 1.9.22, Compose BOM 2024.02.02/UI 1.6.x, Activity 1.8.2, Navigation 2.7.5,
Core-ktx 1.12.0, Room 2.6.1) **terkompilasi terhadap SDK 34** — metadata AAR-nya menolak
`compileSdk 33` pada 34 dependensi. Karena D11 mengunci compileSdk 33, matriks di atas
diturunkan ke generasi terakhir yang terkompilasi terhadap SDK 33 (tabel ini). Room
diturunkan ke 2.5.2 dan baru bergabung ke graf dependensi pada P2. Alternatif yang
ditolak: menaikkan `compileSdk` ke 34 (melanggar bunyi harfiah D11) demi versi lebih baru.

Aturan perubahan matriks: menaikkan satu komponen wajib menjalankan seluruh gerbang P0
(`assembleDebug/Release`, unit test, lint) dan mencatat ADR pengganti; dilarang diam-diam
mengunduh platform terbaru untuk mengakomodasi versi baru (bertentangan dengan D11).

## 5. Keputusan lain yang dikunci pada Fase 0

- **D3 (Markdown):** v1 **tanpa library Markdown dan tanpa JS/WebView** — teks polos
  monospace untuk blok kode dan fallback renderer ringan internal untuk judul/paragraf
  bila diperlukan di P4. Library Markdown hanya boleh masuk setelah evaluasi terpisah
  (lisensi, ukuran, keamanan) di P4; keputusan ini adalah default aman yang dikunci, bukan
  penundaan tanpa pemilik.
- **D5 (kredensial):** **Android Keystore langsung** (AES-256-GCM, IV acak 12 byte, AAD
  `credentialId || profileId`). Tink tidak dipakai di v1.
- **D6 (modul):** struktur target `app` + `core:*` + `feature:*`; diperbolehkan memulai
  fitur sebagai package di satu modul `:features` untuk P3–P4 dengan batas
  `presentation → domain ← data` yang wajib sejak hari pertama, dan **wajib dipecah
  menjadi `feature:*` sebelum P7**.
- **D7** tetap default roadmap (`Flow` list; Paging 3 hanya bila riwayat panjang di P4).

## 6. Salinan snapshot server (Q9) & bukti server (G9)

`docs/architecture/` dan `docs/harness/` adalah **snapshot historis repo server**,
dibungkus manifest `docs/architecture/SNAPSHOT.md` (asal SHA, isi, aturan *contract
sync*). Snapshot tidak berada di jalur baca utama implementasi klien — jalur utama adalah
`docs/00–04` + `ROADMAP.md` + ADR di folder ini. Output harness lama (159 PASS / 9
deviasi) bertanda historis; angka berlaku adalah **167 PASS / 0 FAIL / 2 deviasi
diketahui** dari `qa_e2e.sh` pada HEAD server `f98b751…` (2026-12-29), yang menutup G9
untuk lingkup server-side. Sinkronisasi ulang salinan hanya terjadi bersama perubahan
kontrak di Fase 1 (gerbang *contract sync*, `docs/03` §6).

## 7. Simulator di Linux: apksim/droidsim, bukan AVD (D12, 2026-12-29)

Host build utama proyek ini adalah **Linux (WSL2)**. Di Linux, AVD/Android Emulator
**tidak dipakai**: menjalankan APK dan instrumented test memakai **apksim/droidsim**
— simulator ringan yang menjalankan APK langsung dalam satu proses di atas framework
Android (API 37) dengan layanan sistem tersimulasi, tanpa VM, tanpa boot, dan tanpa
KVM (`/dev/kvm`). Dua varian yang diakui, keduanya belum terinstal di host ini per
2026-12-29 dan instalasinya adalah tugas bootstrap Fase 1, bukan prasyarat dokumen:

- **apksim (aglose/apksim)** di Linux: image Docker headless
  `ghcr.io/aglose/apksim:<versi terpin>` (±680 MB, x86_64/arm64); instrumented test
  dijalankan dengan `instrument.py` atas pasangan APK aplikasi + APK androidTest
  (`assembleDebug` + `assembleDebugAndroidTest`), persis seperti `connectedAndroidTest`
  pada emulator. Tersedia juga tarball rilis untuk host tanpa Docker (≥ 0.109.0).
- **droidsim (Google, di dalam Android CLI)**: `ANDROID_CLI_APKSIM=1 android apksim …`
  untuk x86-64 Linux; dipin sebagai alternatif bila Android CLI resmi dipakai.

**Lingkup platform (penegasan Fase 1, host Windows):** keputusan D12/apksim di
bawah ini **hanya berlaku di Linux/WSL**. Di Windows, apksim **tidak dipakai** —
APK dan instrumented test dijalankan di AVD Android Emulator API 33
(`androbalap_api33`) atau perangkat fisik via `connectedDebugAndroidTest`,
digerbangkan oleh `scripts/verify.ps1` (cermin Windows dari `scripts/verify.sh`).
Alasan: AVD Windows memang tersedia dan menjadi satu-satunya jalur yang dapat
menguji perilaku framework nyata (Keystore, Room, process death) untuk fase
berikutnya.

Konsekuensi yang diterima dan wajib dijaga:

1. Gerbang instrumented/UI di Linux berjalan di apksim (headless), **bukan** di
   AVD API 33 host Windows. Kedaluwarsa asumsi "API 33 teruji di emulator" pada
   D11 diganti: yang teruji lokal adalah perilaku di framework simulator dengan
   gerbang kompatibilitas `targetSdk`.
2. Batas simulator (bukan pengganti emulator penuh): satu proses aplikasi, tanpa
   Google Play Services/kamera nyata, jam tersimulasi, dan perilaku spesifik versi
   Android lama tidak dapat direproduksi. Kasus-kasus itu — dan hanya kasus-kasus
   itu — menjadi alasan memakai AVD Windows/physical device sebagai fallback.
3. Konektivitas server menjadi lebih sederhana di Linux: aplikasi (di dalam WSL)
   dan server `orkestra` (di dalam WSL) sehost, sehingga profil server memakai
   `127.0.0.1:3000` langsung. Mekanisme `10.0.2.2`/`adb reverse` hanya berlaku
   untuk fallback emulator Windows/perangkat fisik.
4. Versi image apksim **dipin** di script gerbang (bukan `:latest`); menaikkannya
   wajib melewati seluruh gerbang P4/P7 yang relevan.

## Konsekuensi

Fase 1 (bootstrap Gradle) dapat dimulai tanpa keputusan terbuka selain eksekusi D9
(remote). Setiap penyimpangan dari ADR ini memerlukan ADR baru; dokumen hulu `docs/00`,
`docs/03`, `docs/04` yang bertentangan dengan ADR ini dianggap usang pada bagian tersebut
dan telah diselaraskan pada Fase 0.
