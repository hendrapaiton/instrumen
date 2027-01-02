# Fase 8 (P7): Hardening, Retensi & Penerimaan v1 — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Menutup roadmap v1 — modul dipecah sesuai target ADR-0003, retensi harian terjadwal + hapus-semua-data tersedia, keamanan diaudit dengan bukti yang dapat diulang, dokumentasi repo lengkap, dan 12 skenario penerimaan `docs/03` §8.3 terdokumentasi buktinya.

**Architecture:** Pecah modul adalah refactor penjaga perilaku pertama (nama paket tidak berubah). Retensi dipisahkan tiga lapis: kebijakan murni di `core:domain` (`RetentionPolicy`), eksekusi DAO/file di `app/data` (`RetentionExecutor`, `wipeAllData`), dan adaptor jadwal tipis `RetentionWorker` (WorkManager, dipin versi kompatibel SDK 33). Audit adalah artefak tertulis (`docs/security-audit-v1.md`) yang setiap klaimnya menunjuk perintah/test yang dapat dijalankan ulang; penerimaan dicatat di `docs/acceptance-v1.md` dengan pemetaan jujur per skenario.

**Tech Stack:** Kotlin 1.9.20, AndroidX WorkManager (versi terpin), Jetpack Compose + Material 3, Room 2.5.2, Koin, kotlinx.serialization, MockWebServer (instrumented, AVD API 33 + apksim CI).

**Spec:** `docs/superpowers/specs/2027-01-01-fase8-p7-hardening-design.md`

## Global Constraints

- Kebijakan retensi persis `docs/02` §9.2: periodic harian `ExistingPeriodicWorkPolicy.KEEP`, tanpa syarat jaringan; hapus hanya yang melewati cutoff; embedding/completion history hanya dibersihkan bila opt-in masing-masing aktif.
- Dependensi baru satu-satunya: `androidx.work:work-runtime-ktx` terpin tanpa wildcard di version catalog, kompatibel compileSdk 33 (verifikasi via build; turunkan versi bila perlu, jangan naikkan SDK).
- Pemecahan modul tidak mengubah nama paket, perilaku, atau skema Room; batas layer `presentation -> domain <- data` dijaga (modul feature tidak bergantung ke `app`, `core:domain` tidak bergantung ke Android UI).
- "Hapus semua data" harus menghilangkan secret dari semua tempat: Room `clearAllTables()`, semua file direktori kredensial, dan reset DataStore ke default — terverifikasi test.
- Setiap klaim audit keamanan v1 harus menunjuk bukti yang dapat dijalankan ulang (perintah/test/file:line); tidak ada klaim tanpa bukti.
- Skenario penerimaan yang tidak dapat dibuktikan melawan server fixture tiny dicatat sebagai deviasi/blum terbukti apa adanya — tidak ada klaim hijau palsu.
- Tanpa perubahan kontrak API/server; tanpa migrasi Room; SDK 33/JDK 17 tetap.

## Review Focus

- **CRITICAL**: Pemecahan modul menyembunyikan perubahan perilaku (binding Koin hilang, screen tak terdaftar, test diam-diam tidak lagi berjalan karena pindah modul). Dijaga Task 1: hitung test sebelum/sesudah di setiap modul + graf Koin ter-resolve di instrumented.
- **CRITICAL**: Retensi menghapus data yang belum lewat cutoff (off-by-one pada batas hari/epoch detik vs milidetik) — kehilangan permanen. Diuji Task 2/3 dengan data tepat di batas cutoff.
- **HIGH**: Hapus-semua menyisakan secret (file `.bin` kredensial atau DataStore) — diuji Task 3 dengan assert direktori kosong + settings default.
- **HIGH**: Worker terjadwal ganda menumpuk (tiap start aplikasi enqueue periodic baru). Dijaga `KEEP` + nama unik; diuji Task 4 sebatas yang dimungkinkan tanpa dependensi test baru.
- **HIGH**: Klaim audit "cleartext release tertutup / log bersih" tanpa bukti runtime. Dijaga Task 5: bukti berupa isi file konfigurasi yang di-assert + peninjauan logging interceptor yang ada.
- **MEDIUM**: Drift dokumentasi (README menyebut perintah/fitur yang tidak ada). Dijaga Task 6: setiap perintah di README dijalankan persis.

---

### Task 1: Pecah modul `:features` → `:core:domain` + `:feature:*`

