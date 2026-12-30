# 03 — Roadmap Proyek Android di Repository Ini & Kriteria Penerimaan

> Status: **Rencana implementasi untuk repository Android ini (`instrumen/`)** (bukan rencana perubahan di repo server `orkestra`); Fase 0 disinkronkan 2026-12-29 dengan ADR-0003
> Tanggal: 2026-12-28
> Acuan: `00-preparation-architecture.md`, `01-api-contract.md`, `02-room-and-state-design.md`, ADR-0002.

Dokumen ini adalah panduan eksekusi bagi tim yang akan membuat aplikasi Android native Kotlin di **repository ini** (selanjutnya disebut proyek Android). Tidak ada kode Gradle/Kotlin yang ditambahkan ke repo server `orkestra`; server tetap apa adanya.

---

## 1. Lingkup & Prasyarat

**Masuk lingkup:** aplikasi Android native Kotlin untuk seluruh endpoint klien Orkestra — chat JSON/SSE, structured output, tool calling, legacy completions, Responses API create/get/cancel, embeddings (profil embed), models, health/ready, diagnostik `/metrics` (developer mode), serta pengelolaan profil server dan kredensial API key (JWT disiapkan sebagai ekstensi).

**Keluar lingkup (v1):** perubahan server, admin HTTP, login/registrasi lokal, inference di perangkat, sinkronisasi cloud, foreground service untuk stream latar (kecuali kebutuhan lapangan menuntut), OIDC penuh tanpa server mode `jwt`/`both`, dan multi-model server.

**Prasyarat tim/lingkungan:**

| Kebutuhan | Keterangan |
|---|---|
| Tooling pengembangan (D10) | **Tanpa Android Studio** — CLI-only (VS Code + JDK 17 terinstal untuk build Gradle wrapper); verifikasi UI lewat emulator, tanpa Compose Preview. |
| Android SDK (D11) + simulator Linux (D12) | `compileSdk`/`targetSdk` = **33**, `minSdk` 26 — platform API 33 yang sudah terinstal; tidak ada unduhan platform terbaru. Di Linux, APK & instrumented test dijalankan dengan **apksim/droidsim** (headless, tanpa VM/KVM: image Docker `ghcr.io/aglose/apksim:<versi terpin>` via `instrument.py`, tarball rilisnya, atau `android apksim` dari Android CLI) — **bukan AVD/emulator**. AVD Windows hanya fallback untuk kasus di luar batas simulator (perilaku versi lama, Play Services, multi-proses). |
| Git & repository proyek | Repository ini (`instrumen/`, branch `main`) **adalah** repo proyek Android; tidak ada repo baru. Hosting remote + CI dipilih di Fase 0 (D9). `orkestra` hanya sumber dokumen kontrak. |
| Akses ke server Orkestra | Build server di WSL/host (lihat §8) atau instance lab; API key dibuat via `orkestra-admin key issue`. |
| Alat opsional | `adb` (reverse port), `curl`, `python3` untuk smoke test server; tidak wajib untuk CI unit. |

**Konvensi proyek Android:**

- Package/`applicationId` **terkunci `id.instrumen.android`** (D1, 2026-12-29); `namespace` AGP ditetapkan saat bootstrap (default: samakan dengan `applicationId`). `applicationId` tidak boleh diubah setelah rilis tanpa migrasi.
- `minSdk 26`; `compileSdk`/`targetSdk` **33** (terkunci D11); matriks versi persis di ADR-0003 (hanya pasangan resmi compileSdk 33 + JDK 17), semua versi dipin di `gradle/libs.versions.toml` (version catalog), tanpa wildcard/`+`.
- Bahasa kode & identifier: Inggris; teks UI: Indonesia (resource `strings.xml`, siap dilokalkan).
- Kode Kotlin mengikuti konvensi Android modern (coroutines/Flow, immutable state, tanpa `GlobalScope`, tanpa akses jaringan di main thread).

---

## 2. Checklist Bootstrap Repository Android

- [x] Repository Git proyek sudah ada di folder ini (`instrumen/`, branch `main`). Tetapkan hosting remote (GitHub/GitLab) + branch protection untuk `main` (D9) dan buat README berisi cara koneksi ke server loopback (`10.0.2.2`/`adb reverse`) dan cara mendapat API key.
- [ ] Inisialisasi proyek Gradle Kotlin DSL: `settings.gradle.kts`, `build.gradle.kts` root, `gradle/libs.versions.toml`, Gradle wrapper dipin, `.gitignore` (`local.properties`, `*.keystore`, `*.jks`, `keystore.properties`, `google-services.json` bila ada).
- [ ] Modul sesuai `00-preparation-architecture.md` §5.2:
  - `app` (composition root, navigasi, Koin start, `GenerationCoordinator`, tema).
  - `core:common`, `core:model`, `core:network`, `core:database`, `core:datastore`, `core:designsystem`.
  - `feature:connections`, `feature:chat`, `feature:responses`, `feature:completions`, `feature:embeddings`, `feature:models`, `feature:diagnostics`.
  - Catatan: `feature:*` boleh dimulai sebagai package di satu modul `:features` untuk mempercepat P3–P4, tetapi **batas `presentation`/`domain`/`data` wajib** sejak awal dan modul dipecah sebelum P7.
