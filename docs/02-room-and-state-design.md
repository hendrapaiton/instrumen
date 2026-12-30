# 02 — Desain Room, State Streaming, dan Penyimpanan Kredensial

> Status: **Desain data & state untuk proyek Android di repository ini** (belum implementasi kode)
> Tanggal: 2026-12-28
> Acuan: `01-api-contract.md` (kontrak server), `00-preparation-architecture.md` (arsitektur & modul).

Dokumen ini merancang database lokal Room, state streaming/UDF, penyimpanan kredensial aman, pemetaan error, dan siklus hidup data di aplikasi Android. Semua nama tabel/kolom/tipe di bawah adalah spesifikasi untuk dibuat di repository ini; tidak ada kode Android yang ditambahkan ke repository server `orkestra`.

---

## 1. Prinsip Data

1. **Local-first.** Server Orkestra tidak menyediakan riwayat chat, list percakapan, atau list responses. Room adalah sumber kebenaran untuk percakapan, pesan, tool call, usage, cache model, dan cermin Responses. UI mengamati `Flow` dari Room, bukan menyimpan state utama di ViewModel.
2. **Secret tidak pernah di Room.** API key, access token, refresh token, dan secret JWT hanya berada di `KeystoreCredentialStore` (kunci AES-GCM non-exportable di Android Keystore; ciphertext + IV disimpan di file privat aplikasi atau Preferences/DataStore terpisah). Room hanya menyimpan metadata non-rahasia: `credentialId`, `keyPrefix`, status, waktu.
3. **Server tidak menyimpan state klien.** `/v1/responses` hanya in-memory TTL 1 jam dan hilang saat restart; riwayat chat utama harus lokal.
4. **Tidak ada logika bisnis di ViewModel.** ViewModel memanggil use case; repository menggabungkan remote API dan DAO; mapper DTO↔domain↔entity terpisah.
5. **Retensi & privasi dapat diatur.** Pengguna dapat menghapus percakapan, riwayat usage, embeddings (opt-in), responses, atau seluruh data. Export manual (bila ditambahkan) tidak pernah menyertakan secret.
6. **Crash-safe.** Pesan yang sedang streaming dan hilang karena process death ditandai `INTERRUPTED` saat startup; tidak ada auto-resume/auto-retry generasi yang bisa menduplikasi request/kuota.

---

## 2. Diagram Relasi (ERD)

```text
server_profiles 1 ──── * credentials          (secret di Keystore, bukan di sini)
       │ 1                  │
       │                    ├── * usage_events
       │                    ├── * embedding_records (opt-in)
       │                    └── * response_records
       ├── * models_cache (PK: profile_id + model_id)
       ├── * quota_snapshots (PK: profile_id + credential_id)
       ├── * conversations
       │        └── * messages
       │                 └── * tool_calls
       ├── * completion_runs (legacy, opt-in)
       └── * embedding_records

tool_definitions (global, tanpa FK profile)  ← opsional direferensikan tool_calls.tool_definition_id
```

Konvensi umum:
- Semua primary key berupa `TEXT` UUID (kecuali ID server untuk `response_records.id` = `resp_*`, dan ID auto-increment `usage_events` bila diinginkan).
- Semua timestamp `INTEGER` epoch detik UTC (konsisten dengan server) atau epoch milidetik untuk waktu lokal; pilih **epoch milidetik** untuk kolom lokal (`created_at`, `updated_at`) dan **epoch detik** untuk kolom yang mencerminkan server (`created_at_server`, `expires_at`, `server_created_at`). Dokumentasikan tipe per kolom.
- Enum disimpan sebagai `TEXT` (nama konstanta) melalui `TypeConverter`; JSON disimpan sebagai `TEXT` (string JSON) dengan nama kolom berakhiran `_json`.
- Semua foreign key `ON DELETE CASCADE` kecuali disebut lain; foreign keys diaktifkan Room.
- Kolom sensitif seperti isi prompt/riwayat berada di DB privat aplikasi; jangan pernah di-log.

---

## 3. Skema Tabel Room (versi 1)

> File database: `instrumen.db` (Room, `exportSchema = true`, skema diekspor ke `schemas/` proyek Android). Nama tabel/kolom `snake_case`; nama properti Kotlin `camelCase` dengan `@ColumnInfo(name = "...")`.

### 3.1 `server_profiles`

Menyimpan profil koneksi. Satu profil dapat menunjuk ke dua base URL (chat dan embed).

| Kolom | Tipe SQLite | Null | Keterangan |
|---|---|---|---|
| `id` | TEXT | no | PK, UUID. |
| `name` | TEXT | no | Nama tampilan profil. |
| `chat_base_url` | TEXT | no | Normalized URL (tanpa trailing slash), mis. `http://10.0.2.2:3000`. |
| `embed_base_url` | TEXT | yes | Opsional; bila null fitur embeddings dinonaktifkan. |
| `auth_mode` | TEXT | no | `API_KEY` / `JWT` / `BOTH` (default `API_KEY`). |
| `default_model` | TEXT | yes | Diisi dari `GET /v1/models`; tidak hardcode buta. |
| `default_embed_model` | TEXT | yes | Biasanya `pinned-embed` (diambil dari `/v1/models` profil embed). |
| `context_window_hint` | INTEGER | no | Default 1024; diperbarui manual/advanced settings. |
| `hard_max_tokens_hint` | INTEGER | no | Default 512 (batas atas yang diketahui klien). |
| `max_tokens_default` | INTEGER | no | Default 256. |
| `last_health` | TEXT | no | `UNKNOWN` / `OK` / `UNREACHABLE` / `DEGRADED` (saturated/503). |
| `last_ready_model` | TEXT | yes | Dari `/readyz` terakhir. |
| `last_connected_at` | INTEGER | yes | Epoch milidetik. |
| `created_at` | INTEGER | no | Epoch milidetik. |
| `updated_at` | INTEGER | no | Epoch milidetik. |

Indeks: `CREATE INDEX idx_profiles_updated ON server_profiles(updated_at)`.
Aturan: aplikasi menyimpan **profil aktif** di DataStore (`active_profile_id`); Room boleh menyimpan banyak profil, tetapi hanya satu yang aktif. Profil default dibuat saat onboarding.