**Files:**
- Create: `core/domain/build.gradle.kts`, `feature/connections/build.gradle.kts`, `feature/chat/build.gradle.kts`, `feature/models/build.gradle.kts`, `feature/settings/build.gradle.kts`
- Move (dengan `git mv`, nama paket tetap `id.instrumen.features.*`):
  - `features/.../domain/*` → `core/domain/src/main/kotlin/id/instrumen/features/domain/*`
  - `ConnectionsScreen.kt`, `ConnectionsViewModel.kt` → `feature/connections/.../presentation/`
  - `ChatScreen.kt`, `ChatViewModel.kt`, `PlaygroundScreen.kt`, `PlaygroundViewModel.kt` → `feature/chat/.../presentation/`
  - `PlaceholderScreen.kt` → modul pemilik yang memakainya (cek pemakaian dengan grep; bila tak dipakai di mana pun, hapus dengan ruling tercatat)
  - `ModelsScreen` + `ModelsViewModel` → `feature/models/...`; `SettingsScreen` + `SettingsViewModel` → `feature/settings/...` (kedua file gabungan `ModelsAndSettingsScreens.kt`/`ModelsAndSettingsViewModels.kt` dipecah per kelas terlebih dahulu)
- Modify: `settings.gradle.kts` (ganti `:features` dengan lima modul baru), `app/build.gradle.kts` (dependensi empat modul feature), file-file test yang pindah modul
- Test: seluruh test existing pindah ke modul pemilik subjeknya (`:core:domain` untuk test domain murni: ChatValidator/MetricParser/Cosine/PlaygroundValidator; `:feature:chat` untuk Chat/PlaygroundViewModelTest — dst., diputuskan per file dari isinya)

**Interfaces:**
- Consumes: struktur `:features` saat ini; template `core/common/build.gradle.kts` (JVM) untuk `:core:domain`; template `features/build.gradle.kts` (Android library) untuk modul feature.
- Produces: modul `:core:domain`, `:feature:connections`, `:feature:chat`, `:feature:models`, `:feature:settings`; `:app` bergantung ke keempatnya; graf Koin dan navigasi tidak berubah semantik.

- [ ] **Step 1: Inventarisasi**

Daftarkan semua file di `features/src/main` dan `features/src/test` beserta pemilik modulnya di ledger. Catat jumlah test per kelas sebelum pemindahan (`testDebugUnitTest` penuh + hitung dari laporan XML) sebagai baseline.

- [ ] **Step 2: Buat modul baru dan pindahkan file**

Buat `core:domain` (kotlin.jvm, toolchain 17, deps: `:core:model`, coroutines-core, koin-core bila perlu — cek impor domain aktual) dan empat modul feature (android.library, namespace mengikuti pola `id.instrumen.feature.<name>` — **nama direktori modul** `feature/<name>`, namespace bebas karena nama paket kode tetap). Pindahkan file dengan `git mv`; pecah dua file gabungan per kelas sebelum memindahkan. Sesuaikan dependensi tiap modul mengikuti impor aktualnya.

- [ ] **Step 3: Sambungkan build**

Perbarui `settings.gradle.kts` dan dependensi `:app`. Hapus direktori `:features` (setelah kosong). Jalankan `ktlintFormat` pada modul baru.

- [ ] **Step 4: Verify gerbang tidak berubah**

Run: `./gradlew testDebugUnitTest :app:assembleDebug :app:connectedDebugAndroidTest` (suite penuh di AVD)
Expected: semua hijau; jumlah test yang berjalan **sama** dengan baseline Step 1 (bukti tidak ada test yang hilang dalam pemindahan).

- [ ] **Step 5: Commit** (tiga commit terpisah agar mudah di-revert per kelompok)

```bash
git add core/domain settings.gradle.kts features app/build.gradle.kts
git commit -m "refactor(modul): domain bersama ke :core:domain"
git add feature app/build.gradle.kts settings.gradle.kts
git commit -m "refactor(modul): pecah :features menjadi feature:* per tujuan"
```

### Task 2: Kebijakan retensi murni (`RetentionPolicy`) — 7d? tidak, inti retensi P7

**Files:**
- Create: `core/domain/src/main/kotlin/id/instrumen/features/domain/Retention.kt`
- Test: `core/domain/src/test/kotlin/id/instrumen/features/domain/RetentionPolicyTest.kt`