- [ ] Plugin & tooling: ikuti daftar lengkap di `04-tech-stack.md` — Kotlin Android + Compose Compiler, KSP (Room + kotlinx.serialization bila diperlukan), kotlinx.serialization plugin, Koin (`koin-android`, `koin-androidx-compose`), detekt + ktlint (atau spotless), test dependencies (`junit`, `kotlinx-coroutines-test`, `turbine`, `mockwebserver`, `robolectric`/instrumented, `room-testing`, `compose-ui-test-junit4`, `koin-test`, `work-testing`).
- [ ] Konfigurasi `debug`/`release`:
  - `applicationIdSuffix` tidak wajib; `versionCode`/`versionName` dari version catalog.
  - `release`: `isMinifyEnabled = true`, `isShrinkResources = true`, ProGuard/R8 mempertahankan serializer kotlinx.serialization (`@Serializable` + `Json` generated serializers) dan API Retrofit; signing config dari `keystore.properties` di luar Git.
  - `buildConfigField` untuk `BASE_URL` default debug (mis. `http://10.0.2.2:3000`) hanya untuk debug; release tidak menanam URL atau key apa pun yang sensitif.
- [ ] Keamanan build:
  - `android:allowBackup="false"`, `android:fullBackupContent="@xml/backup_rules"`, `android:dataExtractionRules="@xml/data_extraction_rules"` mengecualikan database, DataStore, file kredensial.
  - `network_security_config.xml`: release `cleartextTrafficPermitted="false"`; debug cleartext hanya domain/host lokal yang diizinkan (`10.0.2.2`, `127.0.0.1`, `localhost`; tambahkan host lab secara eksplisit). Jangan `usesCleartextTraffic="true"` di manifest release.
  - Layar input kredensial memakai `FLAG_SECURE`; screenshot/recent-apps merah untuk layar tersebut.
- [ ] CI awal (GitHub Actions/GitLab CI): jalankan `assembleDebug`, `testDebugUnitTest`, `lintDebug`, `detekt`, `ktlintCheck`, dan `assembleRelease` (tanpa signing produksi) pada setiap PR. Instrumented test dijadwalkan di emulator/managed device.
- [ ] Dokumentasi arsitektur singkat di repo ini: struktur modul, aturan dependensi, cara menambah endpoint/fixture, dan tautan ke dokumen `orkestra` sebagai sumber kontrak (commit SHA `orkestra` dicatat saat sinkronisasi fixture).

---

## 3. Fase Implementasi

Setiap fase selesai hanya jika **semua kriteria selesai (DoD)** terpenuhi dan test terkait lulus di CI. Urutan ini memungkinkan vertical slice lebih awal (koneksi → chat) tanpa menunda lapisan kontrak.

### Fase P0 — Fondasi & Gerbang Mutu

**Aktivitas:** selesaikan checklist §2; buat splash/empty `MainActivity` dengan Compose + Material 3 + Navigation Compose; pasang `startKoin` dengan modul kosong; siapkan `DispatcherProvider`, `Clock`, `AppResult`/`AppError` di `core:common`/`core:model`; siapkan theme `core:designsystem`.

**DoD:**
- `assembleDebug`, `assembleRelease`, `testDebugUnitTest`, `lintDebug`, `detekt`, `ktlintCheck` lulus di CI.
- Aplikasi terinstal dan terbuka di apksim Linux (D12; simulator headless, bukan AVD).
- Test unit `checkModules`/`verify()` Koin lulus (modul kosong/graph dasar).
- Konfigurasi backup/network security terverifikasi (release tidak mengizinkan cleartext; file backup rules ada).

### Fase P1 — Kontrak Jaringan & Fixture (MockWebServer)

**Aktivitas:**
- Implementasikan DTO request/response sesuai `01-api-contract.md` §10 di `core:network` (tanpa field OpenAI yang ditolak server). `Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = false }`.
- Retrofit API interface per base URL: `ModelsApi`, `ChatApi`, `CompletionsApi`, `EmbeddingsApi`, `ResponsesApi`, `HealthApi` (placeholder `/metrics`).
- `OkHttpClient` dasar + turunan JSON (timeout 10 s connect / 130 s read / 130 s call) dan SSE (10 s connect / 30 s read / callTimeout 0).
- `AuthInterceptor`, `QuotaHeaderInterceptor`, `ErrorMapper`, `ApiClientFactory` (cache per `(baseUrl, credentialId, authMode)`), parser SSE manual/`okhttp-sse` yang memenuhi `01-api-contract.md` §7.
- Validasi base URL (https/http, tanpa userinfo/fragment, normalisasi slash) dan pembatasan cleartext debug.
- Fixture kontrak di `core/network/src/test/resources/contract/` (lihat §5) dan test `MockWebServer` untuk setiap endpoint sampai perilaku error.

**DoD:**
- Semua endpoint di `01-api-contract.md` §5 punya test sukses + minimal satu test error (401/403/404/400/429/503 sesuai relevansi).
- Header `Authorization: Bearer` terkirim untuk route ber-scope; tidak ada credential di query; tidak ada `X-API-Key` ganda; request tanpa credential gagal lokal tanpa menembak server.
- SSE test lulus untuk: split multibyte UTF-8 di setiap batas byte, `\n\n`/`\r\n\r\n`, keep-alive comment, multi `data:`, `event: error`, `[DONE]`, EOF tanpa `[DONE]`, usage chunk, delta `tool_calls`.
- Test keamanan logging: tidak ada secret/prompt/body di output `HttpLoggingInterceptor` (debug redaction) atau logger aplikasi.
- `detekt`/`ktlint` dan test unit hijau.

### Fase P2 — Room, DataStore & Keystore

