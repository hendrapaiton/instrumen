# Desain Fase 8 (P7): Hardening, Retensi & Penerimaan v1

Tanggal: 2027-01-01 · Acuan: `ROADMAP.md` Fase 8, `docs/02` §9, `docs/03` §3 (P7)/§7/§8, ADR-0003 (D6)

## Intent

Menutup roadmap v1: data lama dibersihkan otomatis dan dapat dihapus manual,
struktur modul mencapai target ADR-0003 (D6 jatuh tempo), keamanan diaudit
dengan bukti yang dapat diulang, dokumentasi repo lengkap, dan 12 skenario
penerimaan `docs/03` §8.3 dibuktikan terhadap server nyata. Fondasi yang sudah
ada dipakai apa adanya: query retensi Room (`deleteExpired`/`deleteOlderThan`/
`deleteAll`), direktori file kredensial Keystore yang dapat dibandingkan dengan
tabel `credentials`, konfigurasi keamanan sejak Fase 1 (manifest
`allowBackup=false`, backup + data-extraction rules, network security config,
aturan R8 serializer), `SettingsDataStore` dengan hari retensi, dan harness
`RealServerSmokeInstrumentedTest` (saat ini skipped tanpa env).

## Goals

- WorkManager retensi harian menjalankan kebijakan `02` §9.2 persis; logika
  kebijakan murni dan teruji tanpa WorkManager.
- Aksi manual "Hapus semua data" (Room + Keystore + reset DataStore) di Pengaturan.
- Modul `:features` tunggal dipecah menjadi `feature:*` per tujuan + `core:domain`
  untuk tipe domain bersama — perilaku tidak berubah (gerbang hijau sebelum/sesudah).
- Audit keamanan tertulis dengan bukti yang dapat diulang ulang (script/test),
  nol temuan kategori tinggi terbuka.
- `README.md` repo: setup server, `adb reverse`, `orkestra-admin key issue`,
  contract test, batasan diketahui.
- Bukti penerimaan 12 skenario §8.3 di `docs/acceptance-v1.md`, termasuk deviasi
  fixture tiny yang diketahui.
- Gerbang penerimaan v1 `03` §7 terpenuhi atau terdokumentasi deviasinya.

## Non-goals / Anti-goals

- Tidak ada ekspor/impor data (`02` §9.3 — ditunda pasca-v1 per roadmap §7).
- Tidak ada perubahan skema Room, kontrak API, atau perilaku fitur selain
  yang diperlukan pemecahan modul dan temuan audit.
- Tidak ada WorkManager untuk pekerjaan lain (sync, upload) — hanya retensi.
- Anti-goal: retensi yang menghapus data di luar kebijakan tertulis; "hapus
  semua" yang menyisakan secret (file Keystore/DataStore); pemecahan modul
  yang mengubah perilaku; klaim audit tanpa bukti yang dapat dijalankan ulang.

## Constraints

- Retensi (`02` §9.2): periodic harian `ExistingPeriodicWorkPolicy.KEEP`, tanpa
  syarat jaringan; hapus `response_records` yang `expires_at < now` atau lebih tua
  dari `response_retention_days`; hapus `usage_events` lebih tua dari
  `usage_retention_days`; hapus `embedding_records`/`completion_runs` lebih tua dari
  retensi **bila opt-in aktif** untuk jenisnya; bersihkan file kredensial yatim
  (file di direktori Keystore tanpa baris `credentials`).
- Dependensi baru satu-satunya yang diizinkan: `androidx.work:work-runtime-ktx`
  terpin di version catalog (tanpa wildcard), kompatibel compileSdk 33.
- Pemecahan modul mempertahankan nama paket (`id.instrumen.features.*` tetap sebagai
  nama paket di modul baru) sehingga impor dan Koin binding tidak berubah maknanya;
  batas layer `presentation -> domain <- data` tetap: modul feature hanya bergantung
  ke `core:domain` + `core:model`/`core:common`/`core:designsystem`, bukan sebaliknya.
- Audit harus dapat diulang: setiap klaim keamanan utama dipasangkan dengan
  perintah/test di repo (grep konfigurasi, test instrumented, atau output build).
- Bukti penerimaan memakai server fixture tiny yang sama dengan smoke yang ada;
  deviasi yang sudah diketahui (structured/tool output fixture menghasilkan `<unk>`)
  dicatat apa adanya, bukan disembunyikan dengan melonggarkan asersi.

## Approaches

1. **Satu spec/plan/branch/PR, pecah modul dulu (dipilih).** Mengikuti pola Fase 6–7.
   Pecah modul sebagai refactor penjaga perilaku di awal (gerbang hijau membuktikan
   nol perubahan perilaku), baru retensi, audit, docs, dan penerimaan di atasnya.