**Interfaces:**
- Produces:
  - `data class RetentionPlan(val responseCutoffMillis: Long, val usageCutoffMillis: Long, val embeddingCutoffMillis: Long?, val completionCutoffMillis: Long?)` — null berarti jenis itu tidak dibersihkan pada run ini (bila opt-in off).
  - `object RetentionPolicy { fun plan(nowMillis: Long, usageRetentionDays: Int, responseRetentionDays: Int, embeddingHistoryEnabled: Boolean, completionHistoryEnabled: Boolean): RetentionPlan }` — cutoff = now − days×86400000 (konstanta bernama, bukan magic number).
  - `fun orphanCredentialFiles(fileNames: List<String>, storageKeys: Collection<String>): List<String>` — file `*.bin` yang kunci-nya (nama tanpa `.bin`, dengan sanitasi yang sama seperti `KeystoreCredentialStore`: ganti `[^A-Za-z0-9._-]` dengan `_`) tidak ada di storageKeys; nama non-`.bin` diabaikan.
  - Sanitasi nama file dipindah/diduplikasi sebagai fungsi murni di `core:datastore` security (`CredentialFileNames.sanitize(storageKey)`) dan dipakai `KeystoreCredentialStore.entryFile` — satu sumber kebenaran.

- [ ] **Step 1: Write the failing tests**

Kasus: cutoff tepat (now=10 hari dalam ms, usage 7 hari → cutoff 3 hari); respons memakai hari respons; embedding/completion null bila opt-in off dan terisi bila on; yatim: file dari storageKey dikenal (termasuk yang tersanitasi, mis. `a/b` → `a_b.bin`) tidak yatim, file asing yatim, file non-`.bin` diabaikan, daftar kosong aman.

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :core:domain:testDebugUnitTest --tests "*RetentionPolicyTest*"`
Expected: FAIL (kompilasi).

- [ ] **Step 3: Implement** sesuai Interfaces.

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :core:domain:testDebugUnitTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add core/domain core/datastore
git commit -m "feat(domain): kebijakan retensi murni + sanitasi nama file kredensial"
```

### Task 3: Eksekutor retensi + hapus-semua-data

**Files:**
- Modify: `core/datastore/src/main/kotlin/id/instrumen/core/datastore/security/CredentialSecretStore.kt` (+ `listEntryFiles(): List<String>`, `deleteAllEntries()`)
- Modify: `core/datastore/src/main/kotlin/id/instrumen/core/datastore/security/KeystoreCredentialStore.kt` (implementasi dua operasi di atas)
- Modify: `core/datastore/src/main/kotlin/id/instrumen/core/datastore/SettingsDataStore.kt` (tambah `resetAll()`)
- Create: `app/src/main/kotlin/id/instrumen/android/data/RetentionExecutor.kt`
- Modify: `core/database/src/main/kotlin/id/instrumen/core/database/dao/RecordDaos.kt` (tambah `ResponseRecordDao.deleteOlderThan(cutoffMillis)` bila belum ada — cek: query yang ada `deleteExpired(nowSeconds, olderThanMs)` sudah men-cover keduanya; pakai itu, jangan duplikasi)
- Test: `app/src/androidTest/kotlin/id/instrumen/android/p7/RetentionInstrumentedTest.kt` (baru)

**Interfaces:**
- Consumes: Task 2 (`RetentionPolicy`, `orphanCredentialFiles`); DAO yang ada (`responseRecordDao().deleteExpired`, `usageEventDao().deleteOlderThan`, `embeddingRecordDao().deleteOlderThan`, `completionRunDao().deleteOlderThan`); `SettingsDataStore.settings` untuk hari retensi + flag opt-in.
- Produces:
  - `class RetentionExecutor(database, settingsDataStore, credentialSecretStore, credentialDao, clock) { suspend fun runRetention(): RetentionReport; suspend fun wipeAllData() }`
  - `data class RetentionReport(val responsesDeleted: Int, val usageDeleted: Int, val embeddingsDeleted: Int, val completionsDeleted: Int, val orphanFilesDeleted: Int)`
  - `runRetention()`: buat plan dari settings+now → jalankan delete per plan (embedding/completion hanya bila plan cutoff non-null) → hitung file yatim dari `listEntryFiles()` vs `credentialDao` storageKeys (semua baris) → hapus file yatim via `delete`.
  - `wipeAllData()`: transaksi `database.clearAllTables()` → `credentialSecretStore.deleteAllEntries()` → `settingsDataStore.resetAll()`.