**Aktivitas:** implementasikan `AppDatabase` v1 (semua tabel/relasi/indeks `02-room-and-state-design.md` §3–§4), DAO, converter, `exportSchema = true`, `Room.databaseBuilder` tanpa `fallbackToDestructiveMigration`; `SettingsDataStore`; `SecureKeyMaterial` + `KeystoreCredentialStore` + `CredentialProvider`; repository data dasar (profile, credential metadata, models, quota, usage).

**DoD:**
- Test DAO in-memory: cascade delete, unique `(conversation_id, sequence)`, `markInterruptedForStreaming`, `replaceAll` models transaksional, query retensi/usage.
- Test migrasi `MigrationTestHelper` disiapkan (v1 baseline; uji v1→v2 saat perubahan pertama).
- Test instrumented Keystore: roundtrip enkripsi/dekripsi, AAD salah gagal, metadata Room tidak memuat secret; query seluruh kolom string tabel `credentials` tidak pernah berisi secret.
- `CredentialProvider` mengembalikan `Secret` teredaksi (`toString()` tidak membocorkan isi) dan menolak credential tanpa status `ACTIVE`.
- Koin graph lengkap untuk database/datastore/repository lolos `verify()`.

### Fase P3 — Connections, Models & Vertical Slice Pertama

**Aktivitas:**
- Layar Connections: daftar profil, tambah/edit profil (chatBaseUrl, embedBaseUrl opsional, authMode), tambah API key (paste → validasi regex lokal → uji `GET /v1/models` → simpan ke Keystore), ganti key, hapus key/profil, instruksi `orkestra-admin key issue` (tanpa form admin), tombol "Tes koneksi" (`/healthz`, `/readyz`).
- Layar Models: daftar model dari Room + tombol refresh (hemat kuota), detail model, pilih default.
- `ServerProfileRepository`, `CredentialRepository`, `ModelsRepository`, `TestConnectionUseCase`, `LoadModelsUseCase`.
- Navigasi utama (Connections, Chat, Models, Pengaturan) dan state loading/error/empty.

**DoD:**
- Test ViewModel/UDF: onboarding, tambah key valid/invalid (MockWebServer 200/401/403), ganti key, hapus profil menghapus entri Keystore.
- Test base URL validation & penolakan `http` non-lokal di release (unit test varian).
- Smoke test manual emulator → server nyata: `10.0.2.2:3000` debug, health/ready/models tampil; key tersimpan aman setelah app restart.
- Tidak ada secret di Logcat saat alur tambah/uji key (periksa manual + test logger).

### Fase P4 — Chat Core: Riwayat, JSON, SSE, Stop, Sampling

**Aktivitas:**
- Layar Chat: daftar percakapan, buat/hapus/arsip, kirim pesan, riwayat dari Room, panel sampling (temperature, top_p, top_k, max_tokens, repetition_penalty, seed, stop), model default, streaming toggle, include_usage.
- `GenerationCoordinator` application-scoped dengan `StateFlow<GenerationSnapshot>`; `ChatRepository`; `SendChatUseCase`; `StopGenerationUseCase`; throttle persistensi 150–250 ms; recovery startup `markInterruptedForStreaming()`.
- Dukung `stream=false` lewat Retrofit unary dan `stream=true` lewat SSE; simpan pesan user + placeholder assistant dalam transaksi; finalisasi dengan usage/finish_reason; error mapper lengkap.
- Banner rate limit (countdown `Retry-After`), `quota_snapshots`, `usage_events`.

**DoD:**
- Test unit/integrasi:
  - Kirim streaming: urutan snapshot (CONNECTING → STREAMING → DONE), teks akumulasi benar, usage tersimpan hanya bila diterima, chunk usage `choices: []` diproses.
  - Stop chat: koneksi dibatalkan < 1 s (fake SSEServer), status `CANCELLED`, teks parsial tersimpan, token usage `NULL` + `usage_partial=1` bila chunk usage belum tiba, tidak ada retry otomatis.
  - Rotasi/navigasi keluar: stream tetap berjalan di coordinator; kembali ke layar menampilkan hasil final.
  - Process death: baris `STREAMING` menjadi `INTERRUPTED` saat start; tidak ada request baru otomatis.
  - Validasi lokal: input kosong, `temperature` negatif/NaN, `top_p` di luar (0,1], `stop` >16/ >256 byte, body diperkirakan >256 KiB, prompt terlalu panjang → pesan validasi jelas sebelum request.
  - Error: 400 envelope (tampilkan param), 401 (tandai `INVALID`, tanpa retry), 403, 429 + countdown, 413 tanpa JSON, 408 kosong, 500 generik + `x-request-id`, `event: error` di awal/tengah stream, EOF tanpa `[DONE]`, timeout watchdog.
- Test UI Compose: kirim pesan → streaming text terlihat → Stop → status batal; panel sampling menyimpan nilai; riwayat tetap ada setelah app restart.

### Fase P5 — Structured Output & Tool Calling

