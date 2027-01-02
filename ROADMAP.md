# ROADMAP — Aplikasi Android Native Klien Orkestra

> Status: **ROADMAP SELESAI — Fase 0–8 selesai 2026-12-29 s.d. 2027-01-01. Fase 8/P7 hardening, retensi & penerimaan v1 di branch `feat/fase8-p7-hardening` (bertumpuk di atas PR #11/#12; gerbang lokal hijau, instrumented AVD 67 test hijau termasuk smoke server nyata chat). Item §7 tetap ditunda dengan pemicunya masing-masing.**
> Tanggal: 2026-12-28 · Audit konsistensi terakhir: 2026-12-29 (lihat §2.5–§2.6) · Fase 0 selesai 2026-12-29 (ADR-0003, termasuk D12 simulator Linux) · Keputusan terkunci: D1, D2, D3, D4 (parser SSE manual, ADR-0004), D5, D6, D9, D10 (CLI-only), D11 (SDK 33), D12 (apksim/droidsim di Linux; di Windows AVD API 33 via `verify.ps1`); tersisa D7 (P4)
> Sinkronisasi server: HEAD repo server `f98b751956a935d0720b3ff3f4184c4d0580f51b` (2026-12-29) — kontrak `docs/01` terverifikasi cocok dengan kode (perubahan sejak `ae3b2648…` murni rename `proctor` → `orkestra`, tanpa perubahan logika); dokumen konteks server yang dibutuhkan sudah disalin ke `docs/architecture/` dan `docs/harness/` di workspace ini sebagai snapshot historis (lihat §2.5–§2.6)
> Sumber analisa: `docs/00-preparation-architecture.md`, `docs/01-api-contract.md`, `docs/02-room-and-state-design.md`, `docs/03-external-project-roadmap.md`, `docs/04-tech-stack.md`, `docs/README.md`
> Prinsip: dokumen ini adalah *rencana kerja bertahap* dan acuan urutan fase. Proyek Gradle/Kotlin Fase 1 sudah ter-bootstrap di repo ini (lihat §4 Fase 1); kode fitur dimulai mengikuti gerbang tiap fase.

---

## 1. Ringkasan Eksekutif

Proyek ini adalah pembangunan **aplikasi Android native Kotlin** sebagai klien penuh server
**orkestra** (AI LLM API Provider, Rust + Candle, kompatibel OpenAI). Proyek dibangun di root
**repository ini (`instrumen/`)** — satu-satunya hal yang "terpisah" adalah server `orkestra`,
yang berada di repository lain dan **tidak diubah** pada roadmap ini. (Audit QA 2026-12-29:
sejumlah dokumen hulu `docs/00–04` masih memakai framing lama "repository Android terpisah/
baru"; koreksinya dicatat sebagai tugas Fase 0 di §2.6 dan §4 Fase 0.)

Keputusan arsitektur yang sudah matang di dokumen persiapan:

- Kotlin + Jetpack Compose + Material 3, navigasi Navigation Compose.
- MVVM + Clean Architecture + UDF (`UiState`/`UiAction`/`UiEffect`), modular
  `app` + `core:*` + `feature:*`, dependensi `presentation → domain ← data`.
- DI **Koin** (bukan Hilt), database lokal **Room** (local-first), jaringan
  **Retrofit + OkHttp + SSE (`okhttp-sse` atau parser manual — keputusan D4)** +
  `kotlinx.serialization`.
- Kredensial hanya di **Android Keystore** (AES-GCM); tidak pernah di Room/log/backup.
- `minSdk 26`, `compileSdk`/`targetSdk` **33** (keputusan D11, keterbatasan resource host);
  semua versi library dipin di `gradle/libs.versions.toml`.

Roadmap dibagi menjadi **Fase 0–7 (P0–P7)**. Setiap fase punya *gerbang selesai (Definition of
Done)*. Fase berikutnya tidak dimulai sebelum gerbang fase sebelumnya hijau di CI — kecuali
pekerjaan yang dinyatakan eksplisit paralel di Fase 6.

---

## 2. Hasil Analisa Mendalam

### 2.1 Yang sudah kuat (jangan diganggu, tinggal dieksekusi)

| Aspek | Bukti di dokumen | Implikasi roadmap |
|---|---|---|
| Kontrak API diturunkan dari kode server aktual | `01` §1–§10: 12 endpoint, error envelope, SSE, kuota, 25 celah kontrak (§8) | Fondasi P1 (test kontrak) sudah punya acuan; risiko salah tafsir endpoint rendah |
| Batasan server dipetakan ke keputusan desain | `00` §3: bind loopback, dua profil (`pinned`/`pinned-embed`), kuota 60 req/mnt, body 256 KiB, timeout 120 s | Tidak ada asumsi "server bisa diakses LAN" — konektivitas dirancang sejak awal (§6 `00`) |
| Skema data lengkap v1 | `02` §3: 12 tabel (`server_profiles` … `completion_runs`), FK, indeks, retensi, migrasi | P2 tinggal implementasi + test, bukan desain ulang |
| Arsitektur streaming terpusat | `00` §5.4 + `02` §5.2: `GenerationCoordinator` application-scoped, throttle Room 150–250 ms, recovery `INTERRUPTED` | Menghindari kelas bug lifecycle paling umum (rotasi/process death saat stream) |
| Keamanan dirancang, bukan ditambahkan belakangan | `00` §8, `02` §7: Keystore+AAD, `allowBackup=false`, `FLAG_SECURE`, redaksi log, release HTTPS-only | Audit keamanan masuk gerbang P7, bukan opsional |
| Traceability fitur↔endpoint↔test | `03` §4–§5: matriks fitur, katalog fixture MockWebServer per kelompok | Setiap fase bisa diverifikasi objektif |

### 2.2 Temuan kritis — perilaku server yang membentuk roadmap

Ini bukan kekurangan dokumen; ini **fakta kontrak** (`01` §8) yang menentukan urutan & fokus
pengujian tiap fase:

1. **Error validasi streaming datang setelah HTTP 200** sebagai `event: error` SSE
   (`01` §6.5). → Parser SSE adalah komponen prioritas tertinggi di P1; UI tidak boleh
   menganggap HTTP 200 = sukses.
2. **`413` dan `408` bukan envelope JSON** (`01` §4). → Error mapper wajib fallback berbasis
   status; diuji eksplisit di P1.
3. **Responses API: `id` baru muncul di event pertama**, dan menutup SSE **tidak** membatalkan
   task server — wajib `POST /v1/responses/{id}/cancel` (`01` §6.8). → Logika Stop Responses
   berbeda dari chat; masuk P6 dengan skenario uji khusus.
4. **Tool calling hanya hidup di streaming** dengan `tool_choice=required`/`function`;
   mode `auto` tidak memancarkan `tool_calls`, respons JSON tidak punya field itu
   (`01` §6.5). → UI tool calling (P5) khusus SSE; ekspektasi pengguna harus dikelola di UI.
5. **`messages` menolak field `tool_calls`** pada pesan assistant (`deny_unknown_fields`).
   → Penyusunan ulang riwayat (`02` §5.4) adalah titik rawan; diverifikasi dengan *body capture*
   MockWebServer di P5.
6. **Setiap request ber-scope memakan kuota request** (60/menit), termasuk `GET /v1/models`
   dan `GET /v1/responses/{id}` (`01` §3). → Cache model di Room, tanpa polling agresif;
   refresh manual/≥5 menit.
7. **`usage` bisa `null`/tidak terkirim** (Responses gagal, streaming tanpa usage, cancel).
   → Aturan keras: jangan tampilkan `0` sebagai usage final (`02` §3.8). **Koreksi QA
   2026-12-29 (M1):** pada respons create langsung dan frame streaming, Responses memang
   memakai `usage: null` bila belum ada; tetapi record Responses yang **tersimpan** selalu
   menyimpan usage — kegagalan/cancel setelah finalisasi tersimpan sebagai `{0,0,0}`, bukan
   `null` (`responses.rs` meng-coerce sebelum `ResponseStore::finish`). Jadi klien **tidak
   boleh** mengandalkan `usage == null` saja: usage semua-nol pada record `failed`/`cancelled`
   juga harus diperlakukan sebagai "tidak tersedia".
8. **Dua proses server terpisah** (chat 3000 / embed 3001, model berbeda). → `ServerProfile`
   menyimpan dua base URL sejak P2/P3; fitur embeddings nonaktif bila URL embed kosong.
9. **Bind loopback-only** → emulator `10.0.2.2`, `adb reverse`, atau tunnel; dilarang
   melonggarkan bind ke `0.0.0.0` (`00` §6). → Prosedur koneksi masuk DoD P3 dan P6–P7.
10. **Store Responses in-memory TTL 1 jam**; restart server menghapusnya (`01` §6.8).
    → Room adalah cermin lokal; status `EXPIRED` lokal setelah 404/TTL.
11. **`max_tokens` di-clamp server, tidak pernah ditolak per-request** (QA 2026-12-29, M2):
    nilai di atas hard cap 512 dipotong (`budget.rs`), bukan 400. Penolakan hanya di level
    konfigurasi server saat startup. → Validasi lokal klien tidak boleh menjanjikan 400 untuk
    `max_tokens` besar; cukup beri hint/clamp lokal yang konsisten dengan perilaku clamp.
12. **Urutan pemeriksaan embeddings:** model id dicek sebelum ketersediaan profil — pada
    profil chat, `model: "pinned-embed"` → 503 `model_unavailable`, tetapi model lain → 404
    (QA 2026-12-29, m2). Dan pada error streaming chat di tengah stream, server tetap dapat
    mengirim chunk `finish_reason` (default `"stop"`) setelah `event: error` (m4) → parser
    wajib menentukan gagal **semata dari `event: error`**, bukan dari `finish_reason`.

### 2.3 Celah, risiko, dan hal yang belum terverifikasi di workspace ini

| # | Temuan | Dampak | Penanganan di roadmap |
|---|---|---|---|
| G1 | **Sebagian teratasi (koreksi QA 2026-12-29):** dokumen konteks utama (`01-design.md`, `00-host-profile.md`, ADR-0002, harness `00–04` + output) sudah disalin ke `docs/architecture/` & `docs/harness/`, tetapi salinan itu adalah **snapshot historis server**: isinya masih memuat path & perintah operasional `/root/rustopia/orkestra` yang memang benar *untuk menjalankan server*, namun tidak resolve di repo ini; dua dokumen server (`02-host-profile-sandbox.md`, ADR-0001) yang dikutip harness belum ikut disalin. Pernyataan lama "tidak ada lagi rujukan path ke direktori server" **terbukti salah** dan dicabut | Klien tidak bergantung pada file server untuk membaca kontrak, tetapi pembaca bisa keliru mengira perintah/path orkestra berlaku di repo ini; salinan bisa basi diam-diam bila server berubah | Fase 0: putuskan nasib salinan (arsipkan sebagai snapshot SHA-saat-itu di luar jalur baca utama, atau lengkapi salinan yang hilang); gerbang *contract sync* memperbarui salinan bila dokumen server berubah (§2.6) |
| G2 | **Terverifikasi ulang 2026-12-29 (QA)**: kode server diperiksa langsung pada HEAD `f98b751…`; diff `crates/` sejak `ae3b2648…` murni rename `proctor` → `orkestra` (28+/28−), tanpa perubahan route/konstanta/DTO/SSE. Item kunci (12 route, DTO, error mapping, konstanta batas) **cocok** dengan `01`/`02`. Dua koreksi material ada pada *ringkasan roadmap lama*, bukan pada `01`: (M1) usage record Responses tersimpan `{0,0,0}` (§2.2 no. 7); (M2) `max_tokens` >512 di-*clamp*, bukan ditolak (§2.6). `docs/01` hanya perlu klarifikasi minor: audience JWT adalah konfigurasi (bukan default hardcoded), urutan 404/503 embeddings | Risiko kontrak basi tertutup *pada HEAD ini*; risiko berulang hanya bila server berubah lagi | Fase 1: gerbang *contract sync* — catat SHA baru + perbarui `docs/01`/`docs/02` dan fixture setiap kali server berubah (`03` §6) |
| G3 | ~~Lingkungan build belum terverifikasi~~ **Teratasi 2026-12-28**: JDK 17.0.21.1, SDK 33, `adb`/emulator/AVD API 33, Git, Rust, WSL2 terverifikasi di host (detail di audit Fase 0). Yang tersisa hanya akses/build server uji (G9) | Risiko terhambat di langkah pertama **hilang**; sisa risiko bergeser ke versi kompatibel-SDK 33 (D11) | Tidak ada tindakan lingkungan; matriks versi (D2) dipilih dalam batas SDK 33 pada Fase 0 |
| G4 | Keputusan bootstrap belum final: pasangan versi AGP↔Kotlin↔Compose Compiler↔KSP↔Room, library Markdown, pilihan `okhttp-sse` vs parser SSE manual, Tink opsional (`04` §1, §5; `00` §10) | Salah pilih = rework di P1/P5 | Fase 0 menetapkan matriks versi + ADR singkat di repo Android; default aman sudah direkomendasikan dokumen |
| G5 | ~~Belum diputuskan~~ **Teratasi 2026-12-29**: `applicationId` dikunci `id.instrumen.android` (D1) — satu-satunya nilai yang diusulkan semua dokumen. Yang masih terbuka hanya `namespace` AGP (tidak disebut di dokumen mana pun; wajib ada di AGP modern) | Sulit diubah setelah rilis | `namespace` ditetapkan di Fase 0/1 bersamaan bootstrap (default: samakan dengan `applicationId`) |
| G6 | Parameter server bersifat konfigurasi (context window default 1024, tapi fixture uji 128 — `01` §6.5, `03` §8.1) | Validasi lokal klien bisa salah bila hardcode | Hint per-profil di `server_profiles` (`02` §3.1); selalu tangani `400 param=prompt` dari server |
| G7 | Estimasi tokenisasi embeddings server berbeda dari tokenizer LLM (`01` §6.7) | Budget lokal hanya estimasi konservatif | P6: tampilkan peringatan + tangani 400 server sebagai jalur normal |
| G8 | `/metrics` publik tanpa auth (`01` §5) | Kebocoran info bila terekspos | Hanya developer mode; tidak default di release (P6/P7) |
| G9 | ~~Belum dibangun/dijalankan~~ **Teratasi 2026-12-29 (QA)**: `bash scripts/qa_e2e.sh` pada HEAD server `f98b751…` lulus **167 PASS / 0 FAIL / 2 deviasi diketahui**, melawan server nyata dua profil (chat `pinned` + embed `pinned-embed`, fixture tiny-random/tiny-bert, termasuk listener TLS) di dalam WSL; `cargo test --workspace --all-targets` juga hijau. Kata `orkestra-admin` sudah termasuk dalam build tersebut. Yang tersisa bukan lagi "server berdiri" melainkan jalur emulator→server (`10.0.2.2`/`adb reverse`) yang memang baru teruji di P3 | Uji end-to-end server-side sudah dapat dieksekusi kapan pun server berubah (regresi terdeteksi oleh `qa_e2e.sh`); sisa risiko bergeser ke konektivitas emulator (P3) | Smoke emulator→server menjadi bukti P3 (bukan lagi prasyarat Fase 0); skenario `03` §8 tetap gerbang P3/P7; `qa_e2e.sh` dijalankan ulang setiap *contract sync* |

### 2.4 Keputusan (terkunci Fase 0 via ADR-0003: D1/D2/D3/D5/D6/D9/D10/D11/D12; terbuka: D4, D7, D8)

| ID | Keputusan | Status & default roadmap | Kapan dikunci | Sumber |
|---|---|---|---|---|
| D1 | Application ID & nama paket | **TERKUNCI 2026-12-29, DIREVISI 2026-12-30 (rename proyek)** — `applicationId = id.instrumen.android` (sebelumnya nama lama; rename penuh dilakukan sebelum remote/rilis pertama sehingga tanpa migrasi — lihat ADR-0003 §3). Tersisa `namespace` AGP: belum disebut dokumen mana pun, ditetapkan saat bootstrap Fase 1 (default: samakan dengan `applicationId`) | Terkunci (namespace: Fase 1) | `00` §10, `03` §1 |
| D2 | Matriks versi (AGP/Kotlin/Gradle/JDK/library; SDK terkunci di D11) | **TERKUNCI (ADR-0003, direvisi Fase 1)**: Gradle 8.2.1, AGP 8.2.2, Kotlin 1.9.20, Compose Compiler 1.5.4, KSP 1.9.20-1.0.14, Room 2.5.2, JDK 17 — generasi yang terkompilasi terhadap SDK 33 (versi semula terbukti mensyaratkan SDK 34 lewat `checkDebugAarMetadata`). Rekomendasi lama "versi stabil terbaru" **ditarik** | Terkunci (Fase 0, revisi Fase 1) | `04` §1, ADR-0003 |
| D3 | Renderer Markdown Compose | **TERKUNCI (ADR-0003)**: v1 tanpa library Markdown/JS/WebView — teks polos + code block monospace; library hanya setelah evaluasi terpisah di P4 | Terkunci (Fase 0) | `04` §2, ADR-0003 |
| D4 | SSE: `okhttp-sse` vs parser manual | **TERKUNCI 2026-12-30 (ADR-0004): parser manual** berbasis byte buffer di `core:network`; `okhttp-sse` tidak dipakai | P1 | `04` §5, ADR-0004 |
| D5 | Tink AEAD vs Keystore langsung | **TERKUNCI (ADR-0003)**: langsung Android Keystore (v1); Tink tidak dipakai | Terkunci (Fase 0) | `04` §4, ADR-0003 |
| D6 | Modul `feature:*` terpisah vs satu modul `:features` awal | **TERKUNCI (ADR-0003)**: target `app`+`core:*`+`feature:*`; boleh `:features` tunggal di P3–P4 dengan batas layer wajib, wajib dipecah sebelum P7 | Terkunci (Fase 0) | `00` §5.2, `03` §2, ADR-0003 |
| D7 | Paging daftar percakapan vs `Flow` list | Terbuka. Default: `Flow` untuk skala kecil; Paging 3 bila riwayat panjang | P4 | `04` §2, §9 |
| D8 | SQLCipher, foreground service, AppAuth/JWT penuh, export data, pinning | **Ditunda** — pemicu tercatat di §7 roadmap ini | P7 | `03` §10 |
| D9 | Hosting/remote & CI repo Android | **TERKUNCI (ADR-0003)**: repo ini sudah ada; target hosting GitHub privat `instrumen`, branch protection `main`; pembuatan remote dieksekusi pada bootstrap Fase 1, gerbang mutu Fase 1 dijalankan via script lokal yang sama dengan CI | Terkunci (Fase 0); eksekusi remote: Fase 1 | `04` §8, ADR-0003 |
| D10 | IDE/tooling pengembangan | **TERKUNCI** — CLI-only tanpa Android Studio (keputusan pengguna, 2026-12-28): VS Code + Android SDK + AVD/emulator yang sudah ada di host; build/test lewat Gradle wrapper & CLI. Deviasi sadar dari `03` §1 yang mensyaratkan Studio — konsekuensinya Compose Preview tidak dipakai, verifikasi UI lewat emulator | Fase 0 (terkunci) | Keputusan host |
| D11 | Versi SDK Android | **TERKUNCI** — **compileSdk = targetSdk = 33, minSdk = 26** (keputusan pengguna, 2026-12-28, keterbatasan resource host): memakai platform & build-tools 33 yang sudah terpasang; **tidak mengunduh** platform/system-image terbaru. Konsekuensi: pasangan AGP/Kotlin/Compose/Room wajib dipilih yang kompatibel compileSdk 33 (deviasi sadar dari gerbang P0 "API terbaru" di `03`). Catatan D12 (2026-12-29): AVD API 33 tidak lagi menjadi target uji di Linux — target uji adalah simulator apksim/droidsim | Fase 0 (terkunci) | Keputusan host |
| D12 | Simulator di Linux (build host = WSL2) | **TERKUNCI 2026-12-29** — di Linux **tidak memakai AVD/emulator**; APK & instrumented test dijalankan dengan **apksim/droidsim** (satu proses di atas framework Android, headless, tanpa KVM/VM): apksim aglose via image Docker `ghcr.io/aglose/apksim:<versi terpin>` (`instrument.py` atas APK aplikasi+androidTest) atau tarball rilisnya, atau droidsim Google via Android CLI (`ANDROID_CLI_APKSIM=1 android apksim`). Keduanya belum terinstal di host — instalasi/pin versi adalah tugas bootstrap Fase 1. AVD Windows/physical device hanya fallback untuk kasus di luar batas simulator (perilaku versi lama, Play Services, multi-proses, timing perangkat nyata). Di Linux app sehost dengan server sehingga profil memakai `127.0.0.1` langsung (tanpa `10.0.2.2`). **Penegasan Fase 1 (host Windows): D12 hanya untuk Linux — di Windows apksim dilarang, target uji adalah AVD API 33/perangkat fisik via `scripts/verify.ps1`** | Terkunci (Fase 0, penegasan Windows Fase 1); instalasi: Fase 1 | ADR-0003 §7, keputusan pengguna 2026-12-29 |

### 2.5 Hasil audit konsistensi — 2026-12-28

Diperiksa menyilang: `docs/00–04` + `docs/README.md` ↔ `ROADMAP.md` ↔ `opencode.jsonc` ↔ kondisi host ter-audit.

**Konsisten (terverifikasi cocok):**

- Angka kontrak sama di semua dokumen: kuota 60 req/mnt · 2.000 token/mnt · 50.000 token/hari,
  body 256 KiB, timeout 120 s, keep-alive SSE 10 s, TTL Responses 3600 s (`00` §3 ↔ `01` §3/§6).
- Katalog 12 endpoint (`01` §5) ↔ matriks fitur (`00` §7) ↔ traceability roadmap §5 ↔ fixture (`03` §5).
- 12 tabel Room (`02` §3) ↔ fase P2 roadmap; fase P0–P7 roadmap ↔ `03` §3 (nama & isi).
- `opencode.jsonc` memakai key V2 `plugins` + spec superpowers git — cocok OpenCode host v2.6.7
  dan instruksi resmi superpowers untuk V2.

**Deviasi upstream yang disengaja (isi teknis `docs/` tidak diubah; hanya path rujukan lokal yang disesuaikan):**

| Deviasi | Bunyi upstream | Keputusan roadmap |
|---|---|---|
| D10: tanpa Android Studio | `03` §1 mensyaratkan "Android Studio stabil terkini" | CLI-only VS Code (host memang tanpa Studio) |
| D11: SDK 33 | `00` §10, `03` §1, `04` §1: compile/target "stabil terbaru"; gerbang uji "API terbaru" (`03` P0 & kriteria 15; `04` §7) | compile/target = 33; uji lokal di AVD API 33; minSdk 26 tidak teruji di emulator 26 secara lokal |

**Referensi internal — tereselesaikan sebagian 2026-12-28, dikoreksi QA 2026-12-29:** path
lama `docs/android/…` di `00`/`03`/`README` diganti path lokal workspace ini (`docs/00…04`),
tautan ADR di `README` menunjuk `docs/architecture/adr/0002…` yang sudah disalin, dan rujukan
`docs/architecture/…` + `docs/harness/…` kini terpenuhi oleh salinan lokal. Namun salinan
`docs/harness/` + `docs/architecture/` adalah snapshot operasional server yang *memang* masih
menunjuk `/root/rustopia/orkestra` (path itu benar untuk menjalankan server, tidak resolve di
repo ini) — klaim §2.5 lama "tidak ada lagi rujukan path ke direktori server" **dicabut**
(lihat G1/§2.6).

**Sinkronisasi server — 2026-12-28 (SHA `ae3b2648…`):** yang diambil hanya
item penting klien (endpoint, DTO/entitas, error, batas) dari `router.rs`, `handlers/*`,
`domain/{chat,usage,model,error}.rs`, `config/model.rs`, `middleware.rs`, `sse.rs`,
`application/{admission,response_store,chat_service}.rs`, dan ADR-0002. Hasil:

- **12 route persis** (`crates/http/src/router.rs:100-121`): healthz, readyz, metrics,
  chat/completions, completions, embeddings, models, models/{id}, responses,
  responses/{id}, responses/{id}/cancel, oauth-protected-resource. Scope: chat route =
  `inference:chat`, models/embed = `models:read` (baris 97–99).
- **DTO cocok**: `ChatMessage` (deny_unknown_fields; hanya role/content/tool_call_id),
  `ChatRequestWire` (default temperature/top_p 1.0, max_tokens 256 + alias
  `max_completion_tokens`, stream_options.include_usage), `CompletionRequest` (+`echo`),
  `EmbeddingsRequest` (model wajib `pinned-embed` selain itu 404), `ResponsesRequest`
  (store default true), `Usage{prompt,completion,total}`, `FinishReason`
  stop/length/tool_calls/cancelled.
- **Entitas server ↔ Room**: `ResponseRecord` (id, tenant_id, status, model, output_text,
  usage, created_at, expires_at) ↔ `response_records` di `02` §3.10; `ModelDescriptor`
  internal punya context_window tetapi HTTP `/v1/models` hanya mengekspos
  id/object/created=0/owned_by — sesuai `01` §6.4.
- **Error mapping persis** (`crates/http/src/error.rs`): invalid_value/401/403/404/429/
  engine_overloaded(Retry-After 5)/model_unavailable/500 + format `x-request-id` "-" bila kosong.
- **Konstanta cocok**: body 262_144, timeout 120 s, keep-alive SSE 10 s, TTL store 3600 s,
  kuota 60 / 2_000 / 50_000, context_window 1024, max_tokens 256 & hard cap 512
  (per-request di-*clamp*, bukan ditolak — koreksi M2 di §2.6), tools ≤16 &
  parameters ≤65_536 byte, bind wajib loopback.
- **Kesimpulan: tidak ditemukan perbedaan material** antara kode server pada SHA ini dan
  `docs/01`/`docs/02` pada item-item di atas — dokumen kontrak tetap berlaku tanpa perubahan.
  ADR-0002 (Diterima) menguatkan keputusan yang sama (repo terpisah, modular, Koin, Room,
  Keystore, dua base URL, `GenerationCoordinator`).

**Tindak lanjut:** `"instructions": ["ROADMAP.md"]` **sudah diterapkan** ke `opencode.jsonc`
(2026-12-28) agar agent sesi berikutnya otomatis membaca roadmap + keputusan D10/D11 tanpa
harus menemukan sendiri. Terkait G1: lihat koreksi di atas dan §2.6 — salinan ada, tetapi
berstatus snapshot historis server, bukan sumber kebenaran operasional repo ini.

### 2.6 Hasil audit QA mendalam — 2026-12-29

Diperiksa menyilang tiga arah: (a) internal `instrumen/` (`ROADMAP` ↔ `docs/00–04` ↔ salinan
`docs/architecture/`+`docs/harness/` ↔ `opencode.jsonc` ↔ `.gitignore`), (b) kontrak klien ↔
kode aktual `orkestra/` pada HEAD `f98b751…` (termasuk `git diff ae3b2648..HEAD -- crates/`),
(c) bukti eksekusi: `cargo test --workspace --all-targets` hijau, `cargo fmt --check` bersih,
dan `scripts/qa_e2e.sh` **167 PASS / 0 FAIL / 2 KNOWN_DEVIATIONS** melawan server nyata dua
profil. Kesimpulan besar: **kontrak teknis `docs/01`/`02` tetap relevan dan dapat dieksekusi
tanpa perubahan material**; yang perlu diperbaiki sebelum pengembangan adalah konsistensi
dokumen pengantar (`docs/00`, `03`, `04`, README) dan status salinan snapshot.

**Temuan material (sudah dikoreksi pada roadmap ini):**

| ID | Temuan | Bukti | Koreksi |
|---|---|---|---|
| M1 | Record Responses tersimpan memakai `usage {0,0,0}` untuk gagal/cancel setelah finalisasi, bukan `null` (respons create langsung & frame stream tetap `null`) | `handlers/responses.rs` coerce `unwrap_or(Usage{0,0,0})` sebelum `ResponseStore::finish` | §2.2 no. 7; aturan klien: nol-semua pada `failed`/`cancelled` = tidak tersedia |
| M2 | `max_tokens` > hard cap 512 di-*clamp*, tidak ditolak 400 per-request | `domain/src/budget.rs` (`min(hard_max)`), uji `u32::MAX` | §2.2 no. 11; §2.5 lama dikoreksi |
| m1 | `"audience": ["orkestra-api"]` di `01` §2.2 hanya contoh; default produksi adalah string kosong (wajib dikonfigurasi untuk mode JWT) | `config JwtSettings::default()`, `auth/jwt.rs` | Klarifikasi minor pada `01` (tugas Fase 0); klien tidak boleh hardcode |
| m2 | Urutan embeddings: cek model id (404) mendahului 503 profil chat | `handlers/embeddings.rs:48-64` | §2.2 no. 12 |
| m3 | Batas byte 65.536 hanya untuk `tools[].parameters`; `response_format` tidak punya batas byte server (hanya body global 256 KiB) | `application/chat_service.rs`, `tokenizer/constraint.rs` | §4 Fase 6: ≤64 KiB adalah kebijakan lokal klien yang lebih ketat, bukan kontrak |
| m4 | Error stream chat dapat diikuti chunk `finish_reason` (default `"stop"`) | `application/chat_service.rs` jalur error vs `tool_failed` | §2.2 no. 12: gagal ditentukan semata oleh `event: error` |

**Defect konsistensi internal `instrumen/` — menjadi tugas eksplisit Fase 0 (§4), bukan
penghalang analisa:**

| # | Defect | Lokasi utama | Perbaikan |
|---|---|---|---|
| Q1 | Framing "buat repository Android baru/terpisah" padahal folder ini adalah repo tersebut | `docs/03` §1 (termasuk tugas "Buat repository Git baru"), `docs/00`, `docs/README`, ADR-0002 salinan | Ganti menjadi "dibangun di root repo ini; server di repo lain" (D9 dipersempit ke hosting/CI) |
| Q2 | D10 belum dipropagasikan: prasyarat "Android Studio stabil terkini" masih jadi gerbang Fase 0 | `docs/03` §1 tabel prasyarat | CLI-only VS Code; Studio bukan prasyarat |
| Q3 | D11 belum dipropagasikan: "SDK stabil terbaru" & gerbang "API terbaru" | `docs/00` §10, `docs/03` §1/P0/kriteria 15, `docs/04` §1/§7 | compile/target 33; gerbang lokal = AVD API 33; matriks versi dibatasi pasangan resmi compileSdk 33 + JDK 17 (D2) |
| Q4 | Rekomendasi versi "terbaru saat bootstrap" (AGP/Kotlin/Compose/Room) tidak kompatibel JDK 17 + SDK 33 | `docs/04` §1, `docs/00` §10, `docs/03` §1 | Pin pasangan kompatibel; JDK 21 tidak terinstal di host |
| Q5 | `.gitignore` belum memuat pola signing (`*.keystore`, `*.jks`, `keystore.properties`, `google-services.json`) yang diwajibkan `03` | `.gitignore` repo ini vs `docs/03` §1 | Tambahkan sebelum bootstrap Fase 1 |
| Q6 | Rujukan seksi salah: kriteria penerimaan disebut §9 (adalah §7) di `03`; timeout generate dirujuk ke `01` §6.4 (adalah §3/§6.5) | `docs/03`, `docs/01:25,141` | Koreksi nomor seksi |
| Q7 | Dua generasi angka QA hidup berdampingan dalam salinan harness: 159 PASS/9 deviasi vs 167 PASS/2 deviasi (yang benar & terverifikasi ulang: **167/2**) | `docs/harness/02-usage-workflow.md`, `qa-e2e-output.txt` vs addendum `03-host-sandbox-trial.md` | Tandai output lama sebagai historis; jangan kutip deviasi #8 sebagai fakta aktif |
| Q8 | Path UNC rusak (segment `rustopia` hilang) dalam salinan snapshot | `docs/architecture/00-host-profile.md`, `docs/harness/02-usage-workflow.md` | Perbaiki bila salinan dipertahankan; tidak memengaruhi kontrak |
| Q9 | Salinan `docs/architecture/`+`docs/harness/` byte-identical dengan repo server dan menduplikasi kontrak dari sudut pandang server; `02-host-profile-sandbox.md` & ADR-0001 yang dikutip harness belum disalin; contoh lama di `01-design.md` salinan (response_format) sudah terlampaui `docs/01` aktual | `docs/architecture/*`, `docs/harness/*` | Keputusan Fase 0: arsipkan sebagai snapshot bertanda SHA (diperbarui hanya saat *contract sync*) atau lengkapi; jalur baca utama klien adalah `docs/00–04` + roadmap ini |

**Terkunci oleh audit ini:** D1 (`id.instrumen.android`), D9 dipersempit (repo ini sudah ada),
G9 ditutup untuk lingkup server-side (167 PASS), D2 dibatasi JDK 17 + compileSdk 33.
**Tetap terbuka (dengan default):** D2 matriks versi persis, D3 Markdown, D4 SSE, D5 Tink,
D6 strategi modul, D7 paging, `namespace` AGP.

---

## 3. Peta Fase & Ketergantungan

```text
Fase 0  Persiapan & keputusan bootstrap        (gerbang keputusan)
   │
Fase 1  P0 Fondasi & gerbang mutu  ── CI hijau sejak hari pertama
   │
Fase 2  P1 Kontrak jaringan & fixture MockWebServer
   │        (paralel: persiapan skema Room P2 bisa mulai setelah DTO domain stabil)
Fase 3  P2 Room, DataStore & Keystore
   │
Fase 4  P3 Connections, Models & vertical slice pertama   ← app berguna nyata pertama
   │
Fase 5  P4 Chat core (riwayat, SSE, Stop, sampling)        ← fitur inti
   │
Fase 6  P5 Structured output & tool calling
   │
Fase 7  P6 Completions, Responses, Embeddings, Diagnostics  (sub-fiturnya boleh paralel)
   │
Fase 8  P7 Hardening, retensi & penerimaan v1               ← rilis lab/v1
```

Aturan sequencing:

- **Serial wajib:** 0 → 1 → 2 → 3 → 4 → 5. Fondasi, kontrak, data, dan koneksi adalah
  prasyarat chat; melompati urutan ini menghilangkan nilai gerbang mutu.
- **Paralel terbatas:** P5 boleh dimulai setelah antarmuka `GenerationCoordinator` + SSE chat
  stabil (tengah P4), karena ia memakai jalur SSE yang sama. Sub-fitur P6 (completions /
  responses / embeddings) independen satu sama lain setelah P4.
- **Tidak ada perubahan server** di fase mana pun. Temuan kontrak baru → perbarui
  `01-api-contract.md` + fixture terlebih dulu, baru kode klien.

Estimasi kasar (1 developer berpengalaman, termasuk test & review; bukan komitmen jadwal):

| Fase | Ukuran relatif | Indikasi |
|---|---|---|
| 0 Persiapan | S | 1–3 hari |
| 1 P0 Fondasi | S–M | 2–4 hari |
| 2 P1 Kontrak & SSE | M–L | 1–2 minggu |
| 3 P2 Data & kredensial | M | 1 minggu |
| 4 P3 Vertical slice | M | 1 minggu |
| 5 P4 Chat core | L | 2–3 minggu |
| 6 P5 Structured output & tools | M | 1 minggu |
| 7 P6 Sub-fitur | M–L (total) | 2–3 minggu |
| 8 P7 Hardening & penerimaan | M | 1 minggu |

---

## 4. Rincian Fase

### Fase 0 — Persiapan, Inventarisasi & Keputusan Bootstrap

**Tujuan:** tidak ada pekerjaan kode sampai lingkungan, dokumen rujukan, dan keputusan
bootstrap tercatat. Mengatasi temuan G1–G9 dan keputusan D1–D11 (D10/D11 sudah terkunci).

**Tugas:**

- [x] Inventarisasi dokumen (G1): ADR-0002, `01-design.md`, `00-host-profile.md`, dan seluruh
      harness (`00–04` + output teks) **sudah disalin ke workspace ini**
      (`docs/architecture/`, `docs/harness/`) sebagai snapshot historis server (koreksi QA
      §2.6/Q9: dua dokumen `02-host-profile-sandbox.md` & ADR-0001 belum disalin; salinan
      masih memuat path operasional server).
- [x] Lokasi repository Android ditetapkan: **repo ini (`instrumen/`)** — proyek dibangun di
      root repo ini, bukan repo baru terpisah (Q1). Tersisa hanya hosting remote + CI (D9).
- [x] Propagasikan keputusan terkunci ke dokumen hulu (Q1–Q4) — **selesai 2026-12-29**: framing "repository
      terpisah/baru" di `docs/00`, `docs/03` (termasuk hapus tugas "Buat repository Git baru"),
      `docs/README` dan ADR-0002 salinan; terapkan D10 (hapus prasyarat Android Studio di
      `03` §1); terapkan D11 (ganti "SDK stabil terbaru/API terbaru" di `00` §10, `03` §1/P0/
      kriteria 15, `04` §1/§7 menjadi SDK 33 + AVD API 33); batasi rekomendasi versi di
      `04` §1 ke pasangan resmi compileSdk 33 + **JDK 17** (JDK 21 tidak terinstal di host).
- [x] Perbaiki defect dokumen kecil (Q5–Q8) — **selesai 2026-12-29**: pola signing di `.gitignore`
      (`*.keystore`, `*.jks`, `keystore.properties`, `google-services.json`); nomor seksi
      `03` (§9→§7 kriteria penerimaan) dan `01` (§6.4→§3/§6.5 untuk timeout); tandai output
      harness generasi 159/9 sebagai historis (yang berlaku 167/2); perbaiki path UNC rusak
      di salinan bila salinan dipertahankan.
- [x] Putuskan nasib salinan `docs/architecture/` + `docs/harness/` (Q9) — **selesai 2026-12-29**: arsipkan sebagai
      snapshot bertanda SHA di luar jalur baca utama (diperbarui hanya saat *contract sync*),
      atau lengkapi salinan yang hilang (`02-host-profile-sandbox.md`, ADR-0001). Jalur baca
      utama klien adalah `docs/00–04` + roadmap ini.
- [x] Periksa lingkungan: JDK 17/21 LTS, Android SDK, AVD/emulator API 33 (per D11),
      `adb`; catat versi aktual (G3). *Selesai 2026-12-28 — lihat §"Hasil audit
      host" di bawah. Android Studio **sengaja tidak dipakai** (keputusan D10): pengembangan
      CLI-only dengan VS Code + SDK + AVD yang sudah terpasang di host. Versi SDK dikunci
      **33** (keputusan D11, keterbatasan resource host) — bukan kekurangan dan tidak ada
      unduhan platform terbaru yang direncanakan.*
- [x] Pastikan akses server uji (G9): **selesai 2026-12-29** — `scripts/qa_e2e.sh` server
      pada HEAD `f98b751…` lulus 167 PASS / 0 FAIL / 2 deviasi diketahui melawan server nyata
      dua profil di WSL (fixture `tiny-random` chat + `tiny-bert` embed, `orkestra-admin`
      termasuk). Sisa hanya smoke emulator→server di P3.
- [x] Kunci D1: `applicationId = id.instrumen.android` (2026-12-29, §2.4).
- [x] Kunci keputusan tersisa D2/D3/D5/D6 + `namespace` — **selesai 2026-12-29 di ADR-0003**
      (`docs/adr/0003-fase0-bootstrap-decisions.md`): matriks versi persis (AGP 8.2.2/Gradle
      8.2.1/Kotlin 1.9.22/Compose Compiler 1.5.10/KSP 1.9.22-1.0.17/Room 2.6.1, JDK 17,
      compileSdk 33), `namespace = id.instrumen.android`, D3 tanpa library Markdown v1, D5
      Keystore langsung, D6 `:features` awal wajib pecah sebelum P7. D9 dikunci sebagai
      target GitHub privat `instrumen`; pembuatan remote + branch protection dieksekusi pada
      bootstrap Fase 1 (bukan pekerjaan dokumen).
- [x] Catat commit SHA server acuan kontrak `01`: `f98b751956a935d0720b3ff3f4184c4d0580f51b`
      (2026-12-29; sebelumnya `ae3b2648…`) — sinkronisasi endpoint/entitas selesai; sejak
      `ae3b2648…` hanya rename `proctor` → `orkestra`, tanpa perbedaan kontrak material (G2, §2.6).

#### Hasil audit host — 2026-12-28 (pencatatan saja, tanpa unduhan/instalasi)

| Komponen | Status | Detail terverifikasi |
|---|---|---|
| OS / Shell | ✅ | Windows 11 (build 26300), PowerShell 5.1, disk C bebas ±112,5 GB |
| JDK | ✅ | Microsoft OpenJDK 17.0.21.1; `javac` 17.0.21.1; `JAVA_HOME` ter-set |
| Android SDK | ✅ | `%LOCALAPPDATA%\Android\Sdk`; `ANDROID_HOME` & `ANDROID_SDK_ROOT` ter-set; PATH berisi platform-tools, emulator, cmdline-tools |
| Platform-tools / `adb` | ✅ | 37.0.3 (`adb` 1.0.41) |
| Emulator | ✅ | 37.3.10; akselerasi WHPX terpasang & usable (hasil `accel-check`: 0); semua lisensi SDK ter-accept |
| AVD | ⚪ Terinstal, **tidak dipakai di Linux (D12)** | `androbalap_api33` — Pixel 4a, API 33 google_apis x86_64, RAM 2 GB; dipertahankan hanya sebagai fallback Windows untuk kasus di luar batas apksim. Target uji Linux = apksim/droidsim (belum terinstal; tugas Fase 1) |
| Git / curl | ✅ | Git 2.56.1.windows.2; curl 8.23.0 |
| Rust / Cargo (server orkestra) | ✅ | cargo & rustc 1.100.1 |
| WSL2 | ✅ | Distro default `archlinux` (WSL 2) sedang Running — lingkungan siap untuk server uji `03` §8.1 |
| re-verifikasi QA 2026-12-29 | ✅ | JDK 17.0.21.1 terkonfirmasi; `platforms/` hanya berisi `android-33`; system-image `android-33/google_apis/x86_64` ada; `emulator -list-avds` = `androbalap_api33` (tidak sedang berjalan, `adb devices` kosong) — tidak ada perubahan lingkungan sejak audit 2026-12-28, dan tidak ada JDK 21 |
| Gradle (global) | ⚪ Tidak terinstal | *Normal* — versi final dipasok Gradle wrapper yang dipin di Fase 1 |
| Kotlin CLI | ⚪ Tidak terinstal | *Normal* — Kotlin datang dari Gradle plugin, bukan CLI global |

**Keputusan tooling (terkunci, 2026-12-28 — D10):** Android Studio **tidak digunakan**.
Pengembangan dilakukan CLI-only di VS Code dengan Android SDK, `adb`, dan AVD/emulator yang
sudah terpasang di host ini; build, test, dan lint dijalankan lewat Gradle wrapper.
Ini deviasi sadar dari prasyarat `docs/03` §1 — konsekuensi yang diterima: tidak ada
Compose Preview (verifikasi UI lewat emulator), dan seluruh gerbang mutu berjalan via CLI/CI.

**Keputusan SDK (terkunci, 2026-12-28 — D11):** **compileSdk = targetSdk = 33**,
`minSdk = 26` tetap. Platform `android-33` dan build-tools 33.0.0/34.0.0 yang sudah ada
di host dipakai apa adanya — tidak ada unduhan platform/system-image terbaru, karena
keterbatasan resource host. Konsekuensi yang diterima dan wajib dijaga di Fase 0/1:
(a) matriks versi AGP/Kotlin/Compose Compiler/KSP/Room harus dipilih dari pasangan yang
resmi mendukung compileSdk 33 (bukan otomatis "terbaru"), dan (b) **keputusan simulator
D12 (2026-12-29) menggantikan target uji AVD**: di Linux, instrumented test dan peluncuran
APK berjalan di **apksim/droidsim** (headless, tanpa VM/KVM); AVD API 33 yang terinstal
di Windows hanya fallback untuk kasus di luar batas simulator. Gerbang P0 "API terbaru"
di `03` dengan demikian digantikan batas D11+D12 ini.

**Catatan bukan-blocker:** `sdkmanager` 22.0 berfungsi tetapi sudah deprecated (Google
menyarankan Android CLI).

**Gerbang selesai (exit gate):** checklist lingkungan hijau; D1/D10/D11 sudah terkunci di
roadmap ini dan keputusan tersisa D2/D6/D9 (+ `namespace`) tertulis sebagai ADR singkat di repo ini;
propagasi D10/D11 ke `docs/00`/`03`/`04` dan perbaikan Q5–Q9 (§2.6) selesai atau tercatat
sebagai ADR dengan pemilik tindak lanjut; daftar dokumen hilang (bila ada) tertulis dengan
pemilik tindak lanjut. *Catatan: ketiadaan Android Studio (D10) dan penggunaan SDK 33
(D11) bukan kekurangan — keduanya keputusan terkunci; "checklist lingkungan hijau"
untuk host ini berarti JDK 17 + SDK 33 berfungsi sebagaimana ter-audit (target uji Linux
adalah apksim/droidsim per D12, bukan AVD).*

### Fase 1 — P0: Fondasi & Gerbang Mutu

*Acuan: `03` §2–§3 (P0), `04` §1–§3, §8.*

**Tujuan:** proyek Gradle modular terbuka dan CI berjalan sejak commit pertama — sebelum
fitur apa pun ditulis.

**Tugas:**

- [x] Bootstrap repo: Kotlin DSL, version catalog (`gradle/libs.versions.toml`, tanpa
      wildcard), Gradle wrapper dipin **8.2.1** (commit `7d0584b` — sebelumnya 9.7.1,
      tidak kompatibel AGP 8.2.2), `.gitignore` (signing, `local.properties`).
- [x] Struktur modul `app` + `core:common/model/network/database/datastore/designsystem`
      + `:features` awal per D6 (dipecah menjadi `feature:*` sebelum P7; batas layer
      `presentation → domain ← data` berlaku sejak domain/data ada mulai P1/P2).
- [x] `MainActivity` Compose kosong + Material 3 theme (designsystem) + Navigation Compose;
      `startKoin` dengan modul dasar; `DispatcherProvider`, `Clock`, `AppResult`/`AppError`
      di `core:common`/`core:model`.
- [x] Konfigurasi `debug`/`release`: R8 + shrink resources (aturan keep serializer/Retrofit),
      signing dari `keystore.properties` di luar Git (release tanpa berkas itu unsigned
      untuk gerbang CI).
- [x] Keamanan build sejak awal: `allowBackup=false` + backup/data-extraction rules,
      `network_security_config.xml` (release cleartext `false`; debug hanya host lokal).
- [x] CI: `assembleDebug`, `assembleRelease`, `testDebugUnitTest`, `lintDebug`, `detekt`,
      `ktlintCheck` pada setiap PR; instrumented terjadwal **di apksim Linux** (D12, bukan
      AVD) — pin versi image `ghcr.io/aglose/apksim` dan jalankan `instrument.py` atas APK
      aplikasi + APK androidTest. *Selesai 2026-12-30 (D9): remote GitHub
      `hendrapaiton/instrumen`, workflow `.github/workflows/ci.yml` (commit `6d9ec70`,
      diperbaiki mode-exec `8cb41d4`) — disederhanakan 2026-12-30 menjadi 2 job
      (Windows + Linux), lalu disesuaikan ke standar industri Android CI di hari yang
      sama: **satu job Linux** menjalankan `verify.sh` penuh termasuk apksim di setiap
      push/PR (image terpin `ghcr.io/aglose/apksim:0.109.0`; jadwal mingguan/manual tetap
      ada), dengan `APKSIM_REQUIRED=1`, timeout 30 menit, concurrency cancel-in-progress
      khusus PR, dan action versi major terkini (`checkout@v7`, `setup-java@v6`,
      `setup-gradle@v6`). Windows tetap gerbang lokal via `verify.ps1` (AVD tidak ke CI).
      Branch protection `main` terpasang
      (wajib PR + required check Linux; repo dibuat publik oleh pemilik agar protection tersedia
      di plan free — target privat D9 berubah menjadi publik).*

**Gerbang selesai:**

- [x] Seluruh gerbang CI hijau *(2026-12-30: run push `52684498954` sukses — Windows gates
      1m50s + Linux gates 3m34s)*; app terinstal dan **terbuka di apksim Linux** (D12) —
      *bukti: run `workflow_dispatch` `52685051026`, job Linux-apksim sukses 1m59s dengan
      image `ghcr.io/aglose/apksim:0.109.0` ter-pull dan `instrument.py` melaporkan
      `1 tests … 1 passed` + `VERIFY OK` di log; bukti Windows sebelumnya: instrumented
      test lulus di **AVD API 33** via `verify.ps1` → `VERIFY OK` (commit `1e7d7ef`).*
- [x] `checkModules`/`verify()` Koin lulus untuk graf dasar (unit test
      `CoreCommonModuleTest` hijau dalam `testDebugUnitTest`).
- [x] Release terverifikasi tidak mengizinkan cleartext; backup rules terpasang
      *(terkonfigurasi di manifest/XML; `assembleRelease` hijau — belum ada test
      runtime khusus)*.

*Bukti Fase 1 di Windows (2026-12-30): checkpoint `e088acb` (tag
`checkpoint-fase1-windows`) → `7d0584b` wrapper 8.2.1 → `65dfdd8` ktlintFormat →
`1e7d7ef` verify.ps1 + emoji2 force di root. Gerbang penuh hijau:
`assembleDebug assembleRelease testDebugUnitTest lintDebug detekt ktlintCheck`
+ `connectedDebugAndroidTest` di `androbalap_api33`.

*Bukti CI (2026-12-30, D9): workflow `6d9ec70` → run pertama `52682781896` gagal hanya
karena mode-exec `gradlew` (100644, exit 126; Windows gates-nya lulus) → `8cb41d4`
set `+x` pada `gradlew`+`scripts/verify.sh` di index git → run push `52684498954`
hijau penuh dan run manual apksim `52685051026` hijau (1 test passed di apksim).
Remote: `https://github.com/hendrapaiton/instrumen` (publik; diubah pemilik dari target
privat D9), branch protection `main` aktif.*

### Fase 2 — P1: Kontrak Jaringan & Fixture (MockWebServer)

*Acuan: `01` (seluruhnya), `03` §3 (P1) & §5, `04` §5.*

**Tujuan:** seluruh permukaan HTTP diimplementasikan sebagai kontrak yang teruji —
tanpa UI. Fase penentu keberhasilan; temuan kritis §2.2 no. 1, 2, 6, 7 diatas ditangani di sini.

**Tugas:**

- [x] DTO `@Serializable` per `01` §10 (hanya subset yang diterima server; `deny_unknown_fields`
      di sisi server berarti field OpenAI ekstra akan ditolak 400). *`ChatMessageDto` sengaja
      tanpa `tool_calls`; serializer kustom untuk `string|array`, `tool_choice`,
      `response_format`, input Responses, dan `FinishReason` fallback `UNKNOWN`.*
- [x] Retrofit API: models, chat, completions, embeddings, responses, health
      (+ placeholder metrics & OAuth metadata). *Converter kotlinx dibuat internal
      (`KotlinxSerializationConverterFactory`) karena artifact resmi belum ada di
      Retrofit 2.9.0 — matriks D2 tidak diubah.*
- [x] `OkHttpClient` dasar + turunan timeout JSON (10 s/130 s/130 s) dan SSE
      (10 s connect / 30 s read / `callTimeout` 0) per `00` §5.6. *Watchdog
      inaktivitas/total aplikasi menyusul di coordinator Fase P4 (ADR-0004).*
- [x] `AuthInterceptor` (header-only Bearer; tanpa credential → gagal lokal),
      `QuotaHeaderInterceptor`, `ErrorMapper` (termasuk fallback non-envelope 408/413),
      `ApiClientFactory` (cache per profil+baseUrl+kredensial; invalidasi saat berganti).
- [x] Parser SSE memenuhi `01` §7: buffer byte mentah → decode setelah baris lengkap,
      CRLF, keep-alive comment, multi-`data:`, `event: error`, `[DONE]`, EOF tanpa `[DONE]`.
      **D4 diputuskan: parser manual** (bukan `okhttp-sse`) berdasarkan hasil uji — ADR-0004.
- [x] Validator JSON Schema strict subset internal (`04` §5) + validasi base URL.
- [x] Fixture kontrak di `core/network/src/test/resources/contract/` per katalog `03` §5
      (models, errors termasuk 413/408, chat SSE termasuk multibyte-split, completions,
      responses, embeddings float/base64, auth, oauth) — **tanpa key nyata** di fixture.

**Gerbang selesai:**

- [x] Setiap endpoint: test sukses + minimal satu test error relevan (400/401/403/404/413/429/500/503).
      *30 test `ContractTest` MockWebServer + unit `ErrorMapperTest`.*
- [x] SSE lulus uji split UTF-8 di **setiap** batas byte tanpa `U+FFFD`, CRLF, keep-alive,
      `event: error` (awal & tengah stream), usage chunk, delta `tool_calls`, EOF tanpa `[DONE]`.
      *`SseParserTest` (split per-byte & per-posisi) + fixture SSE di `ContractTest`,
      termasuk throttle 1 byte/periode di MockWebServer.*
- [x] Test keamanan logging: secret/prompt/body tidak muncul di log; header auth benar;
      key tidak pernah di query; request tanpa credential tidak pernah menembak server.
      *Logging HEADERS teredaksi tanpa BODY; assertion `requestCount` tidak bertambah.*

*Bukti Fase 2 (2026-12-30, branch `feat/fase2-p1-kontrak-jaringan`, PR #1):
`:core:network:testDebugUnitTest` hijau; gerbang penuh lokal
`verify.ps1 -SkipInstrumented` → `VERIFY OK` (assemble debug+release, semua unit test,
lint, detekt, ktlint). Checkpoint awal: tag `checkpoint-sebelum-fase2-p1` pada `0e3f43f`.*

### Fase 3 — P2: Room, DataStore & Keystore

*Acuan: `02` (seluruhnya), `03` §3 (P2), `04` §4.*

**Tujuan:** lapisan data lokal dan penyimpanan kredensial aman, sebelum UI apa pun.

**Tugas:**

- [x] `AppDatabase` v1 (`instrumen.db`, `exportSchema = true`, **tanpa**
      `fallbackToDestructiveMigration`) — 12 tabel, FK, indeks per `02` §3; DAO per `02` §4.
      *Skema ekspor `core/database/schemas/.../1.json` ter-commit.*
- [x] Transaksi kunci: finalisasi pesan + usage + touch percakapan (`MessageFinalizer`,
      satu `withTransaction`); `replaceAll` models; `markInterruptedForStreaming()`
      untuk recovery startup.
- [x] `SettingsDataStore` (non-rahasia) + `SecureKeyMaterial` + `KeystoreCredentialStore` +
      `CredentialProvider` (AES-256-GCM, IV 12 byte acak, AAD `credentialId‖profileId`) per `02` §7.
- [x] Repository dasar: profile, credential metadata, models cache, quota snapshot, usage
      *(DAO di `core:database`; `CredentialRepository` di app mengikat metadata Room +
      secret Keystore, rotasi menonaktifkan `ACTIVE` lama).*
- [x] Modul Koin database/storage/repository.

**Gerbang selesai:**

- [x] Test DAO: cascade delete, unique `(conversation_id, sequence)`,
      `markInterruptedForStreaming`, `replaceAll` transaksional, query retensi.
- [x] Test instrumented Keystore: roundtrip, AAD salah gagal dekripsi, dan **tidak ada
      secret di kolom string mana pun** tabel `credentials` (query pembuktian,
      termasuk raw cursor semua kolom).
- [x] `CredentialProvider` mengembalikan secret teredaksi (`toString() = "***"`);
      menolak credential non-`ACTIVE` *(unit test + instrumented)*.
- [x] Graph Koin produksi ter-resolve di instrumented test (database/storage/provider/
      repository); baseline migrasi v1 terverifikasi `MigrationTestHelper` dari skema ekspor.

*Bukti Fase 3 (2026-12-30, branch `feat/fase3-p2-data-keystore`, PR #4 ter-merge
`f9e98d1`): lokal `verify.ps1` penuh hijau termasuk 14 instrumented test di AVD API 33;
CI: run PR rerun `52731975900` hijau — log apksim `14 tests … 14 passed`,
`apksim tests executed: 14` — dan CI `main` run `52733177403` hijau. Checkpoint awal:
tag `checkpoint-sebelum-fase3-p2`. Test instrumented berada di `app/src/androidTest`
agar berjalan di apksim CI (aturan §6); skema migrasi disalin ke assets test + main
(helper Room 2.5.2 membaca dari assets app target, sinkronkan saat skema berubah).*

### Fase 4 — P3: Connections, Models & Vertical Slice Pertama

*Acuan: `00` §7, `03` §3 (P3).*

**Tujuan:** aplikasi dapat dipakai nyata pertama kali: profil + key + daftar model terhubung
ke **server nyata**, dengan keamanan kredensial penuh.

**Tugas:**

- [x] Layar Connections: profil (dua base URL, auth mode), tambah key (paste → validasi regex
      `^llm_(dev|test|live)_[0-9a-f]{8}\.[A-Za-z0-9]{43}$` → uji `GET /v1/models` → simpan
      Keystore), ganti/hapus key & profil, instruksi `orkestra-admin` (tanpa form admin),
      "Tes koneksi" (`/healthz`, `/readyz`). Layar input key memakai `FLAG_SECURE`.
- [x] Layar Models: cache Room + refresh hemat kuota (manual/≥5 menit), detail, pilih default.
- [x] Navigasi utama (Connections, Chat placeholder, Models, Pengaturan) + state loading/error/empty.
- [x] Use case: `TestConnectionUseCase`, `LoadModelsUseCase` (+ `AddApiKeyUseCase`,
      `DeleteProfileUseCase`); repository profil/kredensial.

**Gerbang selesai:**

- [x] Test VM/UDF: tambah key valid/invalid (200/401/403 MockWebServer), ganti key,
      hapus profil menghapus entri Keystore. *Unit test VM/use-case di `features` +
      integrasi instrumented MockWebServer di `app/androidTest` (stack nyata P1+P2).*
- [x] **Smoke test server nyata**: emulator `10.0.2.2:3000` (dan `adb reverse` untuk perangkat
      fisik) → health/ready/models tampil; key tetap aman setelah app restart; Logcat bersih
      dari secret selama alur tambah/uji key.
      *Dibuktikan 2026-12-31: AVD API 33 + server orkestra fixture tiny di WSL
      (`adb reverse tcp:3000`), `RealServerSmokeInstrumentedTest` lulus — tab Model
      menampilkan `pinned` dari server nyata, chat terkirim dan COMPLETE, riwayat awet
      setelah recreate; `adb logcat` bersih dari key (0 match; kredensial smoke dikirim
      via file di direktori internal aplikasi oleh `run-as`, bukan instrumentation
      arguments yang dicatat ActivityManager). E2E AVD ini juga menemukan & memperbaiki
      dua bug nyata: izin `INTERNET` yang belum dideklarasikan di manifest dan binding
      ViewModel Koin yang belum terdaftar.*

*Bukti Fase 4 (2026-12-30, branch `feat/fase4-p3-connections-models`, PR #6 ter-merge
`03a6264`): lokal detekt/ktlint/unit hijau (tanpa AVD); CI PR run `52746460675` hijau —
log apksim `21 tests … 21 passed`, `apksim tests executed: 21` — dan CI `main` run
`52747187962` hijau. Checkpoint awal: tag `checkpoint-sebelum-fase4-p3` (`d18a0a5`).*

### Fase 5 — P4: Chat Core (Riwayat, JSON, SSE, Stop, Sampling)

*Acuan: `02` §5.1–5.3 & §5.6, `03` §3 (P4). Fitur inti aplikasi.*

**Tugas:**

- [x] Layar Chat: daftar percakapan (**D7 diputuskan: `Flow` list** — default roadmap
      untuk skala kecil; Paging 3 menyusul bila riwayat panjang), buat/arsip/hapus, riwayat
      dari Room, composer, panel sampling per percakapan (temperature, top_p, top_k,
      max_tokens, repetition_penalty, seed, stop), toggle stream & include_usage.
- [x] `GenerationCoordinator` (single application-scoped): satu stream aktif per percakapan;
      persistensi Room throttle 200 ms + flush final. *(Aliran SSE dikoleksi
      berurutan di coordinator; backpressure alami dari kolektor flow.)*
- [x] Kirim JSON (`stream=false`) dan SSE (`stream=true`, default); simpan pesan user +
      placeholder assistant dalam transaksi; finalisasi usage/finish_reason/tool_call
      *(tool call disimpan `RECEIVED`/`INVALID` dari akumulasi delta; UI eksekusi di P5)*.
- [x] Stop: chat/completions → batalkan call OkHttp, simpan parsial, usage `NULL` +
      `usage_partial=1` bila chunk usage belum tiba. **Tanpa auto-retry POST generasi**
      *(terbukti `requestCount == 1` setelah 401/stop pada test integrasi)*.
- [x] Banner rate-limit (countdown `Retry-After` di ViewModel); `usage_events` &
      `quota_snapshots` terisi *(quota dari header via `QuotaRecorder` non-blocking)*.
- [x] Recovery: startup menandai sisa `STREAMING`/`PENDING` → `INTERRUPTED`
      (`finish_reason=UNKNOWN`, `usage_partial=1`), tanpa resume/retry otomatis.

**Gerbang selesai:**

- [x] Test integrasi: urutan snapshot CONNECTING→STREAMING→DONE; teks terakumulasi benar;
      chunk usage `choices: []` diproses; Stop cepat & parsial tersimpan.
      *Instrumented `GenerationCoordinatorInstrumentedTest` (MockWebServer, 8 test).*
- [x] Rotasi/navigasi keluar tidak memutus stream; kembali menampilkan hasil final.
      *Dijamin arsitektur: generasi berjalan di application scope coordinator, VM hanya
      mengamati Room+snapshot; skenario recreate activity ter-cover UI test Compose
      (di AVD — lihat catatan di bawah).*
- [x] Process death → `INTERRUPTED` tanpa request duplikat. *Test recovery + `requestCount`.*
- [x] Validasi lokal menolak sebelum request: input kosong, sampling di luar rentang,
      `stop` >16/>256 byte, estimasi body >256 KiB, prompt melewati hint context window.
      *Unit `ChatValidatorTest` + integrasi coordinator (nol request).*
- [x] Error matrix terpetakan ke UI (400 per-param, 401 tandai INVALID tanpa retry,
      403, 408, 413, 429 countdown, 500 + request-id di AppError, `event: error`, EOF,
      watchdog 130 s). *Mapper P1 + coordinator/VM test (401/429/event).*
- [x] Test UI Compose: kirim → teks streaming terlihat → Stop → status batal; riwayat awet restart.
      *Dibuktikan 2026-12-31 di AVD API 33: seluruh 30 instrumented test lulus termasuk
      `ChatComposeUiTest` penuh (streaming terlihat → Stop → CANCELLED → recreate → riwayat
      tetap). Di apksim CI test ini **ignored** secara terprogram (runner kustom
      `ApksimAwareComposeRunner`): apksim tidak mengimplementasikan
      `InputManager.getInstance()` yang dibutuhkan Espresso.*

*Bukti Fase 5 (2026-12-30, branch `feat/fase5-p4-chat-core`, PR #8 ter-merge
`99448b7`): CI PR hijau — apksim `30 tests: 1 ignored, 29 passed` (UI test ignored);
checkpoint awal tag `checkpoint-sebelum-fase5-p4`. AVD host tetap mati selama fase ini
atas permintaan pemilik; semua instrumented dibuktikan via apksim CI.*

### Fase 6 — P5: Structured Output & Tool Calling

*Acuan: `01` §6.5, `02` §5.4, `03` §3 (P5). Boleh mulai setelah SSE chat stabil di P4.*

**Tugas:**

- [x] Mode output: Text / JSON Object / JSON Schema strict — editor schema + validasi lokal
      lengkap (additionalProperties, required penuh, tanpa root anyOf/oneOf, ≤5.000 node,
      kedalaman ≤10, enum ≤1.000; schema ≤64 KiB sebagai batas **lokal klien** yang lebih
      ketat — server tidak punya batas byte khusus `response_format`, hanya body global
      256 KiB; batas byte 65.536 server hanya untuk `tools[].parameters`) per `01` §6.5.
      *Panel Output di layar Chat; validasi memakai `StrictJsonSchemaValidator` yang sudah
      ada sejak P1 (celahnya diperbaiki: objek `type:"object"` tanpa `properties` kini juga
      diperiksa) + cek struktural `ChatRequestValidator.validateOutputConfig`.*
- [x] Panel Tools: CRUD `tool_definitions` (enabled ≤16), `tool_choice`
      (auto/none/required/function), keterangan perilaku aktual server di UI.
      *Mode tool (`required`/function) memaksa `stream=true` (server tidak memancarkan
      `tool_calls` di non-streaming) dan toggle stream dinonaktifkan di panel Sampling.*
- [x] `ToolCallDeltaBuilder`: akumulasi argumen per index → validasi JSON akhir →
      `RECEIVED`/`INVALID`; kartu tool call (nama, argumen pretty, status).
      *Akumulator P4 dipertahankan dan kini mempersist baris `tool_calls` (`STREAMING`)
      selama stream, divalidasi ulang saat finalisasi; kartu menampilkan nama, argumen
      pretty, chip status, dan editor hasil untuk `RECEIVED`.*
- [x] Eksekusi hanya persetujuan pengguna; hasil dikirim sebagai pesan `role=tool` +
      `tool_call_id`; **riwayat yang dikirim ulang tidak memuat field `tool_calls`**.
      *Tidak ada eksekusi otomatis: pengguna mengetik hasil pada kartu → pesan `role=tool`
      tersimpan transaksional (`tool_calls` → `EXECUTED`, tidak dapat dikirim ulang) →
      generasi lanjutan sebagai request baru yang disengaja.*

**Gerbang selesai:**

- [x] Test: tools >16 / schema >64 KiB ditolak lokal; serialisasi `tool_choice` benar;
      delta argumen terpecah (termasuk multibyte & batas ≤16 byte) tergabung valid;
      argumen invalid + `event: error` → `INVALID` dan tidak dieksekusi.
      *Unit `ChatValidatorTest`/`ValidatorTest` + instrumented
      `GenerationCoordinatorInstrumentedTest` (tool stream valid, multibyte CJK/emoji,
      argumen invalid → `INVALID` dan submit ditolak tanpa request tambahan).*
- [x] Body-capture MockWebServer membuktikan request lanjutan bebas field terlarang.
      *Test `submitToolResultSendsRoleToolWithoutToolCallsField`: body memuat
      `role:"tool"` + `tool_call_id`, tanpa substring `"tool_calls"`; submit kedua untuk
      tool call yang sama ditolak lokal (`param=tool_result`), nol request tambahan.*
- [x] Test UI: editor strict menolak pelanggaran lokal; alur kartu tool → kirim hasil berhasil.
      *`ChatComposeUiTest` tambahan di AVD API 33 (editor strict menolak schema tanpa
      `additionalProperties:false` dengan pesan lokal; kartu tool → isi hasil → kirim →
      pesan tool + respons lanjutan tampil). Di apksim CI tetap di-ignore terprogram.*

*Bukti Fase 6 (2026-12-31, branch `feat/fase6-p5-structured-output-tools`): gerbang lokal
hijau per bagian (assemble debug+release, semua unit test, lint, detekt, ktlint) dan suite
instrumented penuh di AVD API 33: 38 test sukses (1 skipped = smoke server nyata yang butuh
env server). Desain: `docs/superpowers/specs/2026-12-31-fase6-structured-output-tools-design.md`;
rencana: `docs/superpowers/plans/2026-12-31-fase6-structured-output-tools.md`. Merge/PR
menyusul pola fase sebelumnya.*

### Fase 7 — P6: Completions, Responses, Embeddings, Diagnostics

*Acuan: `01` §6.6–6.8, `02` §5.5, `03` §3 (P6). Sub-fitur 7a–7d boleh paralel.*

**7a. Completions playground** — prompt string/array (join `\n`), sampling, SSE tanpa usage,
`echo` ditolak lokal dengan penjelasan; riwayat opt-in `completion_runs`.
*Gate:* test JSON/SSE, penolakan `echo`, tanpa chunk usage di streaming.
**✅ Selesai 2027-01-01** (branch `feat/fase7-p6-playgrounds`): segmen Completions di layar
Playground; unit `PlaygroundValidatorTest` (echo/prompt/sampling) + instrumented
`PlaygroundRepositoryInstrumentedTest` (JSON, SSE tanpa usage yang ditampilkan, riwayat
hanya bila opt-in, echo → nol request).

**7b. Responses playground** — create (JSON/SSE), parser event delta/completed/cancelled/error,
`GET` sinkronisasi manual (hemat kuota), cancel idempoten saat `id` diketahui, cermin Room +
TTL lokal 3600 s, penjelasan `store=false` & hilangnya record saat restart server.
*Gate:* lifecycle create→delta→completed; cancel memanggil endpoint (bukan hanya tutup SSE);
404 → `EXPIRED` lokal; error stream tanpa `[DONE]` dilaporkan gagal; `store=false` tanpa
GET/cancel pasca-selesai.
**✅ Selesai 2027-01-01**: cermin Room `response_records` (status wire + `EXPIRED` lokal,
TTL 3600 s, normalisasi usage M1); Stop memanggil endpoint cancel sebelum menutup SSE;
sync/cancel untuk record `store=false`/EXPIRED ditolak lokal (`param=stored`) tanpa request.
Instrumented membuktikan ketujuh skenario gate + UI test cancel di AVD.

**7c. Embeddings** — hanya bila `embedBaseUrl` terisi; input 1..64, float & base64
(decode little-endian float32, ekuivalen byte-level), dimensi native, cosine lokal,
riwayat opt-in.
*Gate:* float≡base64; mismatch dimensi → 400 terpetakan; cosine benar; menu nonaktif
tanpa URL embed.
**✅ Selesai 2027-01-01**: cosine murni di domain (null untuk vektor nol/beda dimensi/
non-finite); instrumented membuktikan float≡base64 (cosine 1.0 + konten identik),
400 `param=dimensions` terpetakan, penolakan lokal tanpa `embedBaseUrl`, blob riwayat
LE round-trip; segmen Embeddings tidak tampil untuk profil tanpa URL embed.

**7d. Diagnostics (developer mode)** — health/ready + parser `/metrics` sederhana.
*Gate:* parse lulus; tidak tampil default di release.
**✅ Selesai 2027-01-01**: `MetricParser` (label/komentar/baris rusak, maks 500 baris) +
seksi Diagnostics di Pengaturan yang hanya tampil bila toggle developer aktif (default off);
fetch manual tanpa polling.

*Bukti Fase 7 (2027-01-01, branch `feat/fase7-p6-playgrounds`, bertumpuk di atas PR #11
Fase 6): gerbang lokal hijau (assemble debug+release, semua unit test, lint, detekt,
ktlint) dan suite instrumented penuh di AVD API 33: **59 test sukses** (1 skipped = smoke
server nyata). Desain: `docs/superpowers/specs/2027-01-01-fase7-p6-playgrounds-design.md`;
rencana: `docs/superpowers/plans/2027-01-01-fase7-p6-playgrounds.md`.*

### Fase 8 — P7: Hardening, Retensi & Penerimaan v1

*Acuan: `02` §9, `03` §3 (P7), §7 (kriteria penerimaan), §8 (uji server nyata), §9 (risiko).*

**Tugas:**

- [x] WorkManager retensi harian: record Responses kedaluwarsa, usage lama, embedding/
      completion opt-in kadaluarsa, file kredensial yatim. Aksi hapus per data & "hapus semua".
      *`RetentionPolicy` murni di `:core:domain` + `RetentionExecutor` + `RetentionWorker`
      (`KEEP`, 1 hari, tanpa jaringan); hapus-semua-data transaksional (Room + file
      kredensial + reset DataStore) dengan konfirmasi dua langkah. Instrumented
      `RetentionInstrumentedTest` membuktikan batas cutoff persis dan wipe bersih.*
- [x] Pecah modul `feature:*` bila masih satu modul (D6 jatuh tempo di sini).
      *`:features` → `:core:domain` + `:feature:connections/chat/models/settings`
      (nama paket tetap); 47 unit test terpelihara persis + instrumented penuh hijau
      sebagai bukti nol perubahan perilaku.*
- [x] Audit keamanan menyeluruh: R8 serializer, FLAG_SECURE, log bersih, cleartext release
      tertutup, backup rules, review dependensi (lisensi/ukuran/keamanan; tanpa wildcard).
      *`docs/security-audit-v1.md`: setiap klaim dengan bukti yang dapat diulang
      (grep pola secret = nihil, logging HEADERS teredaksi, cleartext release `false`,
      backup rules exclude database/sharedpref/file, versi terpin tanpa wildcard).*
- [x] Dokumentasi repo Android: setup server, `adb reverse`, `orkestra-admin key issue`,
      menjalankan fixture contract test, batasan yang diketahui.
      *`README.md` (perintah-perintahnya diverifikasi dapat dijalankan).*
- [x] Uji penerimaan end-to-end vs server nyata (fixtures tiny) — 12 skenario `03` §8.3
      dicatat sebagai bukti di repo Android.
      *`docs/acceptance-v1.md`: smoke server nyata dijalankan 2027-01-01 dan lulus
      (chat); skenario lain dipetakan jujur ke bukti MockWebServer, dengan deviasi
      fixture (`<unk>`) dan embed-belum-dijalankan dinyatakan terbuka.*

**Gerbang selesai (kriteria penerimaan v1, ringkas `03` §7):**

- [x] Seluruh endpoint relevan terakses; admin CLI tidak ada di UI; profil ganda berfungsi.
- [x] Fixture kontrak + parser SSE (termasuk 413/408 & split UTF-8) hijau; error mapper aman.
- [x] Nol secret di Room/DataStore/log/query/backup; nol auto-retry POST generasi;
      nol cleartext release; nol temuan keamanan kategori tinggi terbuka.
- [x] Coordinator tahan rotasi/navigasi/process-death; stream sintetis 10.000 chunk
      terakumulasi benar (throttle persist 200 ms berlaku di kode; hitungan write
      Room persis **belum** diuji — follow-up v1.1, lihat audit §4); migrasi Room
      teruji; usage null tidak tampil sebagai 0.
- [x] CI hijau penuh + instrumented test lulus di apksim Linux (per D12; AVD hanya fallback bila simulator tidak mendukung kasus ujinya); graph Koin ter-resolve — **bukan** `verify()` graph penuh (koreksi finalisasi 2027-01-02 di bawah);
      bukti uji server nyata **chat** lengkap; embed masih terbuka (bukan "lengkap chat + embed").
      *(Lokal: instrumented AVD 67 test hijau termasuk `KoinGraphInstrumentedTest`
      dan smoke server nyata chat sesi ini; bukti embed server nyata **belum**
      dijalankan — dinyatakan terbuka di `docs/acceptance-v1.md`, bukan diklaim hijau.)*

*Bukti Fase 8 (2027-01-01, branch `feat/fase8-p7-hardening`, bertumpuk di atas PR #12
Fase 7): gerbang lokal hijau (assemble debug+release, semua unit test termasuk
`:core:domain:test`, lint, detekt semua modul, ktlint) dan suite instrumented penuh
di AVD API 33: **67 test hijau** (1 skipped = smoke yang butuh file config;
smoke itu sendiri dijalankan terpisah melawan server nyata dan lulus).
Desain: `docs/superpowers/specs/2027-01-01-fase8-p7-hardening-design.md`;
rencana: `docs/superpowers/plans/2027-01-01-fase8-p7-hardening.md`.*

#### Finalisasi & audit ulang pra-merge — 2027-01-02

Audit kode independen + verifikasi ulang sebelum merge PR #11/#12/#13 menemukan
dan menutup beberapa celah yang lolos dari run hijau sebelumnya:

1. **Gate ktlint ternyata kosong untuk sumber Android.** ktlint-gradle 11.6.1
   tidak mendeteksi `src/main/kotlin` pada modul AGP ≥7 (bug upstream,
   diperbaiki PR #733 setelah rilis ini): seluruh tugas
   `ktlint*SourceSetCheck` modul Android berstatus `NO-SOURCE`/`SKIPPED`;
   hanya script `.kts` dan modul JVM yang benar-benar diperiksa. Workaround
   terpusat ditambahkan di `build.gradle.kts` (mendaftarkan ulang direktori
   Kotlin ke source set AGP). Setelah aktif, ktlint menemukan **294 pelanggaran
   di 31 file** (mayoritas `argument-list-wrapping`, `indent`,
   `no-unused-imports`, `wrapping`, `annotation`, `import-ordering`) yang
   dibereskan `ktlintFormat`; `ktlintCheck` lalu hijau dan tugas source-set
   Android benar-benar tereksekusi.
2. **Tes unit JVM tidak masuk gate.** `verify.ps1`/`verify.sh` hanya memanggil
   `testDebugUnitTest`, sehingga 34 tes di `:core:common`, `:core:domain`,
   `:core:model` (termasuk `RetentionPolicyTest` dan `CoreCommonModuleTest`)
   tidak pernah dieksekusi CI. Kedua script kini menjalankan ketiga tugas
   `:core:*:test` tersebut.
3. **Guard `verify.sh` basi setelah pemecahan modul:** `find core features`
   diperbaiki menjadi `find core feature` sehingga larangan instrumented test
   di luar `app` tetap berlaku untuk keempat modul `feature/*`.
4. **Hardening hapus file yatim retensi:** `CredentialSecretStore` menambah
   `deleteEntryFile(nama)` — penghapusan nama file hasil listing secara langsung
   (tanpa sanitasi ulang yang bisa meleset ke file lain untuk nama asing),
   canonical-path containment check anti-traversal, dan nilai balik keberhasilan
   sehingga `RetentionReport.orphanFilesDeleted` tidak over-count.
5. **Satu fungsi melewati ambang detekt setelah wrapping ktlint:**
   `PlaygroundViewModel.runResponses` (63 baris > batas 60) diekstrak
   `resetResponsesState()` tanpa perubahan perilaku.
6. **Koreksi redaksi:** klaim "Koin `verify()` hijau" diluruskan —
   `CoreCommonModuleTest` memang memakai `checkModules` untuk modul common,
   tetapi `KoinGraphInstrumentedTest` hanya me-resolve 13 binding + 5 ViewModel
   (belum `verify()` graph penuh). Kontradiksi "bukti server nyata lengkap
   (chat + embed)" juga diperbaiki menjadi chat terbukti, embed masih terbuka
   (sesuai `docs/acceptance-v1.md`).

**Bukti verifikasi final pada tree ini (2027-01-02 17:10 WIB):**
`scripts\verify.ps1` exit 0 (`VERIFY OK`, 7m40s untuk tahap instrumented);
**138 tes unit JVM+Android hijau (0 gagal)**; **67 tes instrumented AVD API 33
hijau (0 failure/error, 1 skipped = smoke server nyata yang butuh file config)**
— XML `app/build/outputs/androidTest-results/connected` 17:10:09;
lint `0 error / 23 warning`; `ktlintCheck` dan `detekt` seluruh modul hijau.
Catatan: angka CI GitHub untuk commit finalisasi ini **belum** tersedia sampai
commit di-push; gate Linux (`verify.sh`) kini juga menjalankan ktlint sumber
Android dan tes JVM.

**Follow-up tercatat sebagai issue:**
[#14](https://github.com/hendrapaiton/instrumen/issues/14) isolasi DataStore &
direktori kredensial instrumented test terhadap data produksi/shard apksim;
[#15](https://github.com/hendrapaiton/instrumen/issues/15) race sempit sweep
file yatim vs penyimpanan kredensial baru (grace period / status PENDING).
Perubahan `.vscode/settings.json` adalah preferensi lokal dan **tidak**
di-commit.

---

## 5. Matriks Traceability (Fitur ↔ Fase)

| Fitur | Fase utama | Dokumen acuan |
|---|---|---|
| Fondasi, CI, keamanan build | 1 (P0) | `03` §2–3, `04` §1/§8 |
| Kontrak REST/SSE, error, kuota header | 2 (P1) | `01` §3–§8 |
| Room v1, DataStore, Keystore | 3 (P2) | `02` §3–§4, §7 |
| Connections, profil ganda, Models | 4 (P3) | `00` §7, `03` P3 |
| Chat JSON/SSE, Stop, sampling, riwayat | 5 (P4) | `01` §6.5, `02` §5 |
| Structured output strict | 6 (P5) | `01` §6.5 |
| Tool calling streaming | 6 (P5) | `01` §6.5, `02` §5.4 |
| Completions legacy | 7 (P6a) | `01` §6.6 |
| Responses create/get/cancel | 7 (P6b) | `01` §6.8, `02` §5.5 |
| Embeddings + cosine | 7 (P6c) | `01` §6.7 |
| Diagnostics `/metrics` | 7 (P6d) | `01` §6.3 |
| Retensi, audit, penerimaan | 8 (P7) | `02` §9, `03` §7–§9 |

## 6. Gerbang Mutu yang Berlaku di Semua Fase

- Setiap PR: `assembleDebug`, `testDebugUnitTest`, `lintDebug`, `detekt`, `ktlintCheck`,
  `assembleRelease` (instruksi persis mengikuti konfigurasi repo Android).
- **Setiap fase wajib lolos GitHub Actions sebelum merge:** sesuai standar
  industri Android CI, satu job Linux (`Linux gates + apksim (Gradle)`) adalah
  required status check (strict, `enforce_admins`) pada branch protection
  `main` — job Windows di CI dihapus 2026-12-30 dan gerbang Windows tetap
  berjalan lokal via `scripts/verify.ps1` di host Windows. Tahap apksim wajib di CI
  (`APKSIM_REQUIRED=1` pada job Linux: skip/tanpa Docker/0 test yang tereksekusi
  = gagal). Test instrumented yang Android-specific (Room/Keystore/dst.)
  ditempatkan di `app/src/androidTest` agar benar-benar berjalan di apksim;
  `verify.sh` menolak test instrumented di `src/androidTest` modul lain saat
  mode required.
- Perubahan DTO/endpoint **wajib** fixture + test kontrak; perubahan skema Room **wajib**
  naik versi + migration test (`03` §6).
- Tidak ada PR yang memperkenalkan: secret di log/Room, retry otomatis POST generasi,
  cleartext release, `fallbackToDestructiveMigration` di release, atau DTO dengan field
  yang ditolak server.

## 7. Ditunda Setelah v1 (dengan pemicu)

| Item | Pemicu memulai | Sumber |
|---|---|---|
| OIDC/JWT penuh (AppAuth+PKCE+refresh) | Server mode `jwt`/`both` + IdP uji tersedia | `03` §10 |
| Foreground service stream latar | Kebutuhan lapangan stream panjang di background | `00` §10 |
| SQLCipher | Ancaman root/physical extraction / kepatuhan | `00` §8 |
| Export/impor data | Permintaan pengguna (tanpa secret) | `02` §9.3 |
| QR/deep-link provisioning key | Alur onboarding tim lebih besar | `03` §10 |
| Multi-model / hot-swap | Server mendukung >1 model per profil | `00` §10 |
| Certificate pinning built-in | Deployment produksi host tetap | `03` §10 |

## 8. Risiko Utama (ringkas, lengkap di `03` §9)

| Risiko | Fase paling terdampak | Mitigasi roadmap |
|---|---|---|
| Kontrak server berubah tanpa sinkronisasi | 2, 7 | SHA server dicatat; kontrak+fixture diperbarui bersama; CI contract test |
| SSE ter-buffer / parser memotong UTF-8 | 2, 5 | Uji chunked split di setiap batas byte (`01` §7) |
| Duplikasi generasi/kuota akibat retry | 2, 5 | Kebijakan retry eksplisit + test "POST tidak diulang" |
| Secret bocor (log/backup/crash) | 3, 4, 8 | Keystore, redaksi, `allowBackup=false`, `FLAG_SECURE`, audit P7 |
| Process death saat streaming | 5 | Coordinator + recovery `INTERRUPTED`, tanpa resume |
| Keterbatasan tool calling server (`required`+streaming) | 6 | UI menjelaskan batasan; parser menangani semua bentuk |
| Store Responses hilang (TTL/restart) | 7 | Room cermin lokal; 404 → `EXPIRED` |

---

## 9. Langkah Selanjutnya yang Disarankan

1. **Setujui roadmap ini** (atau koreksi fase/keputusan terbuka D2–D7; D1/D10/D11 sudah terkunci).
2. Jalankan **Fase 0** — propagasikan D10/D11 dan framing repo (Q1–Q4), perbaiki defect
   dokumen Q5–Q8, putuskan nasib salinan snapshot (Q9), kunci matriks versi kompatibel
   compileSdk 33 + JDK 17 (D2) dan `namespace` AGP. Bukti server uji (G9) dan applicationId
   (D1) sudah selesai pada audit QA 2026-12-29 — tidak perlu diulang.
3. Baru setelah Fase 0 hijau, mulai Fase 1 (bootstrap). **Status 2026-12-30: Fase 0,
   Fase 1, dan Fase 2 selesai — gerbang lokal (`scripts/verify.ps1`) dan CI GitHub hijau;
   Fase 2 ter-merge via PR #1 (`b214f80`) dan checkpoint awalnya adalah tag
   `checkpoint-sebelum-fase2-p1`.**
4. **Roadmap selesai.** Fase 8 (P7) — hardening, retensi & penerimaan v1 — ditutup
   2027-01-01 di branch `feat/fase8-p7-hardening` bertumpuk di atas PR #12 (Fase 7)
   dan #11 (Fase 6): gerbang lokal hijau, instrumented AVD 67 test hijau termasuk
   smoke server nyata chat yang lulus pada sesi yang sama. Item §7 (OIDC penuh,
   foreground service, SQLCipher, ekspor data, QR provisioning, multi-model,
   certificate pinning) tetap ditunda — masing-masing dengan pemicu yang tercatat
   di §7, di luar cakupan v1.

*Dokumen ini adalah rencana kerja bertahap sekaligus catatan bukti tiap fase; setiap
gerbang yang hijau dicatat di seksi fasenya dengan commit buktinya.*