- [ ] **Step 1: Write the failing tests** (instrumented, Room in-memory + direktori file sementara via KeystoreCredentialStore asli di context test)

(a) Retensi: seed usage_events (lama vs baru terhadap cutoff settings), response_records (kedaluwarsa vs baru), embedding_records (opt-in on: lama terhapus, baru tetap; opt-in off: lama tetap), completion_runs serupa; satu file kredensial yatim + satu file sah (baris `credentials` ada) → setelah `runRetention()`: hanya yang kedaluwarsa hilang, file yatim hilang, file sah tetap, report cocok.
(b) Batas tepat: record dengan `created_at == cutoff` **tidak** terhapus (query `< cutoff`).
(c) `wipeAllData()`: semua tabel kosong, direktori kredensial kosong, settings kembali default (activeProfileId null, developerMetricsEnabled false).

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=id.instrumen.android.p7.RetentionInstrumentedTest"`
Expected: FAIL (kompilasi).

- [ ] **Step 3: Implement** sesuai Interfaces. `resetAll()` menghapus semua key preferensi (`dataStore.edit { it.clear() }`).

- [ ] **Step 4: Run test to verify it passes**

Run: perintah Step 2.
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app core
git commit -m "feat(retention): eksekutor retensi + hapus-semua-data"
```

### Task 4: RetentionWorker + penjadwalan + aksi UI hapus-semua

**Files:**
- Modify: `gradle/libs.versions.toml` (pin `androidx.work:work-runtime-ktx` versi kompatibel compileSdk 33 — kandidat 2.8.1; tanpa wildcard)
- Modify: `app/build.gradle.kts` (dependensi work)
- Create: `app/src/main/kotlin/id/instrumen/android/work/RetentionWorker.kt`
- Modify: `app/src/main/kotlin/id/instrumen/android/InstrumenApplication.kt` (enqueue unik KEEP 1 hari)
- Modify: `app/src/main/kotlin/id/instrumen/android/di/AppModule.kt` (binding executor untuk worker via Koin `getKoin()` di worker atau constructor injection WorkManager — pilih pola yang kompatibel; default: worker mengambil `RetentionExecutor` dari Koin global)
- Modify: `feature/settings/.../SettingsScreen.kt` + ViewModel-nya (seksi "Data" dengan tombol Hapus semua data + konfirmasi dua langkah)
- Test: `feature/settings/src/test/...` VM test untuk aksi wipe (mengikuti pola fake yang ada); instrumented worker sebatas executor sudah dibuktikan Task 3 — worker diuji tidak langsung di sini

**Interfaces:**
- Consumes: Task 3 (`RetentionExecutor.runRetention`, `wipeAllData`).
- Produces:
  - `RetentionWorker : CoroutineWorker` — `doWork()` menjalankan `runRetention()`; exception → `Result.retry()` hanya untuk kegagalan jaringan? (Tidak ada jaringan yang dipakai — exception apa pun → `Result.failure()` agar tidak retry-loop; catat alasannya di komentar kode.)
  - `RetentionScheduler.enqueue(context)` (object/fungsi di file yang sama): `PeriodicWorkRequestBuilder<RetentionWorker>(1, TimeUnit.DAYS)` + `enqueueUniquePeriodicWork("retention-daily", KEEP, ...)`.
  - Settings action `WipeAllData` + state konfirmasi; sukses → VM kembali ke state awal (settings default terbaca dari flow).

- [ ] **Step 1: Write the failing tests**

VM test: `WipeAllData` sukses → fake executor mencatat panggilan; gagal → errorMessage tampil. (Worker tanpa test baru — dedikasinya tipis dan executor-nya sudah teruji; ruling dicatat di ledger.)

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :feature:settings:testDebugUnitTest`
Expected: FAIL (kompilasi).

- [ ] **Step 3: Implement** sesuai Interfaces. Verifikasi versi WorkManager terkompilasi terhadap SDK 33 (`assembleDebug`); bila gagal, turunkan versi pin selangkah dan ulangi — jangan naikkan compileSdk.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :feature:settings:testDebugUnitTest :app:assembleDebug :app:assembleRelease`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add gradle/libs.versions.toml app feature/settings
git commit -m "feat(retention): RetentionWorker harian + aksi hapus semua data"
```

### Task 5: Audit keamanan + test bukti (Koin verify, throttle 10.000)