**Aktivitas:**
- Mode output chat: Text, JSON Object (`response_format: {type: "json_object"}`), JSON Schema strict (editor schema + validasi lokal: `additionalProperties: false` tiap object, semua properti di `required`, root tanpa `anyOf`/`oneOf`, node/properti ≤ 5.000, kedalaman ≤ 10, enum ≤ 1.000; schema per tool ≤ 64 KiB).
- Layar/panel Tools: CRUD `tool_definitions` (enabled ≤ 16), pilih `tool_choice` (`auto`/`none`/`required`/function tertentu), catatan perilaku aktual (`auto` tidak mengeluarkan `tool_calls`; tool calling hanya streaming).
- Parsing SSE `delta.tool_calls` → `ToolCallDeltaBuilder` di klien (akumulasi per `index`), simpan `tool_calls` dengan status `STREAMING` → validasi JSON akhir → `RECEIVED`/`INVALID`.
- UI kartu tool call: nama, argumen pretty JSON, status; tombol "Jalankan"/"Kirim hasil" hanya untuk tool yang diizinkan pengguna; hasil dikirim sebagai pesan `role: "tool"` dengan `tool_call_id`; **jangan** mengirim `tool_calls` pada pesan assistant saat request berikutnya.
- Validasi/parser JSON terstruktur untuk output final (tampilkan error bila output tidak valid, jangan crash).

**DoD:**
- Test mapping request: `response_format` valid/invalid; `tools` >16 ditolak lokal; schema >64 KiB ditolak lokal; `tool_choice` bentuk string/objek terserialisasi benar.
- Test SSE tool: delta argumen terpecah (termasuk UTF-8 multibyte dan batas ≤16 byte) digabung valid; argumen JSON invalid/kosong dengan `event: error` → tool call `INVALID`, tidak dieksekusi; urutan `finish_reason: "tool_calls"` diproses.
- Test riwayat: request lanjutan hanya berisi `role`, `content`, `tool_call_id`; tidak ada field `tool_calls`/`name` (diverifikasi lewat body capture MockWebServer).
- Test UI: editor schema strict menolak pelanggaran lokal; kartu tool call menampilkan argumen & hasil; tombol kirim hasil menambahkan pesan tool dan memanggil server.

### Fase P6 — Completions, Responses & Embeddings

**Aktivitas:**
- **Completions playground:** `POST /v1/completions` (prompt string/array, sampling, streaming SSE `text_completion.chunk` tanpa usage, `echo` nonaktif/ditolak lokal dengan penjelasan); riwayat opt-in `completion_runs`.
- **Responses playground:** `POST /v1/responses` (input string atau array pesan 1..=256, model opsional sama dengan model aktif, stream, store, max_output_tokens, temperature); parser SSE event `response.output_text.delta` / `response.completed` / `response.cancelled` / `event: error`; `GET /v1/responses/{id}` sinkron manual; `POST .../cancel` idempoten; cermin `response_records` + TTL lokal 3600 s; UI menjelaskan `store=false` dan hilangnya record saat server restart.
- **Embeddings:** hanya aktif bila `embedBaseUrl` terisi; input 1..=64 string, `encoding_format` float/base64, `dimensions` native (tidak menawarkan truncation), decode base64 little-endian float32, tampilkan dimensi/norm, cosine similarity lokal, riwayat opt-in `embedding_records`.
- **Diagnostics:** `/healthz`, `/readyz`, `/metrics` (hanya developer mode, parser Prometheus sederhana/teks), info profil, tidak ada data sensitif.

**DoD:**
- Completions: test JSON/SSE termasuk penolakan `echo=true` (lokal dan pemetaan 400 server), `prompt` array join `\n` benar, tanpa chunk usage di streaming.
- Responses: test lifecycle create → delta → completed; cancel saat streaming (dengan id dari delta) memanggil endpoint cancel; cancel idempoten; `404` GET menandai `EXPIRED`; casing/status dipetakan; streaming error tanpa `[DONE]` dilaporkan sebagai kegagalan; test `store=false` (tidak ada GET/cancel setelah selesai; record lokal tetap ada).
- Embeddings: test float vs base64 menghasilkan vektor identik (byte-level float32 LE), dimensi mismatch `400 param=dimensions`, input kosong/>64 ditolak lokal, cosine similarity dihitung benar, quota usage `prompt_tokens` tercatat, profil tanpa `embedBaseUrl` menonaktifkan menu.
- Diagnostics: test parsing output `/metrics` dan penanganan body kosong; `/metrics` tidak tampil di build release secara default.

### Fase P7 — Hardening, Retensi & Penerimaan

**Aktivitas:**
- WorkManager pembersihan retensi (`response_records` kedaluwarsa, `usage_events`, embedding/completion opt-in, credential yatim); aksi hapus riwayat/per data; export/impor opsional (tanpa secret).
- Audit keamanan: R8/ProGuard serializer, `FLAG_SECURE` pada input key, tidak ada log sensitif, tidak ada cleartext release, `allowBackup=false`/rules, dependency review (tanpa wildcard), pengecekan izin aplikasi minimal.
- Dokumentasi repo ini: setup server Orkestra, `adb reverse`, contoh `orkestra-admin key issue`, cara menjalankan fixture contract test, dan batasan yang diketahui (JWT belum penuh, background limit, tool calling khusus streaming, dll.).
- Uji penerimaan end-to-end terhadap server nyata (lihat §7–§8) dan catat bukti di folder `docs/acceptance/` repo ini.

**DoD:**
- Seluruh gerbang Fase P0–P6 tetap hijau; CI release build lulus.
- Seluruh kriteria penerimaan §7 terpenuhi dan didokumentasikan.
- Tidak ada temuan keamanan terbuka kategori tinggi (secret bocor, cleartext release, retry POST generasi, crash parser error/SSE).

---

## 4. Pemetaan Fitur ↔ Endpoint ↔ Test (Traceability)