### 3.2 `credentials`

Metadata kredensial; **tidak ada kolom secret/token/digest**.

| Kolom | Tipe SQLite | Null | Keterangan |
|---|---|---|---|
| `id` | TEXT | no | PK, UUID; juga dipakai sebagai bagian AAD & nama entri Keystore. |
| `profile_id` | TEXT | no | FK → `server_profiles(id)` ON DELETE CASCADE, indexed. |
| `kind` | TEXT | no | `API_KEY` / `JWT_ACCESS` / `JWT_REFRESH`. |
| `label` | TEXT | no | Label pengguna (mis. "Key tim A"). |
| `key_prefix` | TEXT | yes | Hanya untuk API key: `llm_test_a1b2c3d4` (8 hex prefix). Tidak boleh berisi secret penuh. |
| `status` | TEXT | no | `ACTIVE` / `INVALID` / `EXPIRED` / `REVOKED` / `LOGGED_OUT`. |
| `storage_key` | TEXT | no | Alias/ID entri di KeystoreCredentialStore (boleh sama dengan `id`). |
| `token_expires_at` | INTEGER | yes | Epoch detik untuk JWT; non-rahasia. |
| `created_at` | INTEGER | no | Epoch milidetik. |
| `updated_at` | INTEGER | no | Epoch milidetik. |
| `last_used_at` | INTEGER | yes | Epoch milidetik (debounced). |

Indeks: `(profile_id, status)`; unique parsial tidak wajib — aturan "maksimal satu `ACTIVE` per (profile_id, kind)" ditegakkan di transaksi repository.
Aturan:
- Menghapus baris `credentials` wajib menghapus entri Keystore padanannya di transaksi/repository yang sama (urutan: hapus Keystore dulu atau tandai lalu cleanup; lihat §7).
- `key_prefix` boleh ditampilkan di UI; secret tidak.
- Untuk JWT, `storage_key` menunjuk blob yang memuat access token + refresh token; metadata expiry di sini.

### 3.3 `models_cache`

| Kolom | Tipe SQLite | Null | Keterangan |
|---|---|---|---|
| `profile_id` | TEXT | no | FK → `server_profiles(id)` ON DELETE CASCADE. |
| `model_id` | TEXT | no | ID model dari server (`pinned` / `pinned-embed`). |
| `object_type` | TEXT | no | Biasanya `model`. |
| `owned_by` | TEXT | no | Mis. `orkestra`. |
| `created_server` | INTEGER | no | Nilai `created` dari server (saat ini 0). |
| `fetched_at` | INTEGER | no | Epoch milidetik saat cache diambil. |
| `is_default` | INTEGER | no | Boolean 0/1; model default profil pada profil tersebut. |

PK komposit: `(profile_id, model_id)`.
Aturan: refresh hanya manual atau minimal interval (mis. ≥ 5 menit) karena `/v1/models` memesan kuota request; jangan auto-refresh saat setiap layar dibuka.

### 3.4 `conversations`

Menyimpan percakapan chat beserta parameter sampling per percakapan.

| Kolom | Tipe SQLite | Null | Keterangan |
|---|---|---|---|
| `id` | TEXT | no | PK, UUID lokal. |
| `profile_id` | TEXT | yes | FK → `server_profiles(id)` ON DELETE SET NULL (riwayat tetap ada meski profil dihapus; simpan snapshot). |
| `model_id` | TEXT | no | Model yang dipakai saat percakapan dibuat/dikirim. |
| `title` | TEXT | no | Judul; default potongan pesan pertama (dibatasi ~60 karakter). |
| `system_prompt` | TEXT | yes | Opsional; dipakai menyusun `messages` saat kirim (role system). |
| `temperature` | REAL | no | Default 1.0. |
| `top_p` | REAL | no | Default 1.0. |
| `top_k` | INTEGER | yes | Default null. |
| `max_tokens` | INTEGER | no | Default 256 (nilai yang diminta; server yang clamp). |
| `repetition_penalty` | REAL | no | Default 1.0. |
| `seed` | INTEGER | yes | Default null. |
| `stop_json` | TEXT | no | Array string JSON, default `[]`. |
| `response_format_json` | TEXT | yes | JSON `response_format` atau null. |
| `tool_choice` | TEXT | yes | `auto` / `none` / `required` / `function:<name>` atau null. |
| `use_tools` | INTEGER | no | Boolean 0/1: sertakan `tool_definitions` yang enabled saat kirim. |
| `stream` | INTEGER | no | Boolean 0/1, default 1 (streaming). |
| `include_usage` | INTEGER | no | Boolean 0/1, default 1 untuk streaming chat. |
| `created_at` | INTEGER | no | Epoch milidetik. |
| `updated_at` | INTEGER | no | Epoch milidetik (diperbarui saat pesan selesai/berubah). |
| `archived_at` | INTEGER | yes | Epoch milidetik bila diarsipkan. |

Indeks: `(updated_at DESC)` untuk daftar; `(profile_id)`; `(archived_at)`.
Aturan:
- `top_k`, `seed`, `max_tokens`, dll. divalidasi use case sebelum request; jangan biarkan nilai NaN/Inf masuk DB.
- Menghapus percakapan → cascade ke `messages` → cascade ke `tool_calls`; `usage_events` dan `response_records` memakai `SET NULL` agar histori usage tetap ada (tanpa isi pesan).

### 3.5 `messages`