**Files:**
- Create: `docs/security-audit-v1.md`
- Create: `app/src/androidTest/kotlin/id/instrumen/android/p7/KoinGraphInstrumentedTest.kt`
- Modify: `app/src/androidTest/kotlin/id/instrumen/android/p4/GenerationCoordinatorInstrumentedTest.kt` (tambah satu test throttle) — atau file baru `ThrottleInstrumentedTest.kt` di paket yang sama mengikuti pola setup existing
- Modify: file konfigurasi seperlunya bila audit menemukan celah (manifest/res xml/proguard) — setiap perubahan disertai alasan di dokumen audit

**Interfaces:**
- Produces:
  - `KoinGraphInstrumentedTest`: `verify()` semua modul produksi + resolve minimal satu instance dari tiap binding kunci (database, credentialProvider, repository, coordinator, playgroundRepository, viewmodels) tanpa exception.
  - Test throttle: stream sintetis 10.000 chunk kecil dari MockWebServer (throttleBody) melalui coordinator; assert Room `appendContent` tidak dipanggil 10.000 kali — diukur dengan menghitung jumlah snapshot `updated_at` yang berubah? Pendekatan yang dapat diamati: patch/observasi lewat `MessageDao` tidak cukup; ukur waktu + jumlah emisi snapshot VM tidak meledak — **keputusan konkret di plan executor**: hitung query Room via `room` debug tidak tersedia; alternatif yang diterima: assert hasil akhir benar (teks tergabung penuh, usage lengkap) dan tidak ada kegagapan (selesai < timeout test), dengan throttle dibuktikan oleh konstanta `PERSIST_THROTTLE_MS` + hitungan panggilan `appendContent` lewat framing DAO test (wrapper DAO manual di test). Pilih wrapper DAO framing (pola fake DAO interface) — dapat dihitung persis: panggilan append ≤ jumlah chunk/ (200ms window) +margin; sederhananya assert < 1000 untuk 10.000 chunk.

- [ ] **Step 1: Write the failing tests** (Koin verify kemungkinan langsung hijau untuk graph yang sehat — bila hijau tanpa perubahan, itu temuan positif yang dicatat, bukan kegagalan proses; throttle test harus gagal lebih dulu bila throttle rusak — verifikasi dengan menonaktifkan sementara konstanta? Cukup catat RED hanya bila test memang membuktikan sesuatu yang belum ada)

Run: `./gradlew :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=id.instrumen.android.p7.KoinGraphInstrumentedTest,id.instrumen.android.p4.GenerationCoordinatorInstrumentedTest"`
Expected: dicatat apa adanya.

- [ ] **Step 2: Audit checklist** — jalankan per item dan catat di `docs/security-audit-v1.md`:
  nol secret di Room/DataStore/log (grep pola `llm_(dev|test|live)_` di kode/test resources + query pembuktian existing Fase 3 tetap hijau); izin manifest + `allowBackup=false` + backup/data-extraction rules (baca file); `network_security_config.xml` release cleartext false (baca file); FLAG_SECURE hanya di layar input key (grep); logging interceptor HEADERS teredaksi (baca `ApiClientFactory`); R8 release rules serializer/Retrofit (baca proguard + `assembleRelease`); dependensi tanpa wildcard (grep version catalog) + daftar dependensi runtime dari `./gradlew :app:dependencies --configuration releaseRuntimeClasspath`.

- [ ] **Step 3: Fix temuan** (bila ada) sebagai commit terpisah per temuan dengan pesan yang menyebut item audit.

- [ ] **Step 4: Commit**

```bash
git add docs/security-audit-v1.md app/src/androidTest
git commit -m "docs+test(audit): audit keamanan v1 + bukti Koin/throttle"
```

### Task 6: README repo + bukti penerimaan v1

**Files:**
- Create: `README.md`
- Create: `docs/acceptance-v1.md`
- Modify: `app/src/androidTest/kotlin/id/instrumen/android/p4/RealServerSmokeInstrumentedTest.kt` (perluas sebatas skenario yang dapat dilakukan dengan mekanisme env file yang sudah ada; bila perluasan berisiko, pertahankan apa adanya dan petakan skenario ke test MockWebServer yang sudah membuktikannya)