| Fitur Android | Endpoint utama | Kontrak | Test wajib minimum |
|---|---|---|---|
| Connections/health | `GET /healthz`, `/readyz`, `GET /v1/models` | `01` §6.1–6.4 | Mock 200/503; key test 200/401/403; live smoke |
| Models | `GET /v1/models`, `/v1/models/{id}` | `01` §6.4 | cache refresh transaksional; 404; kuota header tercatat |
| Chat JSON | `POST /v1/chat/completions` (`stream=false`) | `01` §6.5 | shape `chat.completion`, usage, finish_reason, clamp max_tokens |
| Chat SSE | `POST /v1/chat/completions` (`stream=true`) | `01` §6.5, §7 | split UTF-8, keep-alive, usage, event error, DONE/EOF, stop cancel |
| Structured output | field `response_format` | `01` §6.5 | validasi strict lokal + 400 mapping + output final valid |
| Tool calling | field `tools`, `tool_choice`, SSE `tool_calls` | `01` §6.5, §8 | delta args, validasi JSON, `INVALID` tidak dieksekusi, riwayat tanpa `tool_calls` |
| Completions | `POST /v1/completions` | `01` §6.6 | JSON/SSE, `echo` ditolak, array join, tanpa usage SSE |
| Responses | `POST/GET /v1/responses`, `POST .../cancel` | `01` §6.8, §7 | lifecycle, cancel idempoten, event error EOF, 404 expired, store=false |
| Embeddings | `POST /v1/embeddings` | `01` §6.7 | float/base64 ekuivalen, dimensi, batch 1..64, opt-in history |
| Auth client | header `Authorization` | `01` §2, §4 | semua matriks 401/403/429; tidak ada key di query/log |
| Kuota & usage | header `X-RateLimit-*`, `Retry-After` | `01` §3 | countdown 429, snapshot per key, usage null vs 0 |
| Diagnostics | `GET /metrics` | `01` §6.3 | parse teks, hanya developer mode |
| OAuth metadata | `GET /.well-known/oauth-protected-resource` | `01` §2.2 | 200/404; `resource` tidak dipakai sebagai base URL |

---

## 5. Strategi Fixture & MockWebServer

Fixture disimpan di repo ini (`core/network/src/test/resources/contract/`) dan **disinkronkan dari kontrak `01-api-contract.md`**; setiap perubahan kode server yang memengaruhi API wajib memperbarui `01-api-contract.md` lalu fixture/test Android.

| Kelompok fixture | Isi minimum |
|---|---|
| `models/` | `list_200.json` (profil chat & embed), `model_pinned_200.json`, `not_found_404.json` |
| `errors/` | Envelope 400 (`param=body`, `max_tokens`/`prompt`/`response_format`/`dimensions`/`echo`), 401 `invalid_api_key`, 403 `insufficient_scope`, 404 `not_found`, 429 `rate_limit_exceeded` + header `Retry-After`/`X-RateLimit-*`, 500 `internal_error`, 503 `engine_overloaded`/`model_unavailable`; `body_limit_413.txt` (non-JSON), `timeout_408.txt` (kosong) |
| `chat/` | `complete_200.json` dengan usage; `stream_usage.sse` (role/content/finish/usage/DONE); `stream_no_usage.sse`; `stream_tool_calls.sse` (delta argumen terpecah, finish `tool_calls`, usage, DONE); `stream_error_mid.sse` (`event: error` lalu frame lain/DONE); `stream_error_prepare.sse` (`event: error` + DONE); `stream_eof_no_done.sse`; `stream_multibyte.sse` (token per byte emoji/CJK); `stream_crlf_keepalive.sse` (CRLF + komentar `:`); `stream_slow.sse` (untuk uji cancel/watchdog) |
| `completions/` | `complete_200.json`, `stream.sse` (`text_completion.chunk`, tanpa usage, DONE), error validasi SSE |
| `responses/` | `create_200.json` (completed), `get_completed_200.json`, `get_cancelled_200.json`, `status_failed_200.json`, `stream_delta_completed.sse`, `stream_cancelled.sse`, `stream_error_no_done.sse`; fake cancel server idempoten |
| `embeddings/` | `float_200.json` (vektor diketahui), `base64_200.json` (base64 dari float32 little-endian vektor yang sama), `dimensions_400.json` (vektor native dimensi diketahui, mis. 16 pada fixture) |
| `auth/` | respons untuk credential hilang (tidak ada request terkirim), key malformed, prefix miss/salah, expired/revoked (semua 401 seragam) |
| `oauth/` | `protected_resource_200.json` (mode jwt/both), `404` kosong (mode api_key) |

Aturan fixture:
- Gunakan `id`/`created`/`model`/nilai token tetap agar snapshot stabil; jangan pernah menaruh key nyata di fixture (gunakan placeholder yang jelas, mis. `llm_test_a1b2c3d4.FAKE...` atau header yang diganti interceptor test).
- Uji SSE dengan **MockWebServer chunked body** yang memecah buffer pada posisi byte sewenang-wenang (termasuk di tengah byte UTF-8 dan di tengah `\r\n`), bukan hanya satu `chunk()` utuh.
- Sertakan test "body capture" untuk request sensitif: pastikan body JSON tidak memuat field terlarang (`logprobs`, `n`, `tool_calls` pada message) dan header tidak memuat key di URL/query.
- `MockWebServer` juga dipakai untuk memeriksa header kuota dan `Retry-After`; simulasi `429` dengan `Retry-After: 3` lalu pastikan countdown/backoff tidak memanggil ulang POST.

---

## 6. Gerbang Mutu & CI