| Kolom | Tipe SQLite | Null | Keterangan |
|---|---|---|---|
| `id` | TEXT | no | PK, UUID lokal. |
| `conversation_id` | TEXT | no | FK → `conversations(id)` ON DELETE CASCADE, indexed. |
| `sequence` | INTEGER | no | Urutan pesan dalam percakapan (0,1,2,…); unique index `(conversation_id, sequence)`. |
| `role` | TEXT | no | `SYSTEM` / `DEVELOPER` / `USER` / `ASSISTANT` / `TOOL`. |
| `content` | TEXT | no | Teks lengkap/parsial. Untuk pesan streaming, diperbarui bertahap (throttled). |
| `tool_call_id` | TEXT | yes | Untuk role TOOL: ID tool call dari server (`call_*`). |
| `status` | TEXT | no | `COMPLETE` / `STREAMING` / `PENDING` / `ERROR` / `CANCELLED` / `INTERRUPTED`. |
| `finish_reason` | TEXT | yes | `STOP` / `LENGTH` / `TOOL_CALLS` / `CANCELLED` / `UNKNOWN`; null selama streaming. |
| `remote_id` | TEXT | yes | `chatcmpl-*` (chat) atau ID completion; untuk Responses lihat `response_records`. |
| `prompt_tokens` | INTEGER | yes | Null bila usage tidak diterima. |
| `completion_tokens` | INTEGER | yes | Null bila usage tidak diterima. |
| `total_tokens` | INTEGER | yes | Null bila usage tidak diterima. |
| `usage_partial` | INTEGER | no | Boolean 0/1: usage parsial (cancel) atau estimasi lokal; default 0. |
| `error_code` | TEXT | yes | Kode error yang dipetakan (`unauthorized`, `rate_limited`, `stream_error`, …). |
| `error_message` | TEXT | yes | Pesan error tersanitasi untuk ditampilkan (tanpa secret/prompt/stack). |
| `created_at` | INTEGER | no | Epoch milidetik. |
| `updated_at` | INTEGER | no | Epoch milidetik. |
| `completed_at` | INTEGER | yes | Epoch milidetik saat final. |

Indeks: `(conversation_id, sequence)` unique; `(status)` untuk recovery startup.
Aturan:
- Hanya **satu** pesan dengan `status = STREAMING` per percakapan pada satu waktu (dijaga coordinator/mutex, bukan constraint DB).
- Pesan user disimpan segera sebelum request; pesan assistant dibuat dengan `status = STREAMING`, `content = ""` sebelum/di awal request.
- Konten yang dikirim ulang ke server tidak pernah menyertakan `tool_calls` (server menolaknya); lihat §5.4.

### 3.6 `tool_definitions`

| Kolom | Tipe SQLite | Null | Keterangan |
|---|---|---|---|
| `id` | TEXT | no | PK, UUID lokal. |
| `name` | TEXT | no | Nama fungsi (unique index). |
| `description` | TEXT | no | Default `""`. |
| `parameters_json` | TEXT | no | JSON Schema parameter; validasi ≤ 65.536 byte agar tidak ditolak server. |
| `strict` | INTEGER | yes | Boolean 0/1 atau null. |
| `enabled` | INTEGER | no | Boolean 0/1. |
| `created_at` | INTEGER | no | Epoch milidetik. |
| `updated_at` | INTEGER | no | Epoch milidetik. |

Aturan: maksimal 16 tool enabled yang dikirim ke server; UI menolak menambah tool ke-17 saat enabled. Preference `use_tools` per percakapan.

### 3.7 `tool_calls`

| Kolom | Tipe SQLite | Null | Keterangan |
|---|---|---|---|
| `id` | TEXT | no | PK; ID dari server (`call_*`) atau UUID lokal bila belum ada. |
| `message_id` | TEXT | no | FK → `messages(id)` ON DELETE CASCADE, indexed. |
| `tool_definition_id` | TEXT | yes | FK → `tool_definitions(id)` ON DELETE SET NULL. |
| `tool_name` | TEXT | no | Nama fungsi yang dipanggil. |
| `arguments_json` | TEXT | no | Akumulasi argumen (bisa belum valid JSON selama streaming). |
| `arguments_valid` | INTEGER | no | Boolean 0/1 setelah final. |
| `status` | TEXT | no | `STREAMING` / `RECEIVED` / `INVALID` / `APPROVED` / `REJECTED` / `EXECUTED` / `FAILED`. |
| `result_json` | TEXT | yes | Hasil eksekusi tool di perangkat (bila ada). |
| `error_message` | TEXT | yes | Error eksekusi/validasi (tersanitasi). |
| `created_at` | INTEGER | no | Epoch milidetik. |
| `updated_at` | INTEGER | no | Epoch milidetik. |

Indeks: `(message_id)`.
Aturan:
- Saat streaming tool mode, buat baris `tool_calls` saat delta pertama dengan `id` server; akumulasi `arguments_json` sampai selesai.
- Setelah final: validasi `serde`-equivalent di klien (JSON parser); bila gagal → `INVALID`; bila valid → `RECEIVED`.
- Eksekusi tool hanya atas persetujuan pengguna (`APPROVED`); hasil dikirim ke server sebagai pesan `role = TOOL` dengan `tool_call_id = tool_calls.id` setelah pengguna menekan kirim (atau otomatis hanya jika tool allowlist aman yang disetujui).
- Tool call dari server tidak dieksekusi otomatis tanpa kebijakan pengguna.

### 3.8 `usage_events`

| Kolom | Tipe SQLite | Null | Keterangan |
|---|---|---|---|
| `id` | INTEGER | no | PK autoincrement. |
| `profile_id` | TEXT | yes | FK → `server_profiles(id)` ON DELETE SET NULL. |
| `credential_id` | TEXT | yes | FK → `credentials(id)` ON DELETE SET NULL. |
| `conversation_id` | TEXT | yes | FK → `conversations(id)` ON DELETE SET NULL. |
| `message_id` | TEXT | yes | FK → `messages(id)` ON DELETE SET NULL. |
| `request_kind` | TEXT | no | `CHAT_JSON` / `CHAT_STREAM` / `COMPLETIONS_JSON` / `COMPLETIONS_STREAM` / `RESPONSES_JSON` / `RESPONSES_STREAM` / `EMBEDDINGS`. |
| `model_id` | TEXT | no | Model yang dipakai. |
| `prompt_tokens` | INTEGER | yes | Null bila tidak diketahui. |
| `completion_tokens` | INTEGER | yes | Null bila tidak diketahui. |
| `total_tokens` | INTEGER | yes | Null bila tidak diketahui. |
| `cancelled` | INTEGER | no | Boolean 0/1. |
| `partial` | INTEGER | no | Boolean 0/1. |
| `created_at` | INTEGER | no | Epoch milidetik. |

Indeks: `(created_at DESC)`, `(profile_id, created_at)`, `(credential_id, created_at)`.
Aturan: catat event hanya dari `usage` yang benar-benar diterima server; jika `usage` null/tidak dikirim, kolom token `NULL` dan `partial = 1`. Dashboard menampilkan "data tidak tersedia" alih-alih 0.

