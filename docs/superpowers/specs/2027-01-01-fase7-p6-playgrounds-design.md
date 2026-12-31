# Desain Fase 7 (P6): Completions, Responses, Embeddings, Diagnostics

Tanggal: 2027-01-01 · Acuan: `ROADMAP.md` Fase 7, `docs/01` §6.3/§6.6–6.8, `docs/02` §3.10–3.12/§5.5

## Intent

Melengkapi permukaan API server yang belum terekspos di UI: playground legacy
**Completions**, playground **Responses** (create/stream/get/cancel dengan cermin Room),
**Embeddings** (float/base64 + cosine lokal), dan **Diagnostics** (`/metrics` developer
mode). Fondasi P1 sudah menyiapkan DTO, interface Retrofit (`CompletionsApi`,
`EmbeddingsApi`, `ResponsesApi`, `HealthApi.metrics`), stream client
(`completionStream`, `responseStream` — termasuk aturan EOF-tanpa-`[DONE]`), decoder
vektor `EmbeddingVectors`, tabel Room `completion_runs`/`response_records`/
`embedding_records` + DAO, dan toggle `developerMetricsEnabled` di Pengaturan.
Fase ini adalah lapisan playground di atas fondasi itu: tanpa perubahan kontrak,
tanpa perubahan skema Room, tanpa dependensi baru.

## Goals

- 7a Completions: prompt string/array, sampling, SSE tanpa usage, `echo` ditolak lokal,
  riwayat opt-in `completion_runs`.
- 7b Responses: create JSON/SSE, parser event delta/completed/cancelled/error, `GET`
  sinkronisasi manual hemat kuota, cancel idempoten via endpoint saat `id` diketahui,
  cermin Room + TTL lokal 3600 s, penjelasan `store=false` & hilang saat restart server.
- 7c Embeddings: hanya bila `embedBaseUrl` profil terisi; input 1..64; float & base64
  terbukti setara byte-level; dimensi native divalidasi; cosine lokal; riwayat opt-in.
- 7d Diagnostics: health/ready + parser `/metrics` sederhana; hanya tampil bila toggle
  developer aktif (default nonaktif di semua build).
- Gerbang roadmap per sub-fitur hijau (test JSON/SSE, lifecycle Responses, float≡base64,
  parse metrics).

## Non-goals / Anti-goals

- Tidak ada polling otomatis Responses/metrics (kuota request 60/mnt adalah kontrak);
  semua sinkronisasi manual atas tindakan pengguna.
- Tidak ada eksekusi/cancel Responses diam-diam saat app mati; tidak ada resume stream.
- Pemecahan modul `feature:*` dan retensi WorkManager tetap Fase 8 (P7, D6).
- Anti-goal: Stop Responses yang hanya menutup SSE tanpa memanggil endpoint cancel;
  usage `0` ditampilkan sebagai final untuk record gagal/cancel (koreksi QA M1);
  menu Embeddings muncul pada profil tanpa URL embed; `/metrics` tampil default.

## Constraints (kontrak, `docs/01`)

- Completions (`§6.6`): auth `inference:chat`; `prompt` array di-join `"\n"` oleh
  server; `echo=true` → `400 param=echo` (klien menolak lokal); TIDAK ada chunk usage
  pada streaming; tidak ada `tools`/`response_format`/`stream_options`.
- Responses (`§6.8`): auth `inference:chat`; `id` baru muncul di event pertama
  (delta/completed/cancelled); menutup SSE ≠ membatalkan task server — Stop wajib
  `POST /v1/responses/{id}/cancel` begitu id diketahui; error stream datang TANPA
  `[DONE]` (EOF = kegagalan); record server TTL 3600 s, hilang saat restart;
  `GET` 404 untuk id kedaluwarsa/tidak dikenal/`store=false` selesai; cancel idempoten;
  `store=false` record dihapus server setelah selesai tetapi masih bisa di-cancel
  selama streaming.