| Gerbang | Perintah (contoh Gradle) | Frekuensi |
|---|---|---|
| Build debug | `./gradlew assembleDebug` | Setiap PR |
| Unit test JVM | `./gradlew testDebugUnitTest` | Setiap PR |
| Lint Android | `./gradlew lintDebug` | Setiap PR |
| Detekt/ktlint | `./gradlew detekt ktlintCheck` (atau setara) | Setiap PR |
| Build release (R8) | `./gradlew assembleRelease` dengan signing dummy/CI | Setiap PR atau nightly |
| Instrumented test | `./gradlew connectedDebugAndroidTest` di emulator/managed device | Nightly/manual sebelum rilis |
| Dependency review | Gradle dependency locking/verification, review pembaruan library, tanpa wildcard | Setiap PR dependensi |
| Contract sync | Daftar endpoint di test vs `01-api-contract.md`; catat commit SHA `orkestra` di repo ini | Saat server berubah |

Rekomendasi review PR: perubahan DTO/endpoint wajib disertai fixture + test kontrak; perubahan skema Room wajib disertai kenaikan versi + migration test.

---

## 7. Kriteria Penerimaan (Definition of Done Proyek Eksternal)

Aplikasi dinyatakan siap untuk uji lab/v1 jika semua kriteria berikut terverifikasi (dengan bukti log/test di repo ini):

**A. Kelengkapan fungsi**
1. Semua endpoint di `01-api-contract.md` §5 yang relevan dapat diakses dari aplikasi: health/ready, models list/detail, chat JSON & SSE, structured output, tool calling streaming, completions JSON & SSE, responses create/get/cancel (JSON & SSE), embeddings float/base64, diagnostics metrics (developer mode), metadata OAuth (mode JWT).
2. Admin key/model tidak tersedia di UI; layar Connections memberi instruksi `orkestra-admin` yang benar.
3. Profil chat dan embed dapat dikonfigurasi terpisah (dua base URL) dan fitur embeddings nonaktif bila `embedBaseUrl` kosong.

**B. Kontrak & error**
4. Seluruh fixture kontrak MockWebServer lulus, termasuk semua status error dan body non-envelope (`413`, `408`).
5. Parser SSE lulus uji split UTF-8 multibyte di setiap batas byte tanpa `U+FFFD`, CRLF, keep-alive, `event: error`, `[DONE]`, EOF tanpa `[DONE]`, usage chunk, delta `tool_calls`.
6. Error mapper tidak pernah menampilkan stack trace/path internal; `500` menampilkan pesan generik + `x-request-id`; `401` seragam dan tidak di-retry; `429` menghormati `Retry-After`.

**C. Keamanan & privasi**
7. API key/JWT token tidak ada di Room, DataStore plaintext, logcat, crash report, URL query, `SavedStateHandle`, atau backup; hanya ciphertext Keystore + metadata prefix.
8. Build release tidak mengizinkan cleartext; verifikasi sertifikat TLS tidak dinonaktifkan; `allowBackup=false`/rules terpasang; layar input key memakai `FLAG_SECURE`.
9. Tidak ada auto-retry POST generasi; `POST /v1/responses/{id}/cancel` idempoten boleh retry terbatas; GET retry terbatas dengan backoff.
10. Menghapus profil/key menghapus entri Keystore terkait; aksi "hapus semua data" menghapus Room + Keystore + DataStore sesuai konfirmasi.

**D. State & data**
11. Streaming dimiliki `GenerationCoordinator`; rotasi/navigasi tidak memutus stream; Stop membatalkan call (chat/completions) atau memanggil endpoint cancel (responses bila ID diketahui) dan menyimpan parsial; process death menandai `INTERRUPTED` tanpa auto-resume.
12. Throttle persistensi Room 150–250 ms; stream sintetis 10.000 chunk tidak memicu update DB per token dan tetap menyelesaikan teks akhir dengan benar.
13. Skema Room v1 sesuai `02-room-and-state-design.md`, `exportSchema=true`, migration test tersedia, tidak ada `fallbackToDestructiveMigration` di release.
14. `usage` null/tidak tersedia tidak ditampilkan sebagai `0`; dashboard usage lokal memberi label estimasi; kuota server tidak diasumsikan persisten.

**E. Kualitas & operasional**
15. CI hijau: `assembleDebug`, `testDebugUnitTest`, `lintDebug`, `detekt`, `ktlintCheck`, `assembleRelease`; instrumented test lulus di apksim Linux (D12 — image terpin, `instrument.py` atas APK aplikasi + androidTest; AVD/emulator hanya fallback bila simulator tidak mendukung kasus ujinya).
16. Koin `verify()` lulus; tidak ada service locator di ViewModel/domain; batas dependensi modul dihormati (tidak ada import DTO/entity Room di presentation/domain).
17. Uji end-to-end terhadap server Orkestra nyata (chat + embed) lulus dan buktinya dicatat di repo ini (§8).

---

## 8. Prosedur Uji Integrasi terhadap Server Nyata

Dijalankan di host yang menjalankan server `orkestra` (WSL/Linux) dan emulator/perangkat Android. Gunakan **fixture model tiny** agar cepat dan hemat memori, database/pepper sementara, dan API key dari `orkestra-admin` (jangan memakai secret produksi).

### 8.1 Menyiapkan server uji