### 3.9 `quota_snapshots`

Menyimpan snapshot header kuota terakhir per profil+kredensial (bukan sumber kebenaran; server in-memory dan bisa reset).

| Kolom | Tipe SQLite | Null | Keterangan |
|---|---|---|---|
| `profile_id` | TEXT | no | FK cascade, bagian PK. |
| `credential_id` | TEXT | no | FK cascade, bagian PK. |
| `remaining_requests` | INTEGER | yes | Dari `X-RateLimit-Remaining`. |
| `reset_after_secs` | INTEGER | yes | Dari `X-RateLimit-Reset` (detik). |
| `retry_after_secs` | INTEGER | yes | Dari `Retry-After` pada `429`. |
| `captured_at` | INTEGER | no | Epoch milidetik. |
| `estimated` | INTEGER | no | Boolean 0/1; true bila diturunkan dari usage lokal. |

### 3.10 `response_records`

Cermin lokal record `/v1/responses` (server TTL 3600 s, in-memory).

| Kolom | Tipe SQLite | Null | Keterangan |
|---|---|---|---|
| `id` | TEXT | no | PK; ID server `resp_*`. |
| `profile_id` | TEXT | yes | FK → `server_profiles(id)` ON DELETE SET NULL. |
| `credential_id` | TEXT | yes | FK → `credentials(id)` ON DELETE SET NULL. |
| `model_id` | TEXT | no | Model respons. |
| `status` | TEXT | no | `IN_PROGRESS` / `COMPLETED` / `CANCELLED` / `FAILED` / `EXPIRED` (lokal). |
| `input_json` | TEXT | no | Input asli (string atau array pesan) yang dikirim. |
| `output_text` | TEXT | no | Akumulasi `delta` / `output[].content[].text`. |
| `prompt_tokens` | INTEGER | yes | Null bila tidak diterima. |
| `completion_tokens` | INTEGER | yes | Null bila tidak diterima. |
| `total_tokens` | INTEGER | yes | Null bila tidak diterima. |
| `stored_on_server` | INTEGER | no | Boolean; `store` flag (`0` bila `store=false`). |
| `server_created_at` | INTEGER | yes | Epoch detik dari field `created_at`/event. |
| `expires_at` | INTEGER | yes | Epoch detik `server_created_at + 3600`; local expiry untuk UI. |
| `last_synced_at` | INTEGER | yes | Epoch milidetik saat GET terakhir berhasil. |
| `error_message` | TEXT | yes | Tersanitasi. |
| `created_at` | INTEGER | no | Epoch milidetik lokal. |
| `updated_at` | INTEGER | no | Epoch milidetik lokal. |

Indeks: `(profile_id, created_at DESC)`, `(expires_at)` untuk cleanup, `(status)`.
Aturan:
- Saat `store=false`, record tetap disimpan lokal sebagai riwayat pengguna dengan `stored_on_server = 0`; operasi GET/cancel ke server tidak tersedia (tombol cancel hanya selama stream aktif).
- Setelah `expires_at` lewat, UI menandai "kedaluwarsa di server"; `GET /v1/responses/{id}` akan `404`. WorkManager boleh membersihkan record lama sesuai retensi.
- Cross-tenant `404` ditampilkan sebagai "tidak ditemukan/kedaluwarsa", bukan indikasi resource ada.

### 3.11 `embedding_records` (opt-in)

Default **tidak aktif**; pengguna mengaktifkan "Simpan riwayat embedding" karena input bisa sensitif.

| Kolom | Tipe SQLite | Null | Keterangan |
|---|---|---|---|
| `id` | TEXT | no | PK, UUID. |
| `profile_id` | TEXT | yes | FK SET NULL. |
| `credential_id` | TEXT | yes | FK SET NULL. |
| `model_id` | TEXT | no | `pinned-embed`. |
| `input_text` | TEXT | no | Teks input (sensitif; hanya bila opt-in). |
| `encoding_format` | TEXT | no | `float` / `base64`. |
| `dimensions` | INTEGER | no | Dimensi vektor. |
| `vector_blob` | BLOB | no | Float32 little-endian (`ByteArray`), hasil decode normalisasi; disimpan sekali terlepas dari format respons. |
| `prompt_tokens` | INTEGER | yes | Dari `usage.prompt_tokens`. |
| `created_at` | INTEGER | no | Epoch milidetik. |

Indeks: `(created_at DESC)`, `(profile_id, created_at)`.
Aturan: saat opt-in dinonaktifkan, tawarkan hapus data lama; cosine similarity dihitung di use case lokal dari `vector_blob`.

### 3.12 `completion_runs` (opsional, legacy)

Bila ingin menyimpan riwayat `POST /v1/completions`:

| Kolom | Tipe SQLite | Null | Keterangan |
|---|---|---|---|
| `id` | TEXT | no | PK, UUID lokal. |
| `profile_id` | TEXT | yes | FK SET NULL. |
| `credential_id` | TEXT | yes | FK SET NULL. |
| `model_id` | TEXT | no | Model. |
| `prompt_json` | TEXT | no | Prompt asli (string atau array). |
| `params_json` | TEXT | no | Parameter sampling yang dikirim (tanpa prompt). |
| `output_text` | TEXT | no | Teks hasil. |
| `finish_reason` | TEXT | yes | `STOP` / `LENGTH` / `CANCELLED` / `UNKNOWN`. |
| `prompt_tokens` / `completion_tokens` / `total_tokens` | INTEGER | yes | Null bila tidak tersedia (streaming tidak mengirim usage). |
| `status` | TEXT | no | `COMPLETE` / `ERROR` / `CANCELLED` / `INTERRUPTED`. |
| `created_at` / `updated_at` | INTEGER | no | Epoch milidetik. |

---

## 4. DAO & Repository (Ringkasan Kontrak)

DAO di `core:database` (Room); repository di `feature:*:data` atau `core:data` bila dipakai lintas fitur.