- Embeddings (`§6.7`): auth `models:read`; hanya profil embed (`503` di profil chat,
  khusus model `pinned-embed`; model lain `404` — urutan cek m2); input 1..64;
  `dimensions` harus sama dengan dimensi native; base64 = float32 little-endian,
  decode wajib terbukti identik byte-level dengan float; vektor server ternormalisasi
  L2 tetapi klien tetap defensif terhadap vektor nol. Estimasi token beda tokenizer —
  budget lokal hanya estimasi, `400 param=input` adalah jalur normal.
- Metrics (`§6.3`): publik tanpa auth; parser cukup menangani baris
  `name{labels} value` + komentar `#`; jangan mengekspos default.
- Setiap request ber-scope memakan kuota (60/mnt) termasuk `GET /v1/responses/{id}` —
  sinkronisasi manual saja.

## Approaches

1. **Satu spec/plan/branch/PR "Playground" (dipilih).** Satu tujuan navigasi baru
   `playground` dengan pemilih segmen Completions/Responses/Embeddings; Diagnostics
   sebagai seksi Pengaturan di balik toggle yang sudah ada. Mengikuti pola Fase 6;
   semua sub-fitur berbagi plumbing profil/kredensial/client yang sama.
2. **PR terpisah per sub-fitur (7a/7b/7c/7d).** Empat siklus branch/review/CI;
   plumbing yang sama ditulis/di-review empat kali. Ditolak demi efisiensi, dengan
   konsekuensi: satu PR besar — dimitigasi dengan urutan task per sub-fitur dan
   gerbang hijau per kelompok task di dalam branch yang sama.
3. **Empat tujuan navigasi baru.** Bottom bar sesak; Embeddings harus dinamis
   hilang per profil — lebih rumit daripada segmen internal. Ditolak.

## Keputusan desain (disetujui pengguna, 2027-01-01)

- **D-P6-1 Satu tujuan "Playground".** Route `playground`, segmen internal
  Completions/Responses/Embeddings. Segmen Embeddings hanya tampil bila profil aktif
  punya `embedBaseUrl` non-blank. Diagnostics bukan tujuan baru: seksi di layar
  Pengaturan, terlihat hanya bila `developerMetricsEnabled == true`.
- **D-P6-2 Urutan eksekusi task:** 7d Diagnostics → 7a Completions → 7c Embeddings →
  7b Responses (dari terkecil ke terkompleks; fondasi bersama dibangun di 7d/7a).
- **D-P6-3 Generasi playground berjalan di scope ViewModel** (bukan
  `GenerationCoordinator` application-scoped): playground adalah alat sekali-jalan;
  rotasi boleh memutus stream yang sedang jalan (hasil parsial tetap disimpan bila
  sudah diterima). Responses adalah pengecualian parsial: Stop memanggil endpoint
  cancel (bila id sudah diketahui) SEBELUM membatalkan koleksi flow.
- **D-P6-4 Satu repository playground** (`PlaygroundRepository` di `features/domain`,
  implementasi `AppPlaygroundRepository` di `app/data`) men-resolution profil aktif +
  kredensial + `ApiClientSet` per panggilan (pola `tokenFor` + `ApiClientFactory`
  yang sama dengan coordinator), plus operasi per sub-fitur. ViewModel tidak tahu
  soal DAO/DTO jaringan.
- **D-P6-5 Riwayat opt-in.** Toggle terpisah `saveCompletionHistory` dan
  `saveEmbeddingHistory` di DataStore (default **off**). Cermin Responses selalu
  disimpan (itu catatan lifecycle-nya sendiri, bukan "riwayat" opsional).
- **D-P6-6 Cosine embeddings** dihitung antar dua vektor terpilih dari hasil batch
  berjalan atau riwayat tersimpan (decode blob LE float32); vektor nol / dimensi beda →
  hasil "tidak terdefinisi" dengan penjelasan, bukan angka palsu.
- **D-P6-7 Metrics fetch manual.** Tombol "Muat metrik" (+ muat ulang manual);
  parser membatasi jumlah baris yang ditampilkan; kegagalan parse per-baris dilewati,
  kegagalan jaringan ditampilkan sebagai error. Health/ready ditampilkan apa adanya
  dari endpoint yang sudah dipakai layar Connections.