```bash
# Di dalam WSL / host Linux, dari root repo orkestra (sesuaikan path build)
cd /root/rustopia/orkestra

# Pepper, DB, dan artefak sementara per sesi uji
# PENTING: APP_AUTH_PEPPER dan APP_DB_URL harus sama untuk orkestra-admin dan server.
export APP_AUTH_PEPPER="android-lab-$(head -c 24 /dev/urandom | base64)"
export APP_DB_URL="sqlite:///tmp/instrumen-test.sqlite"
export APP_MODEL__PATH="tests/fixtures/tiny-random.safetensors"
export APP_MODEL__SHA256="$(sha256sum tests/fixtures/tiny-random.safetensors | cut -d' ' -f1)"
export APP_MODEL__FORMAT=Safetensors
export APP_MODEL__CONTEXT_WINDOW=128
export APP_LIMITS__MAX_MODEL_LEN=128
export APP_LIMITS__HARD_MAX_TOKENS=64
export APP_LIMITS__MAX_TOKENS=16

# Terbitkan API key uji (scopes default inference:chat,models:read)
# Salin output lengkap satu kali; jangan simpan key di repo.
cargo run -p orkestra-admin -- key issue --env test --tenant android-lab --expires-days 1

# Profil chat (port 3000) — jalankan di terminal ini
cargo run -p server -- --profile chat --bind 127.0.0.1:3000

# Terminal terpisah: profil embed (port 3001), env sama + model embed + MAX_MODEL_LEN=64
export APP_AUTH_PEPPER="<pepper yang sama dengan terminal chat>"
export APP_DB_URL="sqlite:///tmp/instrumen-test.sqlite"
export APP_MODEL__PATH="tests/fixtures/embed/tiny-bert.safetensors"
export APP_MODEL__SHA256="$(sha256sum tests/fixtures/embed/tiny-bert.safetensors | cut -d' ' -f1)"
export APP_MODEL__FORMAT=Safetensors
export APP_MODEL__CONTEXT_WINDOW=64
export APP_LIMITS__MAX_MODEL_LEN=64
cargo run -p server -- --profile embed --bind 127.0.0.1:3001
```