| DAO | Query/operasi utama | Catatan |
|---|---|---|
| `ServerProfileDao` | `observeAll(): Flow<List<ServerProfileEntity>>`, `getById`, `upsert`, `delete`, `updateHealth` | Satu profil aktif disimpan di DataStore, bukan flag di tabel. |
| `CredentialDao` | `observeForProfile(profileId): Flow<List<CredentialEntity>>`, `getActive(profileId, kind)`, `insert`, `updateStatus`, `delete` | Tidak ada kolom secret; hapus memicu pembersihan Keystore. |
| `ModelCacheDao` | `observeModels(profileId): Flow<List<ModelEntity>>`, `replaceAll(profileId, list)` (transaksi `@Transaction`) | Refresh atomik. |
| `ConversationDao` | `observeAll(profileId?)` dengan `PagingSource`, `observeById`, `insert`, `updateSampling`, `touch(updatedAt)`, `delete` | `updated_at` diperbarui saat pesan final. |
| `MessageDao` | `observeByConversation(conversationId): Flow<List<MessageWithToolCalls>>`, `nextSequence(conversationId)`, `insert`, `appendContentThrottled` (update `content` + `updated_at`), `finalize`, `markInterruptedForStreaming()` | `@Transaction` untuk insert + update conversation timestamp. |
| `ToolCallDao` | `observeByMessage(messageId)`, `upsert`, `appendArguments(id, chunk)`, `markInvalid(id, msg)`, `markApproved(id)`, `setResult(id, json)` | Akumulasi argumen bisa dilakukan di memori lalu flush periodik/akhir. |
| `ToolDefinitionDao` | `observeAll()`, `countEnabled()`, `upsert`, `delete` | Batas 16 dicek di use case. |
| `UsageEventDao` | `observeRecent(profileId, since)`, `sumByDay`, `insert`, `deleteOlderThan` | Sumber dashboard usage lokal. |
| `QuotaSnapshotDao` | `observe(profileId, credentialId)`, `upsert` | Ditulis dari interceptor/response handler. |
| `ResponseRecordDao` | `observeAll(profileId?)`, `getById`, `upsert`, `updateStatus/Output`, `deleteExpired(now)` | Mendukung rekonsiliasi status Responses dengan server. |
| `EmbeddingRecordDao` | `observeRecent`, `insert`, `deleteAll`, `deleteOlderThan` | Opt-in. |
| `CompletionRunDao` | `observeRecent`, `insert`, `deleteOlderThan` | Opsional. |

Aturan transaksi:
- Finalisasi pesan assistant + update usage + touch conversation dilakukan dalam satu `@Transaction` untuk konsistensi.
- `replaceAll` models_cache memakai transaksi delete+insert.
- Query streaming throttle: jangan `UPDATE` per token; flush setiap 150–250 ms atau setiap ±512 karakter, dan selalu flush saat final/error/cancel.

---

## 5. State Streaming & Alur MVVM/UDF

### 5.1 Lapisan state

```text
Room (Flow) ──┐
              ├──> Repository ──> UseCase ──> ViewModel (StateFlow<UiState>) ──> Compose
GenerationCoordinator (in-memory, application-scoped) ──┘
```

- **UiState** immutable per layar (contoh `ChatUiState`): daftar pesan dari Room, snapshot streaming aktif (dari `GenerationCoordinator`), input composer, panel sampling, daftar tool call, banner error/kuota, loading states.
- **UiAction** sealed interface (Send, Stop, Retry, ChangeSampling, PickModel, SelectConversation, ToggleTool, ApproveToolCall, SubmitToolResult, DeleteConversation, RefreshModels…).
- **UiEffect** one-off via `Channel` (snackbar, navigasi ke pengaturan key); bukan bagian state persisten.

### 5.2 `GenerationCoordinator` (application-scoped, Koin `single`)

- Menyimpan `MutableStateFlow<Map<String, GenerationSnapshot>>` atau `StateFlow` per conversationId; snapshot berisi `conversationId`, `assistantMessageId`, `requestKind`, `streamText`, `toolCalls`, `usage`, `phase` (`IDLE`, `CONNECTING`, `STREAMING`, `FINALIZING`, `DONE`, `CANCELLED`, `ERROR`), `error`.
- Satu generation aktif per percakapan (Mutex per conversationId); pengguna tidak bisa mengirim pesan baru saat `STREAMING` di percakapan yang sama (tombol send nonaktif; Stop tersedia).
- Stream berjalan di `applicationScope` (SupervisorJob + Dispatcher.IO) dan menulis ke Room; ViewModel hanya mengamati Room + snapshot coordinator. Navigasi keluar/rotasi tidak membatalkan stream; kembali ke percakapan menampilkan state terbaru.
- Saat `Stop`:
  - Chat/Completions: batalkan `Call`/`EventSource` OkHttp. Coordinator menunggu penutupan (timeout singkat) lalu menulis status `CANCELLED`, `finish_reason = CANCELLED`, menyimpan teks parsial. Jika chunk usage belum tiba, kolom token dibiarkan `NULL` dengan `usage_partial = 1`.
  - Responses: jika `responseId` dikenal → panggil `POST /v1/responses/{id}/cancel` (retry ringan idempoten), tutup stream, update `response_records.status = CANCELLED`; jika `responseId` belum dikenal → tutup stream, status lokal `CANCELLED`, jelaskan bahwa server mungkin menyelesaikan generasi di latar.
- `finish`/error/cancel selalu: hentikan timer throttle, flush Room dalam transaksi, hapus snapshot (atau biarkan terminal sebentar), update quota snapshot dari header, catat `usage_events`.
- Startup aplikasi: panggil `markInterruptedForStreaming()` untuk pesan `PENDING`/`STREAMING` yang tertinggal; tandai `INTERRUPTED`, `finish_reason = UNKNOWN`, `usage_partial = 1`; tidak auto-retry.

### 5.3 Alur kirim chat (streaming)