**Interfaces:**
- README wajib memuat dan terbukti dapat dijalankan: prasyarat (JDK 17, SDK 33, AVD `androbalap_api33` atau apksim), build+verifikasi (`scripts/verify.ps1`, `scripts/verify.sh`), cara menjalankan server orkestra fixture (perintah dari dokumentasi server yang sudah ada di `docs/harness/` — salin ringkas, jangan karang), `adb reverse tcp:3000`, `orkestra-admin key issue`, menjalankan contract test (`:core:network:testDebugUnitTest`), struktur modul, batasan diketahui (loopback-only, kuota 60/mnt, TTL Responses in-memory, deviasi fixture tiny).
- `acceptance-v1.md`: tabel 12 baris §8.3 → status (Terbukti di AVD/server nyata / Terbukti via MockWebServer / Deviasi) + bukti (nama test atau file log). Jalankan smoke nyata dengan mekanisme file kredensial yang sudah ada (`run-as` + file di direktori internal, seperti Fase 4) bila server fixture dapat dibangun dalam sesi; bila tidak, catat apa adanya.

- [ ] **Step 1: Tulis README** lalu jalankan setiap perintah build/test yang tertulis di dalamnya dari shell bersih (tanpa daemon bila perlu).

- [ ] **Step 2: Jalankan/extension smoke server nyata** sebatas kemampuan sesi; catat hasil mentah apa adanya ke `acceptance-v1.md`.

- [ ] **Step 3: Tulis acceptance-v1.md** dengan pemetaan 12 skenario.

- [ ] **Step 4: Commit**

```bash
git add README.md docs/acceptance-v1.md app/src/androidTest
git commit -m "docs: README repo + bukti penerimaan v1"
```

### Task 7: Gerbang penuh + ROADMAP tutup

**Files:**
- Modify: `ROADMAP.md` (centang Fase 8 + header status: roadmap selesai; §9 langkah terakhir diganti penutup)

- [ ] **Step 1: Full local gate**

Run: `./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease ktlintCheck detekt :app:connectedDebugAndroidTest`
Expected: semua hijau (detekt untuk semua modul yang memilikinya; instrumented penuh di AVD).

- [ ] **Step 2: Push + PR**

Branch `feat/fase8-p7-hardening` (bertumpuk di atas PR #12 Fase 7); tunggu CI hijau; merge hanya setelah required check hijau.

- [ ] **Step 3: Update ROADMAP**

Centang kelima tugas + kelima gerbang Fase 8 dengan bukti; header status menyatakan roadmap selesai (v1); §9 ditutup.

- [ ] **Step 4: Commit**

```bash
git add ROADMAP.md
git commit -m "docs: Fase 8 (P7) selesai — hardening, retensi & penerimaan v1"
```

---

## Self-review

- **Spec coverage:** D-P7-1 urutan → Task 1–7; D-P7-2 struktur modul → Task 1; D-P7-3 kebijakan murni + worker tipis → Task 2–4; D-P7-4 hapus semua → Task 3/4; D-P7-5 audit bukti → Task 5; D-P7-6 penerimaan → Task 6; D-P7-7 pin WorkManager → Task 4 Step 3. Gerbang `03` §7: endpoint terakses (Fase 2–7, diringkas Task 6), fixture/SSE **hijau** (suite penuh), nol secret/retry/cleartext (Task 5), coordinator tahan rotasi/process-death + throttle 10.000 + migrasi teruji + usage null (Task 5 + suite existing), CI + Koin verify + bukti server nyata (Task 5/6).
- **Step scan:** reuse plan pola Task 1–7 Fase 7; tidak ada langkah "implementasikan sisanya" tanpa nama file/fungsi, kecuali pemetaan test pindah modul yang memang per-file saat eksekusi (didaftarkan di Step 1 Task 1).
- **Type consistency:** `RetentionPolicy.plan`, `RetentionPlan`, `orphanCredentialFiles`, `RetentionExecutor.runRetention/wipeAllData`, `RetentionReport`, `RetentionScheduler.enqueue`, `CredentialFileNames.sanitize` dipakai konsisten Task 2–4; nama test mengikuti kelas existing.
- **Review Focus:** keenam baris terpetakan — hilang-test dicegah hitungan baseline (T1), off-by-one cutoff (T2/T3b), secret tersisa (T3c), enqueue ganda KEEP (T4), klaim tanpa bukti (T5), drift docs (T6 Step 1 menjalankan perintah README).
- **Proportion:** plan ini sebanding spec; bagian pecah modul memang berupa daftar langkah mekanis, bukan transkrip kode.