Catatan:
- Nama variabel env/CLI di atas mengikuti `docs/harness/02-usage-workflow.md` (`APP_AUTH_PEPPER`, `APP_DB_URL`, `APP_MODEL__*`, `APP_LIMITS__*`, `--profile`, `--bind`). `APP_MODEL__FORMAT=Safetensors` wajib untuk fixture; default server adalah `Gguf`.
- `APP_LIMITS__MAX_MODEL_LEN=64` untuk fixture embed wajib agar input panjang menghasilkan `400`, bukan `500` (deviasi #8 di `docs/harness/02-usage-workflow.md`).
- Smoke test cepat: `curl -sS http://127.0.0.1:3000/healthz`, `/readyz`, `-H "Authorization: Bearer <key>" /v1/models`.

### 8.2 Menghubungkan emulator/perangkat

| Skenario | Langkah |
|---|---|
| Emulator di host yang sama | Arahkan `chatBaseUrl = http://10.0.2.2:3000`, `embedBaseUrl = http://10.0.2.2:3001` (debug build, cleartext diizinkan hanya untuk `10.0.2.2`). |
| Perangkat fisik via USB | Jalankan `adb reverse tcp:3000 tcp:3000` dan `adb reverse tcp:3001 tcp:3001`; gunakan `http://127.0.0.1:3000` dan `:3001`. |
| Server di WSL2/VM | Jalankan `adb`/tunnel di lingkungan yang menjangkau server; sesuaikan port forwarding; jangan mengubah bind server ke `0.0.0.0`. |

### 8.3 Skenario uji end-to-end minimum

| # | Skenario | Bukti yang dicatat |
|---|---|---|
| 1 | Tambah profil + paste key via UI → `GET /v1/models` 200 → model `pinned` tampil | screenshot/log metadata (tanpa key) |
| 2 | Chat streaming sederhana (`max_tokens` kecil) → teks muncul bertahap → selesai `stop` → usage chunk (include_usage) | log status Room: `COMPLETED`, usage tersimpan; tidak ada `U+FFFD` |
| 3 | Chat dengan prompt multibyte (emoji/CJK) streaming | teks akhir identik, tidak ada replacement char |
| 4 | Stop saat streaming → server membatalkan, UI status `CANCELLED`, pesan parsial tersimpan | latensi stop < 1 s; status worker/slot kembali siap (`/readyz`) |
| 5 | Structured output JSON Schema strict valid → output dapat di-parse JSON; schema invalid ditolak lokal; bila dikirim ke server 400 param `response_format` terpetakan | screenshot/error state |
| 6 | Tool calling streaming `tool_choice=required` dengan 1 tool → delta tool_calls terakumulasi valid → kirim hasil tool sebagai pesan `role=tool` → respons lanjutan | body request lanjutan diperiksa tidak memuat `tool_calls` di message |
| 7 | Responses streaming create → id muncul → delta → completed; Responses dengan `store=true` lalu GET; cancel saat streaming lalu GET menunjukkan `cancelled` (atau status konsisten) | record Room sinkron; 404 untuk id acak ditampilkan "tidak ditemukan/kedaluwarsa" |
| 8 | Embeddings profil embed: input batch 2 dengan `float` dan `base64` → vektor identik (toleransi 0), dimensi native 16, cosine similarity dihitung | screenshot hasil + log jumlah token |
| 9 | 401: ganti key dengan key acak/format valid → UI menandai `INVALID`, tidak ada retry; pulihkan key benar | Logcat tanpa isi key |
| 10 | Kuota/rate limit (opsional, bila memungkinkan): kirim request beruntun atau batasi lewat skrip sampai 429 → countdown `Retry-After` muncul dan request POST tidak diulang otomatis | header respons tercatat (tanpa key) |
| 11 | Restart server saat aplikasi membuka Responses lama → GET `404` → record lokal ditandai kedaluwarsa; riwayat chat tetap ada | screenshot status |
| 12 | Process death saat streaming (kill app) → buka lagi → pesan ditandai `INTERRUPTED`, tidak ada request duplikat | log startup recovery |

Bukti uji integrasi disimpan di repo ini (mis. `docs/acceptance/`); dokumen di repo `orkestra` tidak perlu diubah kecuali ada temuan kontrak yang harus dikoreksi di `01-api-contract.md`.

---

## 9. Risiko & Mitigasi Proyek Android

| Risiko | Dampak | Mitigasi |
|---|---|---|
| Kontrak server berubah tanpa sinkronisasi | DTO/parser Android rusak | Catat commit SHA `orkestra` saat sinkronisasi; perbarui `01-api-contract.md` + fixture bersama; CI contract test |
| Server loopback sulit dijangkau perangkat | Aplikasi gagal konek di lab | Dokumentasikan `10.0.2.2`/`adb reverse`/tunnel; layar Connections punya diagnostik health/ready dan pesan jelas; jangan longgarkan bind server |
| SSE di-buffer oleh interceptor/proxy | Streaming terasa macet | Tidak ada interceptor yang membaca body; `okhttp-sse`/streaming langsung; uji dengan MockWebServer chunked dan server nyata |
| Secret bocor lewat log/crash/backup | Kompromi API key | Keystore + redaksi logger + `allowBackup=false` + `FLAG_SECURE` + review dependensi; test query Room yang memastikan tidak ada secret |
| Retry otomatis POST generasi | Duplikasi generasi/kuota | Kebijakan retry eksplisit di interceptor/repository; test memastikan POST tidak diulang pada 429/timeout |
| Tool calling server terbatas (`required`/function + streaming) | Ekspektasi UI tidak sesuai | UI menjelaskan batasan; parser tetap menangani semua bentuk; tidak berjanji perilaku yang tidak ada di server |
| Responses store in-memory TTL 1 jam | Data hilang setelah restart/kedaluwarsa | Riwayat utama di Room; record Responses diberi label remote sementara; GET 404 → `EXPIRED` lokal |
| Persistensi streaming per token | Jank, baterai, DB churn | Throttle 150–250 ms + flush final; uji 10k chunk; state UI via snapshot coordinator |
| Kill proses di background | Stream terputus | Recovery `INTERRUPTED`; dokumentasikan jendela hidup; foreground service opsional fase lanjut |
| Keystore tidak dapat didekripsi setelah restore/perubahan kunci | Credential tidak terbaca | Tangkap kegagalan dekripsi → tandai `INVALID`, minta input ulang; exclude backup; tidak crash |
| Model fixture vs model nyata berbeda (context/batas) | Validasi lokal salah | Default aman + pengaturan advanced per profil; selalu tangani 400 `param=prompt`/`input` dari server |
| Kompleksitas Koin/modul | Build lambat, graph rusak | Modul Koin kecil terfokus; `verify()` di CI; aturan dependensi modul di review |
| Versi library/AGP berubah | Build tidak reproducible | Version catalog dipin, Gradle wrapper, dependency locking/verification, review berkala |

---

## 10. Hal yang Sengaja Ditunda / Tindak Lanjut

| Item | Alasan ditunda | Pemicu untuk memulai |
|---|---|---|
| OIDC/JWT client penuh (AppAuth, PKCE, refresh) | Server default `api_key`; membutuhkan IdP | Server dijalankan mode `jwt`/`both` dan ada IdP uji |
| Foreground service stream latar | Generasi server dibatasi 120 s; v1 cukup saat proses hidup | Kebutuhan lapangan stream panjang di background |
| SQLCipher untuk Room | OS FBE + DB privat sudah memadai untuk v1 | Ancaman root/physical extraction atau permintaan kepatuhan |
| Export/impor data lokal | Bukan kebutuhan inti; menambah risiko privasi | Permintaan pengguna/backup manual |
| QR/deep link provisioning API key | Provisioning key tetap via CLI di operator | Alur onboarding tim yang lebih besar |
| Multi-model / hot-swap | Server hanya satu model pinned per profil | Server mendukung >1 model |
| Streaming tool calling mode `auto` | Server belum memancarkan `tool_calls` pada mode ini | Perubahan perilaku server + pembaruan kontrak |
| Certificate pinning built-in | Deployment belum final; CA sistem + HTTPS sudah wajib | Deployment produksi dengan host tetap |

---

## 11. Referensi

- `docs/00-preparation-architecture.md` — arsitektur, modul, MVVM/UDF, Koin, jaringan, keamanan.
- `docs/01-api-contract.md` — kontrak endpoint, SSE, error, kuota, auth, celah kontrak.
- `docs/02-room-and-state-design.md` — skema Room, DAO, kredensial, retensi, testing data.
- `docs/04-tech-stack.md` — daftar lengkap tech stack & dependency per layer/modul.
- `docs/architecture/adr/0002-android-client-architecture.md` — ringkasan keputusan arsitektur.
- `docs/harness/02-usage-workflow.md`, `docs/harness/04-api-live-test.md` — cara menjalankan server, env/config, laporan uji live.
- `docs/architecture/01-design.md` — desain server dan batasan keamanan.