```text
ChatScreen --Send--> ChatViewModel
  -> SendChatUseCase:
       validasi input (non-empty), sampling (finite, top_p (0,1], top_k>=1, stop<=16/<=256B),
       posisi prompt < context_window_hint (estimasi konservatif; peringatkan bila dekat batas)
       siapkan ChatRequest (model dari models_cache/default, messages dari Room + system_prompt,
       tool list enabled bila use_tools, tool_choice, response_format, stream, stream_options)
  -> ChatRepository.sendStream(conversationId, request):
       1) tx: insert user message + assistant placeholder (STREAMING) + ulang chat
       2) coordinator.start(...) -> panggil ChatApi (OkHttp EventSource) dengan header auth
       3) untuk tiap event SSE:
            - delta content -> akumulasi di memori; throttle update Room (150–250ms)
            - delta tool_calls -> akumulasi per index; upsert tool_calls (throttle)
            - finish_reason -> simpan sementara
            - usage -> simpan sementara; update quota snapshot dari header respons
            - event: error -> parse envelope -> AppError.StreamError; hentikan
            4) flush final tx: update message (content, status, finish_reason, usage, remote_id),
               tool_calls final (validasi JSON -> RECEIVED/INVALID), usage_event, touch conversation
       5) emit hasil ke snapshot -> UI bereaksi
  <- Flow dari Room + snapshot coordinator -> ChatUiState
```

Catatan non-streaming (`stream=false`): gunakan `ChatApi.complete` Retrofit; UI menampilkan loading; simpan pesan user + assistant dalam transaksi setelah respons/error; sebaiknya streaming tetap default agar pengalaman pengguna dan pembatalan tersedia. Jika pesan `tool_calls` ada, gunakan streaming.

### 5.4 Riwayat tool calling saat dikirim ulang

Server menolak field `tool_calls` pada pesan assistant (`deny_unknown_fields`). Jadi:

- Di Room, `tool_calls` disimpan di tabel terpisah dan ditampilkan di UI sebagai kartu tool call.
- Saat menyusun `messages` untuk request baru:
  - untuk pesan `ASSISTANT` kirim hanya `{ "role": "assistant", "content": ... }` (konten bisa kosong bila pesan sebelumnya murni tool call? Server menerima `content` string kosong; lebih aman sertakan ringkasan/isi apa adanya);
  - untuk hasil tool kirim `{ "role": "tool", "content": "<hasil ringkas/json>", "tool_call_id": "<call_id server>" }`;
  - jangan menyertakan field lain (`name`, `tool_calls`, dll.).
- Saat tool call masuk dan valid, UI menampilkan `name` + JSON arguments cantik; tombol "Jalankan" hanya jika tool terdaftar lokal dan diizinkan; setelah dijalankan, pengguna mengirim hasil sebagai pesan tool (atau aplikasi menambahkan pesan tool ke percakapan lalu mengirim request lanjutan atas aksi pengguna).

### 5.5 Alur Responses & Embeddings

- **Responses:** `POST /v1/responses` dipanggil dari layar Responses playground; buat `response_records` lokal dengan status `IN_PROGRESS` setelah `id` diketahui (dari event pertama/`completed`) atau setelah respons JSON; update `output_text` dari delta; pada `completed`/`cancelled` finalisasi record + usage. `GET /v1/responses/{id}` dipakai untuk "Sinkronkan" manual (maksimal 1 request, interval ≥ 1 s, tidak otomatis berulang); `404` → tandai `EXPIRED` di lokal. Cancel selalu lewat endpoint cancel.
- **Embeddings:** panggil endpoint di `embedBaseUrl` dengan model `pinned-embed`; simpan hasil vektor di memori untuk perhitungan cosine; tulis `embedding_records` hanya bila opt-in. Form input 1..=64 string; tampilkan peringatan batas token; decoding base64 menggunakan little-endian float32.

### 5.6 Pemulihan & lifecycle

| Kejadian | Perilaku |
|---|---|
| Rotasi layar | ViewModel dipertahankan/dibuat ulang; stream tetap di coordinator; UI membaca state Room + snapshot. |
| Navigasi keluar saat streaming | Stream tetap jalan di coordinator; selesai tersimpan di Room. |
| App ke background | Stream berjalan selama proses hidup; OS dapat membekukan/membunuh proses → startup menandai `INTERRUPTED`. Tidak ada foreground service di v1; tambahkan `dataSync` opsional bila diperlukan andal di background. |
| Process death | Tidak ada resume; status `INTERRUPTED`; pengguna dapat menekan "Kirim ulang" (aksi eksplisit, membuat request baru). |
| Server restart | `/v1/responses` hilang; `404` saat GET → tandai kedaluwarsa; kuota reset; chat history lokal tetap. |
| Ganti profil/kredensial | Batalkan generation aktif (atau tolak ganti selama streaming), invalidasi cache API client di `ApiClientFactory`, muat ulang `models_cache` bila perlu. |

---

## 6. Pemetaan Error Domain (`AppError`)

`core:model` mendefinisikan sealed `AppError`; `core:network` memetakan HTTP/IO ke bentuk ini; UI memetakan ke pesan Indonesia + aksi.

| `AppError` | Sumber | Retry? | UI |
|---|---|---|---|
| `NotAuthenticated` | Credential tidak ada | Tidak | Arahkan ke Connections/tambah key. |
| `Unauthorized(requestId?)` | `401 invalid_api_key` | Tidak | "API key tidak valid/kedaluwarsa/dicabut"; tombol ganti key; tandai credential `INVALID`. |
| `Forbidden(message?)` | `403 insufficient_scope` | Tidak | Jelaskan scope/allowlist; sarankan key default `inference:chat,models:read`. |
| `NotFound(resource)` | `404 not_found` | Tidak | Model/response tidak ditemukan/kedaluwarsa. |
| `Validation(param, message, requestId?)` | `400 invalid_value` | Tidak | Tandai field yang salah; tampilkan pesan server. |
| `PayloadTooLarge` | `413` | Tidak (kecuali pengguna memendekkan) | Prompt/body melebihi 256 KiB. |
| `Timeout` | `408`, `SocketTimeoutException`, watchdog SSE | Untuk GET ya; POST generasi hanya atas aksi pengguna | "Permintaan melebihi batas waktu". |
| `RateLimited(retryAfterSecs, remaining?, resetAfter?)` | `429 rate_limit_exceeded` (kuota/admission/timeout generate) | Tunggu `retryAfterSecs`; untuk POST tunggu aksi pengguna | Countdown banner; update `quota_snapshots`. |
| `ServerBusy(retryAfterSecs?)` | `503 engine_overloaded`/`model_unavailable`, 503 readiness | GET/health backoff; POST aksi pengguna | "Server sibuk/model belum siap"; cek `/readyz`/profil. |
| `ServerError(requestId?)` | `500 internal_error` | Tidak otomatis | Pesan generik + request id. |
| `StreamError(message)` | SSE `event: error` (`code=stream_error`) | Tidak otomatis | Tandai pesan `ERROR`; tampilkan penyebab ringkas. |
| `Network` | IOException, DNS, connect refused | GET backoff; POST aksi pengguna | "Tidak dapat terhubung ke server"; cek base URL/adb reverse. |
| `ProtocolError(detail)` | JSON/SSE rusak, status tak terduga | Tidak | Pesan teknis ringkas; log metadata debug. |
| `LocalStorageError` | Room/Keystore gagal | Mungkin | Tampilkan kegagalan simpan/migrasi; jangan kehilangan data diam-diam. |