- **D-P6-8 Status Responses lokal.** Pemetaan dari wire
  (`in_progress/completed/cancelled/failed`) ke `ResponseRecordStatus`, ditambah
  `EXPIRED` lokal bila: `GET` → 404, atau `now > expiresAt` (3600 s dari
  `server_created_at`, fallback waktu simpan lokal). Usage semua-nol pada record
  `failed`/`cancelled` diperlakukan "tidak tersedia" (koreksi QA M1) — UI tidak
  menampilkan 0 sebagai usage final.

## Rincian implementasi

### Domain (`features`)
- `PlaygroundRepository`: 
  - Completions: `fun completionStream(request): Flow<AppResult<CompletionRunItem>>`-style
    berbasis callback/flow hasil akhir + teks parsial; `suspend fun createCompletion(...)`.
    Implementasi detail (nama method persis) dikunci plan.
  - Responses: `createResponse`, `streamResponse` (mengembalikan flow event typed),
    `syncResponse(id)`, `cancelResponse(id)`, `observeResponses()`.
  - Embeddings: `createEmbeddings(inputs, format, dimensions, saveHistory)`,
    `observeEmbeddingHistory()`, `cosine(a: FloatArray, b: FloatArray): Double?` (murni, di domain).
  - Diagnostics: `suspend fun fetchMetrics(): AppResult<List<MetricLine>>` dengan
    `MetricParser` murni (nama, labelString, nilai) di domain.
- Item UI per sub-fitur (`CompletionRunItem`, `ResponseRecordItem`,
  `EmbeddingRecordItem`, `MetricLine`) memetakan entitas Room.
- Validator lokal memakai `ChatRequestValidator` yang ada (sampling, body size)
  + aturan khusus: `echo` ditolak, input embeddings 1..64 & non-blank, input
  Responses non-blank/max 256 pesan untuk bentuk array bila dipakai.

### Data (`app/data/AppPlaygroundRepository`)
- Resolusi profil/kredensial/client per panggilan mengikuti pola coordinator:
  `CredentialProvider.tokenFor` → `ApiClientFactory.clientFor(baseUrl, credentialId="profile-<id>", authMode, tokenProvider)`.
  Embeddings memakai `embedBaseUrl` + `defaultEmbedModel ?: "pinned-embed"`; kuota
  dicatat oleh callback factory yang sudah ada (`QuotaRecorder`).
- Completions: JSON via `CompletionsApi`, SSE via `completionStream`; finalisasi ke
  `completion_runs` bila opt-in (termasuk ERROR/CANCELLED dengan teks parsial).
  Streaming completions tidak pernah menampilkan usage.
- Responses: buat record lokal `IN_PROGRESS` segera setelah request accepted
  (id dari respons/event pertama; sebelum id diketahui record ditahan di memori VM
  lalu di-upsert begitu id masuk); delta di-throttle 200 ms ke `output_text`;
  event completed/cancelled/error → finalisasi status + usage (normalisasi M1);
  EOF tanpa event terminal (stream client sudah meng-emit `incomplete_stream`) →
  `FAILED`. `syncResponse`: `GET` → upsert; 404 → `EXPIRED`. `cancelResponse`:
  `POST cancel` lalu batalkan job stream. `store=false`: setelah terminal set
  `storedOnServer=false` dan UI menyembunyikan aksi Sync/Cancel.
- Embeddings: decode via `EmbeddingVectors.decode` (sudah ada); validasi dimensi
  seragam dalam satu batch; simpan blob LE bila opt-in (`embedding_records`).
- Diagnostics: `HealthApi.metrics()` (string) → `MetricParser.parse`.

### Presentation (`features/presentation`)
- `PlaygroundScreen` route baru: segmen (Completions/Responses/Embeddings bila
  profil mendukung), satu `PlaygroundViewModel` menangani ketiganya dengan
  `UiState` per segmen (atau ViewModel terpisah per segmen — pilihan plan, default:
  satu VM agar plumbing resolusi profil tidak terduplikasi).