2. **PR terpisah per kelompok kerja.** Pecah modul sendiri bisa menjadi PR-nya,
   retensi+audit PR lain. Lebih banyak siklus review/CI dan risiko konflik pilin
   (stacked) berlipat. Ditolak demi efisiensi — mitigasi risikonya adalah urutan
   task: pecah modul terisolasi sebagai commit-commit awal tanpa perubahan logika.
3. **Pecah minimal (hanya presentation per tujuan, domain tetap di satu modul bersama).**
   Tidak memenuhi target ADR-0003/D6 yang menuntut `feature:*` dengan batas layernya.
   Ditolak.

## Keputusan desain (disetujui pengguna, 2027-01-01)

- **D-P7-1 Satu PR, urutan:** (1) pecah modul, (2) retensi + hapus semua,
  (3) audit keamanan + perbaikan temuannya, (4) README + bukti penerimaan,
  (5) gerbang penuh + ROADMAP. Branch ini bertumpuk di atas branch Fase 7 (PR #12).
- **D-P7-2 Struktur modul target:**
  - `:core:domain` — seluruh tipe domain yang kini di `features/domain`
    (Chat/Connections/Models/Playgrounds/UseCases), tanpa dependensi Android UI.
  - `:feature:connections` — ConnectionsScreen/ViewModel.
  - `:feature:chat` — ChatScreen/ViewModel + PlaygroundScreen/ViewModel.
  - `:feature:models` — ModelsScreen/ViewModel.
  - `:feature:settings` — SettingsScreen/ViewModel (termasuk Diagnostics).
  - `:features` dihapus; `:app` bergantung ke keempat modul feature.
  - Nama paket tetap `id.instrumen.features.*` di semua modul baru (impor tidak berubah).
- **D-P7-3 Kebijakan retensi murni** di `core:domain` (`RetentionPolicy` +
  `RetentionPlan`): menghitung cutoff dari `now` + hari retensi dari SettingsState,
  dan daftar kunci file yatim dari (nama file di direktori, storageKey dari Room) —
  semua murni dan teruji unit. `RetentionWorker` (WorkManager) hanya adaptor:
  panggil repository retensi (`app/data`) yang menjalankan daftar aksi pada DAO.
  Penjadwalan dilakukan saat aplikasi dimulai (enqueue unik `KEEP`, interval 1 hari).
- **D-P7-4 "Hapus semua data"** sebagai use case di `app/data`: transaksi Room
  `clearAllTables()` + hapus semua file direktori kredensial Keystore + reset
  DataStore (kecuali yang disetujui — keputusan: reset penuh ke default, termasuk
  profil aktif) lalu state UI kembali ke onboarding. Konfirmasi dua langkah di UI.
- **D-P7-5 Audit sebagai artefak teruji:** `docs/security-audit-v1.md` berisi
  checklist per item gerbang `03` §7 dengan bukti (file:line / perintah / nama test),
  ditambah test instrumented baru untuk celah bukti yang ada:
  `KoinGraphInstrumentedTest` (`verify()` graf produksi ter-resolve),
  throttle stream sintetis 10.000 chunk (bukti persist throttle coordinator),
  dan verifikasi runtime cleartext release tidak relevan di debug — dibuktikan via
  konfigurasi `network_security_config.xml` + assert isi file di unit test biasa
  (baca file res dari classpath test app? — pilih pola yang tersedia di repo; bila
  tak praktis, cukup bukti grep di dokumen audit).
- **D-P7-6 Penerimaan:** perluas `RealServerSmokeInstrumentedTest` (env-gated seperti
  sekarang) untuk menjalankan skenario §8.3 yang dapat dilakukan dari klien melawan
  fixture tiny (chat/stream/multibyte/stop/401/responses/embeddings/process-death
  via recreate), lalu catat hasilnya per skenario di `docs/acceptance-v1.md`
  termasuk deviasi. Skenario yang mustahil di fixture (5: output strict ter-parse
  dengan tiny-random `<unk>`) dicatat sebagai deviasi diketahui dengan bukti
  MockWebServer dari Fase 6 sebagai pengganti.
- **D-P7-7 Dependensi WorkManager dipin versi kompatibel compileSdk 33** di
  `gradle/libs.versions.toml` (kandidat awal 2.8.1; verifikasi via build —
  bila menuntut compileSdk lebih tinggi, turunkan versi, jangan naikkan SDK).

## Rincian implementasi

### Pecah modul
- Buat `:core:domain` (library Kotlin Android minimal mengikuti pola modul core lain:
  namespace, compileSdk 33, detekt/ktlint), pindahkan `features/domain/*` ke sana
  (nama paket tetap).
- Buat empat modul feature; pindahkan file presentation per tujuan; sesuaikan
  `build.gradle.kts` tiap modul (dependensi: core:domain, core:model, core:common,
  core:designsystem, compose, koin-viewmodel — meniru pola `:features` saat ini).
- Hapus modul `:features`; `settings.gradle.kts` diperbarui.
- `:app` bergantung ke keempat modul feature. `AppModule` tidak berubah selain
  impor bila perlu.
- Gerbang pecah modul: seluruh gerbang lama hijau tanpa perubahan file tes
  (selain path) — membuktikan nol perubahan perilaku.

### Retensi & hapus semua
- `core:domain`: `RetentionPolicy.plan(nowMillis, settings): RetentionPlan`
  (cutoff usage/responses/embeddings/completions sebagai epoch millis),
  `orphanCredentialFiles(fileNames: List<String>, storageKeys: Collection<String>): List<String>`
  (nama file `*.bin` → storageKey dengan mengembalikan sanitasi yang sama seperti
  `KeystoreCredentialStore` — sanitasi diduplikasi sebagai fungsi murni bersama
  atau dipindah ke `core:datastore` dan dipakai kedua sisi; pilihan plan).
- `app/data`: `RetentionExecutor` menjalankan plan pada DAO
  (`deleteExpired`, `deleteOlderThan`) + hapus file yatim via `KeystoreCredentialStore`
  (tambah operasi `listEntryFiles()`/`deleteFile(name)` bila belum ada).
- `app/work`: `RetentionWorker : CoroutineWorker` (WorkManager) memanggil executor;
  penjadwalan dari `InstrumenApplication.onCreate` (`enqueueUniquePeriodicWork` KEEP 1 hari).
- `wipeAllData()` use case/repository: transaksi clearAllTables + hapus direktori
  kredensial + reset DataStore; aksi UI di Pengaturan dengan konfirmasi dua langkah.

### Audit, docs, penerimaan
- `docs/security-audit-v1.md`: checklist → bukti (perintah/test/file). Perbaiki
  temuan bila ada (mis. aturan R8 kurang, label field, dsb.) sebagai commit terpisah.
- Test baru: `KoinGraphInstrumentedTest` (verify + resolve graph produksi),
  throttle 10.000 chunk pada coordinator (instrumented, pola Fase 5).
- `README.md` root: gambaran, prasyarat (JDK 17, SDK 33, AVD/apksim), setup server
  orkestra + `adb reverse`, `orkestra-admin key issue`, menjalankan `verify.ps1`/
  `verify.sh`, menjalankan fixture contract test, arsitektur modul, batasan diketahui
  (bind loopback, kuota, store Responses in-memory, deviasi fixture).
- `docs/acceptance-v1.md`: tabel 12 skenario §8.3 → status, bukti (nama test/log),
  deviasi. Smoke nyata dijalankan dengan env yang sama seperti Fase 4.

## Pengujian

- Unit: `RetentionPolicyTest` (semua cutoff + yatim), pemecahan modul tidak punya
  test baru selain gerbang lama yang tetap hijau.
- Instrumented: `RetentionExecutorInstrumentedTest` (seed data lama/baru per tabel,
  jalankan executor → hanya yang kedaluwarsa terhapus; file yatim terhapus, file
  ber-baris tetap), `wipeAllData` (semua tabel kosong + file kredensial hilang),
  `KoinGraphInstrumentedTest`, throttle 10.000 chunk.
- UI: satu Compose test untuk alur hapus-semua dengan konfirmasi (atau cukup VM test
  + assert tombol di Settings bila pola file existing mendukung).
- Gerbang penuh: semua unit + instrumented AVD + lint/detekt/ktlint + assemble
  debug/release; CI Linux/apksim pada PR.

## Risiko & catatan builder

- Pecah modul adalah refactor terbesar fase ini; bila antarmuka domain bersama
  ternyata saling mengunci antar-layar (mis. ChatViewModel memakai tipe Connections),
  penyesuaian minimal diperbolehkan selama batas layer tidak dilanggar — catat di ledger.
- WorkManager di apksim: instrumented test worker memakai `TestListenableWorkerBuilder`
  (work-testing) bila tersedia di versi terpin; bila tidak, uji executor-nya saja dan
  worker diuji sebagai adaptor tipis. Jangan menambah dependensi test di luar yang diizinkan
  tanpa ruling tercatat.
- Penerimaan server nyata bergantung pada fixture WSL yang bisa dibangun ulang;
  bila server tak dapat dibangun di sesi ini, buktikan skenario semaksimal mungkin
  via smoke yang ada dan catat sisanya sebagai belum terbukti dengan jujur di
  `acceptance-v1.md` — jangan klaim hijau palsu.
- Menutup roadmap: setelah Fase 8 merge, tidak ada fase tersisa; item §7 roadmap
  (OIDC penuh, foreground service, SQLCipher, ekspor data, pinning) tetap ditunda
  dengan pemicunya masing-masing.

## Di luar cakupan

Semua item roadmap §7 (pasca-v1 dengan pemicu). Tidak ada fitur pengguna baru selain
hapus-semua; tidak ada perubahan perilaku chat/playground.