Aturan retry: lihat `01-api-contract.md` §3. `401` tidak pernah di-retry untuk API key. Untuk mode JWT, `401` boleh memicu satu refresh token lalu satu kali ulang request; bila tetap `401` → `Unauthorized`.

---

## 7. Penyimpanan Kredensial Aman & DataStore

### 7.1 Komponen

```text
core:datastore
├── SettingsDataStore        (Preferences DataStore: active_profile_id, theme, default flags, retention)
├── SecureKeyMaterial        (Android Keystore AES-256-GCM, alias "instrumen_credentials_key", non-exportable)
├── KeystoreCredentialStore  (simpan/baca/hapus SecretEntry per credentialId; ciphertext di file privat
│                             "credentials.bin" atau Preferences terpisah, bukan Room)
└── CredentialProvider       (baca active credential untuk request; cache jangka pendek di memori;
                              expose RedactedSecret; hapus saat logout/hapus profil)
```

### 7.2 Mekanisme enkripsi

- Kunci AES-256-GCM dibuat di Android Keystore (`KeyGenParameterSpec`, `PURPOSE_ENCRYPT|DECRYPT`, `BLOCK_MODE_GCM`, `ENCRYPTION_PADDING_NONE`, randomized encryption required; StrongBox bila tersedia, fallback TEE/software sesuai perangkat; minSdk 26).
- Enkripsi per entri:
  - plaintext = JSON rahasia (`{"apiKey":"..."}` atau `{"accessToken":"...","refreshToken":"...","tokenExpiresAt":...}`);
  - IV acak 12 byte disimpan bersama ciphertext;
  - AAD = `credentialId || profileId` (UTF-8) agar ciphertext tidak dapat dipindah antar-entri/profil;
  - ciphertext + IV disimpan di file privat aplikasi atau Preferences/DataStore terpisah (bukan Room); isi yang tersimpan hanya ciphertext AES-GCM, bukan plaintext. Metadata non-rahasia (prefix, status, storage key) tetap di tabel `credentials`.
- Plaintext hanya berada di memori sesaat saat request (`Secret` wrapper dengan `toString()` = `"***"`); setelah dipakai, kosongkan array char/byte bila memungkinkan (best effort di JVM/ART); jangan pernah memasukkannya ke `StateFlow` UI/`SavedStateHandle`/log/crash.
- Saat credential dihapus/diganti: hapus entri di `KeystoreCredentialStore` **dan** baris `credentials`; jika dekripsi gagal (kunci hilang/berubah setelah restore), tandai credential `INVALID` dan minta input ulang.
- Tidak ada backup: `android:allowBackup="false"`, `android:fullBackupContent="@xml/backup_rules"` (exclude database, files, sharedprefs/datastore), `android:dataExtractionRules` untuk Android 12+ (exclude semua data sensitif; prefer no cloud backup). Karena kunci Keystore tidak ikut backup, ciphertext yang ter-backup pun tidak dapat didekripsi — tetapi tetap exclude.

### 7.3 DataStore (non-rahasia)

| Key | Tipe | Default | Keterangan |
|---|---|---|---|
| `active_profile_id` | String? | null | Profil aktif. |
| `onboarding_completed` | Boolean | false | |
| `theme_mode` | String | `system` | `system`/`light`/`dark`. |
| `default_stream` | Boolean | true | Default layar chat. |
| `default_include_usage` | Boolean | true | |
| `save_embedding_history` | Boolean | false | Opt-in eksplisit. |
| `save_completion_history` | Boolean | false | Opsional. |
| `usage_retention_days` | Int | 90 | Retensi lokal. |
| `response_retention_days` | Int | 7 | Record Responses lokal. |
| `developer_metrics_enabled` | Boolean | false | Menampilkan `/metrics` di diagnostik. |

Jangan menaruh API key, token, pepper, atau header apa pun di DataStore biasa.

### 7.4 Siklus hidup kredensial di UI

1. **Tambah API key:** pengguna menempel key → validasi regex lokal → uji `GET /v1/models` dengan key tersebut (tanpa menyimpan permanen dulu; atau simpan sementara di memori) → jika `200`/`403` (scope chat saja) simpan ke Keystore + metadata `credentials`; `401` tampilkan error format/key invalid.
2. **Ganti key:** tambah credential baru → uji → jadikan `ACTIVE` (nonaktifkan yang lama di metadata, lalu hapus bila tidak diperlukan); dukung overlap window operasional.
3. **Key invalid (401 saat runtime):** update status `INVALID`, hentikan request terkait, tampilkan banner ganti key; jangan hapus otomatis agar pengguna tahu.
4. **Hapus profil:** konfirmasi → hapus semua `credentials` + entri Keystore → (opsional) hapus data terkait profil sesuai pilihan pengguna; jangan menghapus percakapan tanpa konfirmasi bila pengguna ingin menyimpannya.
5. **Logout JWT:** hapus token dari Keystore, status `LOGGED_OUT`/hapus baris, batalkan refresh worker.

---

## 8. Koin Binding & Modul (Detail)