- Completions: editor prompt multi-baris + mode "satu prompt per baris" (join `\n`
  terlihat di pratinjau), sampling ringkas (temperature/top_p/top_k/max_tokens/stop),
  toggle stream, toggle riwayat; hasil + riwayat opt-in.
- Responses: editor input (teks; array pesan ditunda — bentuk teks saja v1 kecuali
  plan memutuskan lain), toggle stream & store, daftar record lokal dengan status,
  tombol Sync (GET manual) & Cancel per record, penjelasan `store=false`/restart/TTL.
- Embeddings: editor input (satu teks per baris, maks 64), format float/base64,
  dimensions opsional, hasil per input (dimensi, norm, 5 nilai pertama), pemilih dua
  vektor → cosine, riwayat opt-in.
- Settings: seksi Diagnostics muncul hanya bila `developerMetricsEnabled`:
  health/ready ringkas + tombol muat metrik + daftar hasil parse.

### Navigasi & DI
- `MainActivity`: tambah destinasi `playground` (ikon + label "Playground") di
  bottom bar; segmen Embeddings disembunyikan dari dalam layar berdasarkan profil.
- `AppModule`: binding `PlaygroundRepository` + `PlaygroundViewModel`.
- `SettingsDataStore`: + `saveCompletionHistory`, `saveEmbeddingHistory` (default false).

## Pengujian (gerbang per sub-fitur)

- 7d: unit `MetricParserTest` (baris berlabel/tanpa label/komentar/baris rusak);
  VM test: seksi tidak tampil bila toggle off.
- 7a: unit validator (`echo` ditolak lokal, nol request); instrumented MockWebServer
  JSON + SSE (tanpa chunk usage yang ditampilkan), error SSE → run ERROR tersimpan bila opt-in.
- 7c: unit `EmbeddingVectors` float≡base64 byte-level (sudah ada di P1 — perluas bila perlu),
  cosine (identik→1, ortogonal→0, nol→null, beda dimensi→null); instrumented:
  base64 dan float menghasilkan cosine sama; dimensi mismatch dari server → error terpetakan;
  menu segmen hilang tanpa `embedBaseUrl`.
- 7b: instrumented lifecycle: create→delta→completed (JSON & SSE); Stop saat streaming
  memanggil endpoint cancel (server mencatat request cancel) sebelum SSE ditutup;
  `GET` 404 → `EXPIRED`; stream error tanpa `[DONE]` → record FAILED (bukan COMPLETE);
  `store=false` selesai → tidak ada GET/cancel pasca-selesai yang dilakukan klien.
- UI: satu Compose test per sub-fitur sebatas alur utama (label segmen, kirim, hasil tampil),
  mengikuti pola AVD-only yang ada.
- Gerbang penuh: unit + lint + detekt + ktlint + instrumented AVD; `ROADMAP.md` Fase 7 dicentang.

## Risiko & catatan builder

- Server fixture tiny: embeddings & responses server nyata belum terbukti E2E (deviasi
  harness); bukti utama = MockWebServer + unit, seperti Fase 6.
- Responses `GET` sesaat setelah stream bisa 404/in_progress karena finalisasi latar
  server — UI menampilkan status apa adanya; sinkronisasi manual adalah jalur resmi.
- Record Responses lokal berstatus IN_PROGRESS saat process death tidak di-resume
  (playground sekali jalan); pengguna menekan Sync untuk rekonsiliasi. Recovery
  otomatis `EXPIRED` hanya via TTL lokal saat daftar dibuka — tanpa request jaringan.
- Sampling playground sengaja ringkas; validasi numerik memakai validator yang sama
  dengan Chat agar pesan error konsisten.

## Di luar cakupan fase ini

Fase 8 (P7): retensi WorkManager, pecah modul `feature:*`, audit keamanan, dokumentasi
repo, uji penerimaan 12 skenario. Bentuk input Responses array multi-pesan dan
`previous_response_id` (tidak didukung server) di luar cakupan selamanya sampai kontrak berubah.