| Modul | Binding utama | Scope |
|---|---|---|
| `appModule` | `AppCoroutineScope` (SupervisorJob + IO), `GenerationCoordinator`, `Clock`, `DispatcherProvider` | single |
| `databaseModule` | `Room.databaseBuilder(..., AppDatabase::class.java, "instrumen.db").addMigrations(...).build()`, DAO-DAO | single |
| `storageModule` | `SettingsDataStore`, `SecureKeyMaterial`, `KeystoreCredentialStore`, `CredentialProvider` | single |
| `networkModule` | `Json`, `OkHttpClient` (base + JSON + SSE), `AuthInterceptor`, `QuotaHeaderInterceptor`, `ErrorMapper`, `ApiClientFactory` | single/factory |
| `repositoryModule` | `ServerProfileRepository`, `CredentialRepository`, `ModelsRepository`, `ChatRepository`, `CompletionsRepository`, `ResponsesRepository`, `EmbeddingsRepository`, `UsageRepository`, `QuotaRepository` | single |
| `useCaseModule` | `SendChatUseCase`, `StopGenerationUseCase`, `LoadModelsUseCase`, `TestConnectionUseCase`, `CreateResponseUseCase`, `CancelResponseUseCase`, `GetResponseUseCase`, `ComputeEmbeddingsUseCase`, `ComputeCosineUseCase`, `IssueKeyInstructionsUseCase` | factory |
| `featureModule` | `ConnectionsViewModel`, `ChatViewModel`, `ResponsesViewModel`, `CompletionsViewModel`, `EmbeddingsViewModel`, `ModelsViewModel`, `DiagnosticsViewModel` (`viewModelOf`) | viewModel |

Prinsip:
- `ApiClientFactory` menyimpan cache `(profileId, baseUrl, credentialId, authMode) → API interface`; invalidasi saat profil/kredensial aktif berubah atau logout. Retrofit dibuat per base URL (chat vs embed); jangan satu Retrofit dengan base URL berubah-ubah tanpa invalidasi.
- `AuthInterceptor` meminta credential via `CredentialProvider` suspend (OkHttp interceptor sinkron: gunakan `runBlocking` hanya untuk baca memori/Keystore cepat dengan cache, atau pre-load ke memory cache di `CredentialProvider`; jangan panggil DB/IO berat di interceptor). Lebih aman: cache credential aktif di memori (diisi saat app start/profil switch), interceptor hanya membaca cache dan menambahkan header; bila kosong, lempar `IOException` khusus yang dipetakan ke `NotAuthenticated`.
- `QuotaHeaderInterceptor` membaca `X-RateLimit-*`/`Retry-After` dan meneruskan ke `QuotaRepository` secara non-blocking (channel/flow), tidak menulis DB di main thread.
- Uji graf Koin dengan `checkModules`/`verify()` di unit/instrumented test.

---

## 9. Migrasi, Retensi, dan Privasi Data

### 9.1 Migrasi Room

- Versi awal `version = 1`; `exportSchema = true`; file skema di-commit di repo ini.
- Setiap perubahan skema menambah `version` dan `Migration(n, n+1)` eksplisit; **jangan** memakai `fallbackToDestructiveMigration` di release (boleh hanya di debug bila disepakati, tetapi lebih baik tidak).
- Uji migrasi dengan `MigrationTestHelper` pada skema ekspor; uji data seed (percakapan + tool call + usage) bertahan setelah migrasi.
- Indeks/FK ditambahkan lewat migrasi (SQLite memerlukan recreate table untuk perubahan FK; Room `@Entity` baru + migration SQL).
- Backup/restore lokal (jika nanti ada) tidak memuat secret.

### 9.2 Retensi & pembersihan

- WorkManager periodic (harian, `ExistingPeriodicWorkPolicy.KEEP`, butuh jaringan tidak):
  - hapus `response_records` dengan `expires_at < now` atau lebih tua dari `response_retention_days`;
  - hapus `usage_events` lebih tua dari `usage_retention_days` (opsional dipertahankan agregat harian);
  - hapus `embedding_records`/`completion_runs` lebih tua dari retensi bila opt-in aktif;
  - bersihkan file credential yatim yang tidak punya baris `credentials`.
- Penghapusan manual:
  - "Hapus riwayat chat": hapus `conversations` (cascade messages/tool_calls); respons/usage terkait `SET NULL` (konten output response tetap ada di `response_records` bila pengguna ingin hapus terpisah — sediakan aksi hapus semua).
  - "Hapus semua data": Room `clearAllTables()` via transaksi + hapus semua entri Keystore/file kredensial + reset DataStore (kecuali preferensi yang disetujui), lalu buat ulang profil kosong.
- Tidak ada analytics/crash reporting yang mengirim prompt, riwayat, key, atau body request.

### 9.3 Ekspor/impor (opsional fase lanjut)

- Format JSON lokal berisi percakapan/pesan/tool call/usage pilihan pengguna; **tidak** berisi credential, header, atau file Keystore.
- Impor harus memvalidasi versi skema dan ukuran; jangan menimpa data tanpa konfirmasi.

---

## 10. Testing Data & State (Ringkas)

| Area | Test minimum |
|---|---|
| Room schema/DAO | in-memory Room instrumented/Robolectric: insert conversation+messages+tool_calls cascade delete, unique `(conversation_id, sequence)`, `markInterruptedForStreaming`, `replaceAll` models transaksional, retention query |
| Room migration | `MigrationTestHelper` v1→v2 dengan data seed; skema export diverifikasi |
| Credential store | instrumented: encrypt/decrypt roundtrip, AAD salah gagal, credential hilang → `INVALID`, tidak ada secret di tabel Room (query semua kolom string ≠ secret) |
| Coordinator streaming | `kotlinx-coroutines-test` + fake API/flow: urutan delta content/tool_calls/usage/finish, throttle Room, cancel chat vs responses, error event di tengah/awal, EOF tanpa `[DONE]` |
| Process death | simulasi startup dengan baris `STREAMING` → menjadi `INTERRUPTED` tanpa request baru |
| Repository/error mapper | semua status/error code di `01-api-contract.md` §4 dan §6.5 (200 SSE error event) |
| Backpressure | fake stream 10k token → tidak ada update DB per token; memori terbatas; teks akhir benar |
| Room↔DTO mapping | snapshot fixture JSON server → entity/domain → roundtrip request tanpa field terlarang (`tool_calls` di messages, `n`, `logprobs`) |
