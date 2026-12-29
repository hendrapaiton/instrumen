# 01 — Kontrak API & Auth Client untuk Aplikasi Android

> Status: **Kontrak acuan untuk proyek Android di repository ini** (diturunkan dari kode server aktual per 2026-12-28; terverifikasi ulang terhadap HEAD server `f98b751` pada 2026-12-29)
> Bahasa: Indonesia; nama field/endpoint/kode: Inggris.
> Dokumen terkait: `00-preparation-architecture.md`, `02-room-and-state-design.md`, `03-external-project-roadmap.md`.

Dokumen ini adalah sumber kebenaran sisi klien untuk semua endpoint HTTP **orkestra**, cara autentikasi, format SSE, kuota, dan perilaku khusus yang harus ditangani aplikasi Android. Bila kode server berubah, perbarui dokumen ini bersama fixture kontrak Android.

---

## 1. Konvensi Umum

| Aspek | Ketentuan |
|---|---|
| Skema | `http` (debug lokal) atau `https` (release/wajib untuk jaringan non-lokal). Tidak ada prefix `/api` atau versioning path tambahan; path diawali `/v1/...`. |
| Profil server | **Dua proses/base URL terpisah**: profil `chat` (default, port 3000) melayani model `pinned`; profil `embed` (`--profile embed`, port 3001 atau port lain) melayani `pinned-embed`. Satu `ServerProfile` Android menyimpan `chatBaseUrl` dan `embedBaseUrl` opsional. |
| Content-Type request | `application/json` untuk semua request ber-body (semua endpoint tulis). Tidak ada endpoint `multipart/form-data`. |
| Content-Type response | `application/json` untuk JSON; `text/event-stream; charset=utf-8` (Axum `Sse`) untuk streaming; `text/plain; version=0.0.4` untuk `/metrics`; `text/plain` untuk `/healthz`. |
| Encoding | JSON UTF-8. Field tak dikenal di request ditolak `400` (lihat §4), kecuali `ResponseMessage` di `/v1/responses`. |
| Autentikasi | Header `Authorization: Bearer <credential>` (utama) atau `X-API-Key: <credential>`. `Bearer` dan `bearer` sama-sama diterima (prefix case-sensitive untuk dua bentuk itu saja). **Query string tidak pernah dipakai** (`?api_key=...` diabaikan → `401`). |
| Header respons umum | `x-request-id` (dibuat/dipropagasi middleware; error envelope juga menulisnya, bisa bernilai `-`), `x-content-type-options: nosniff`, `cache-control: no-store`, `referrer-policy: no-referrer`, `x-frame-options: DENY`. |
| Header kuota (route ber-scope) | `x-ratelimit-remaining` (sisa request per menit setelah request ini), `x-ratelimit-reset` (detik menuju reset jendela menit). Saat `429` juga ada `retry-after`. |
| Tanpa cookie/session/CSRF | Aplikasi native tidak memakai cookie; jangan menambahkan `Cookie`. CORS tidak relevan untuk OkHttp native. |
| Batas body | Default **262.144 byte (256 KiB)**. Melebihi batas → `413` dengan body **non-envelope** (plain text dari layer limit). |
| Timeout | Middleware request timeout **120 s**; bila terlampaui respons `408` dengan body kosong/non-envelope. Timeout generate internal (default 120 s) pada JSON chat → `429 rate_limit_exceeded` dengan `Retry-After: 1` (lihat §6.5). Streaming SSE tidak diputus middleware karena header sudah terkirim; batas dijaga oleh timeout generate server + watchdog klien. (Rujukan timeout generate: §6.5.) |
| Keep-alive SSE | Server mengirim komentar keep-alive setiap **10 s** selama stream terbuka. Read timeout OkHttp disarankan ≥ 30 s. |
| ID | Anggap `id` (`chatcmpl-*`, `resp_*`, `call_*`) sebagai string opaque; jangan parsing format. |

---

## 2. Auth Client

"Auth client" di sini adalah **modul autentikasi di aplikasi Android**, bukan OAuth client yang terdaftar di Orkestra. Server tidak menyediakan endpoint registrasi, login, logout, issue key, atau refresh token.

### 2.1 Mode default: API Key

#### Provisioning (di luar aplikasi)

Operator membuat key lewat CLI di host server:

```bash
orkestra-admin key issue \
  --env test \
  --tenant tim-a \
  --scopes inference:chat,models:read \
  --expires-days 90
# stdout: llm_test_a1b2c3d4.<43 karakter base62>
```

| Flag | Default | Keterangan |
|---|---|---|
| `--env` | `dev` | Hanya `dev`, `test`, `live`. Menentukan bagian prefix key. |
| `--tenant` | `default` | Tenant ID principal; memengaruhi isolasi `/v1/responses/{id}`. |
| `--scopes` | `inference:chat,models:read` | CSV scope; tanpa spasi. |
| `--expires-days` | `90` | Masa berlaku sejak dibuat. |

Catatan CLI aktual:
- Key ID = `key_` + prefix (contoh `key_llm_test_a1b2c3d4`), terlihat di `orkestra-admin key list`.
- Key hasil `issue` selalu memiliki `model_allowlist = ["pinned"]`.
- Secret hanya dicetak sekali; DB server hanya menyimpan `HMAC-SHA256(pepper, secret)`.
- `key rotate --id <key_id>` menerbitkan key baru untuk tenant/scope/allowlist yang sama dengan masa berlaku 90 hari **dan env `dev`** (hard-coded), tanpa mencabut key lama (overlap window). Cabut key lama manual dengan `orkestra-admin key revoke --id <key_id>`.
- Revokasi/expiry berlaku seketika → request berikutnya `401`.

#### Format & validasi lokal di aplikasi

```regex
^llm_(dev|test|live)_[0-9a-f]{8}\.[A-Za-z0-9]{43}$
```

- Panjang total 62 karakter (`llm_<env>_` + 8 hex + `.` + 43 base62).
- Saat pengguna menempel key, trim whitespace/newline, validasi regex di lokal sebelum menyimpan. Tolak karakter non-ASCII atau spasi di tengah.
- Simpan di `KeystoreCredentialStore` (lihat `02-room-and-state-design.md`), **bukan Room/DataStore plaintext**. UI hanya menampilkan `key_prefix` (mis. `llm_test_a1b2c3d4`).
- Jangan pernah menaruh key di URL, query, log, crash report, clipboard setelah paste, atau `toString()`.

#### Pengiriman header

```http
Authorization: Bearer llm_test_a1b2c3d4.<secret>
```

- `AuthInterceptor` menambahkan header ini ke **setiap** request ber-scope. Tidak menambahkan `X-API-Key` sekaligus.
- Jika credential tidak ada: gagal lokal (`AppError.NotAuthenticated`) tanpa mengirim request.
- Jika credential ada tetapi ditolak `401`: tandai credential sebagai `INVALID` (bukan dihapus otomatis), hentikan retry, tampilkan aksi ganti key. Jangan retry `401`.
- Key yang hanya punya scope `inference:chat` akan mendapat `403` di `GET /v1/models`; chat tetap berfungsi. Key default dengan kedua scope cocok untuk seluruh fitur.

#### Uji kredensial dari aplikasi

1. `GET /v1/models` → `200` berarti key valid untuk `models:read` dan koneksi sehat.
2. `401` → key salah/kedaluwarsa/dicabut/format salah.
3. `403` → key valid tetapi scope tidak cukup.
4. `429` → key valid tetapi kuota request menit/hari habis (atau menunggu reset).
5. `503` → koneksi ke server OK tetapi model belum siap/sibuk.
6. Timeout/IO → server tidak terjangkau (cek base URL/adb reverse/jaringan).

### 2.2 Mode lanjutan: OIDC/JWT (`auth_mode = jwt | both`)

Orkestra tidak mengeluarkan token. Token diterbitkan identity provider eksternal dan divalidasi server:

| Aspek | Ketentuan server |
|---|---|
| Konfigurasi server | `auth.auth_mode` ∈ `api_key` (default), `jwt`, `both`; `auth.jwt.issuer`, `audience`, `jwks_uri` (wajib `https://`), `allowed_algs` (default `["RS256"]`), `clock_skew_secs` ≤ 30 (default 5). |
| Pemilihan kredensial mode `both` | Credential yang diawali `llm_` diverifikasi sebagai API key; selain itu diverifikasi sebagai JWT. Mode `jwt` menolak API key. |
| Format token | JWS 3 segmen dipisah `.` (tepat 2 titik), ASCII, **≤ 8192 byte**. JWE/5 segmen ditolak. |
| Header wajib | `typ` = `at+jwt` (case-insensitive), `alg` ∈ `allowed_algs`, `kid` wajib. Ditolak bila ada `jwk`, `jku`, `x5u`, `x5c`, `enc`, `zip`, `cty`. Algoritma HMAC (`HS256/384/512`) dan `none` ditolak. |
| Klaim wajib | `iss` persis sama dengan konfigurasi; `aud` string atau array yang memuat audience server; `exp` wajib (dengan skew); `nbf`/`iat` opsional (tidak boleh di masa depan melebihi skew). `typ` juga dapat diperiksa via klaim jika ada. |
| Scope | Klaim `scope` (string dipisah spasi) digabung dengan `scopes` (array string). Scope yang tidak memuat `inference:chat`/`models:read` → `403`. |
| Identitas | `sub` (fallback `client_id`, fallback `jwt-client`) → `key_id = "jwt:<subject>"`; `tenant_id` opsional (default `subject`); `model_allowlist` opsional (default `["pinned"]`). |
| Kuota | Counter memakai `key_id = jwt:<subject>`; semua token untuk subject yang sama berbagi kuota. |
| JWKS | Diambil dari `jwks_uri` server-side; refresh saat `kid` tidak dikenal dibatasi minimal 10 s. |

#### Metadata protected resource

`GET /.well-known/oauth-protected-resource` — publik, hanya `200` pada mode `jwt`/`both`; `404` pada mode `api_key`.

```json
{
  "resource": "http://pinned",
  "authorization_servers": ["https://issuer.example"],
  "audience": ["orkestra-api"],
  "bearer_methods_supported": ["header"],
  "scopes_supported": ["inference:chat", "models:read"],
  "resource_documentation": "https://openai.com/api/"
}
```

**Peringatan:** field `resource` saat ini berformat `http://{model_id}` dan **bukan** base URL API. Jangan dipakai untuk request. Gunakan `authorization_servers`/`audience` sebagai petunjuk konfigurasi; konfigurasikan issuer, audience, token endpoint, dan client ID secara manual di profil. Nilai `audience` pada contoh di atas (`orkestra-api`) bersifat ilustratif: di server, audience JWT adalah **konfigurasi** (default kosong; wajib diisi untuk mode `jwt`/`both`) — jangan hardcode di klien. (Klarifikasi QA 2026-12-29, m1.)

#### Rencana klien Android untuk JWT (opsional, fase lanjut)

- Gunakan Authorization Code + PKCE (AppAuth/Custom Tabs) untuk aplikasi pengguna; client credentials hanya untuk M2M tanpa secret tertanam di APK.
- `CredentialProvider` mengembalikan token yang belum kedaluwarsa; ketika `401` pada mode JWT, lakukan refresh **sekali** (bukan untuk API key), lalu ulang request secara terbatas. Jika refresh gagal → logout/hapus token.
- Simpan access/refresh token di `KeystoreCredentialStore`. Logout menghapus keduanya. `android:allowBackup="false"`.

### 2.3 Matriks status autentikasi/otorisasi

| Kondisi | Status | `error.code` | `error.type` | Catatan |
|---|---|---|---|---|
| Tidak ada header credential | 401 | `invalid_api_key` | `invalid_request_error` | Termasuk credential di query string saja. |
| Key malformed / prefix tidak dikenal / secret salah / expired / revoked / JWT invalid | 401 | `invalid_api_key` | `invalid_request_error` | Pesan selalu `"invalid authentication credentials"`; tidak ada bocoran detail. |
| Scope tidak cukup | 403 | `insufficient_scope` | `invalid_request_error` | Pesan `"insufficient permissions"`. |
| Model chat tidak ada di `model_allowlist` key | 403 | `insufficient_scope` | `invalid_request_error` | Non-streaming JSON; streaming → error event SSE (lihat §6.5). |
| Model tidak dikenal / bukan model pinned | 404 | `not_found` | `invalid_request_error` | Chat JSON; streaming → error event SSE. |
| Resource milik tenant lain (`GET/cancel /v1/responses/{id}`) | 404 | `not_found` | `invalid_request_error` | Sengaja `404`, bukan `403`. |
| Key valid tapi kuota habis | 429 | `rate_limit_exceeded` | `rate_limit_error` | Plus `Retry-After`, `X-RateLimit-Remaining: 0`, `X-RateLimit-Reset`. |

---

## 3. Kuota, Rate Limit, dan Batas

| Batas | Nilai default | Sumber/Perilaku |
|---|---|---|
| Request per menit per key | 60 | Fixed window 60 s (batas menit kalender). **Setiap** request yang lolos auth + scope memesan 1 request, termasuk `GET /v1/models`, `GET /v1/models/{id}`, `GET /v1/responses/{id}`, `POST .../cancel`, embeddings. Request dengan scope salah (`403`) tidak memesan kuota. |
| Token per menit per key | 2.000 | Dicek setelah auth; token aktual dicatat setelah generasi/embedding selesai. |
| Token per hari per key | 50.000 | Window hari kalender (86.400 s). |
| Pencatatan token chat/completions/responses | `usage.total_tokens` (prompt + completion) | Streaming yang dibatalkan/putus mencatat token yang sudah dihasilkan (parsial). |
| Pencatatan token embeddings | `usage.prompt_tokens` | `completion_tokens = 0`. |
| Penyimpanan kuota | In-memory di proses server | **Reset saat server restart**; tidak ada endpoint HTTP untuk membaca sisa kuota token. Satu-satunya info live adalah header `X-RateLimit-*` pada respons ber-scope. |
| Body limit | 262.144 byte | `413` (body plain, biasanya tanpa envelope JSON). |
| Tool limit | Maks 16 tool, tiap `parameters` ≤ 65.536 byte, `type` wajib `"function"` | `400 param=tools`. |
| Stop sequence | Maks 16 string, masing-masing non-empty ≤ 256 byte | `400 param=stop`. |
| Prompt chat | `prompt_tokens < context_window` (default 1024; fixture uji 128) | `400 param=prompt` bila prompt ≥ context window. |
| `max_tokens` | Default 256; hard cap 512 (config); selalu di-clamp ke `min(max_tokens, hard_max_tokens, context_window - prompt_tokens)` | Nilai besar (`u32::MAX`) tidak ditolak, melainkan di-clamp. |
| Embedding | 1..=64 string input; total token ≤ `max_model_len` (default 1024); tiap sequence ≤ `min(max_model_len, max_sequence_len model)`; `dimensions` jika dikirim harus sama dengan dimensi native | `400 param=input` / `param=dimensions`. |
| Admission inference | 1 slot aktif + antrean 4; tunggu slot maks 5 s | Antrean penuh atau tunggu habis → `429 rate_limit_exceeded` dengan `Retry-After: 1`; slot error → `503 model_unavailable`. |
| Generate timeout | 120 s (konfigurasi `limits.generate_timeout_secs`) | Non-streaming chat: `429 rate_limit_exceeded` `Retry-After: 1`. Streaming: frame `event: error` `"generation timeout"` lalu stream ditutup. |

**Aturan klien:**
- Jangan polling `/v1/models` atau `/readyz` agresif; `/v1/models` memakan kuota request, `/readyz` tidak.
- Hormati `Retry-After` (detik) untuk `429`. Untuk `503 engine_overloaded` server mengirim `Retry-After: 5`; untuk `503 model_unavailable` tanpa `Retry-After` gunakan backoff eksponensial ringan (mis. 2 s, 4 s, 8 s, maks 30 s) hanya untuk GET/health atau saat pengguna menekan ulang.
- Jangan retry otomatis POST generasi (`/v1/chat/completions`, `/v1/completions`, `/v1/responses`) — berisiko duplikasi generasi/kuota. Retry hanya atas aksi eksplisit pengguna.
- `POST /v1/responses/{id}/cancel` idempoten; boleh di-retry terbatas saat IO/5xx.

---

## 4. Error Envelope

Semua error domain/handler JSON memakai bentuk OpenAI:

```json
{
  "error": {
    "message": "prompt length must be smaller than the context window",
    "type": "invalid_request_error",
    "param": "prompt",
    "code": "invalid_value"
  }
}
```

Header: `x-request-id`, `cache-control: no-store`, dan `retry-after` bila relevan. `param` boleh `null`.

| Status | `error.code` | `error.type` | `error.param` | Asal / kondisi |
|---|---|---|---|---|
| 400 | `invalid_value` | `invalid_request_error` | sesuai field (`body`, `prompt`, `temperature`, `top_p`, `top_k`, `repetition_penalty`, `stop`, `tools`, `response_format`, `messages`, `input`, `dimensions`, `encoding_format`, `echo`, `stream`, `tool_calls`, `quota`, …) | JSON tidak valid, field tak dikenal, tipe salah, content-array, validasi sampling/budget/tool/schema/stop, `echo=true`, parameter embeddings salah. |
| 401 | `invalid_api_key` | `invalid_request_error` | `null` | Auth gagal (semua variasi). |
| 403 | `insufficient_scope` | `invalid_request_error` | `null` | Scope/allowlist kurang. |
| 404 | `not_found` | `invalid_request_error` | `null` | Model tidak dikenal, response tidak ada/kedaluwarsa/tenant lain. |
| 408 | — | — | — | **Non-envelope** (body kosong) dari middleware timeout 120 s. |
| 413 | — | — | — | **Non-envelope** plain text dari body limit. |
| 429 | `rate_limit_exceeded` | `rate_limit_error` | `null` | Kuota request/token habis, admission penuh/timeout, timeout generate non-stream. Selalu ada `Retry-After` (≥ 1 detik). |
| 500 | `internal_error` | `server_error` | `null` | Pesan generik `"internal server error"`, tanpa path/stack. |
| 503 | `engine_overloaded` | `server_error` | `null` | Antrean/worker penuh saat submit; `Retry-After: 5`. |
| 503 | `model_unavailable` | `server_error` | `null` | Model belum siap, endpoint tidak tersedia di profil ini (mis. chat di profil embed), `/readyz` saat belum siap/saturated, atau shutdown. Tidak selalu ada `Retry-After`. |

**Error mapper Android wajib:**
- Jika `Content-Type` JSON dan body cocok envelope → petakan berdasarkan `status` + `error.code` + `param`.
- Jika body kosong/non-JSON → fallback berdasarkan status (`408` → `Timeout`, `413` → `PayloadTooLarge`, lainnya → `ProtocolError`).
- Pesan `400`/`429`/`503` boleh ditampilkan secukupnya; `401` tampilkan pesan generik + aksi ganti key; `500` tampilkan pesan generik + `x-request-id` untuk dukungan.
- Jangan pernah menampilkan stack trace, path, atau isi prompt di pesan error.

---

## 5. Katalog Endpoint

| # | Method & Path | Auth/Scope | Profil chat | Profil embed | Streaming | Kuota request | Fungsi |
|---|---|---|---|---|---|---|---|
| 1 | `GET /healthz` | publik | ✓ | ✓ | — | tidak | Liveness, body `ok`. |
| 2 | `GET /readyz` | publik | ✓ | ✓ | — | tidak | Readiness model + slot. |
| 3 | `GET /metrics` | publik | ✓ | ✓ | — | tidak | Metrik Prometheus (diagnostik). |
| 4 | `GET /v1/models` | `models:read` | ✓ (`pinned`) | ✓ (`pinned-embed`) | — | ya | Daftar model pinned. |
| 5 | `GET /v1/models/{id}` | `models:read` | ✓ | ✓ | — | ya | Detail model; `404` lainnya. |
| 6 | `POST /v1/chat/completions` | `inference:chat` | ✓ | `503 model_unavailable` | JSON / SSE | ya | Chat completions, tools, structured output. |
| 7 | `POST /v1/completions` | `inference:chat` | ✓ | `503 model_unavailable` | JSON / SSE | ya | Legacy text completion. |
| 8 | `POST /v1/embeddings` | `models:read` | `503 model_unavailable` | ✓ | — | ya | Embeddings (model `pinned-embed`). |
| 9 | `POST /v1/responses` | `inference:chat` | ✓ | `503 model_unavailable` | JSON / SSE | ya | Responses API create. |
| 10 | `GET /v1/responses/{id}` | `inference:chat` | ✓ | `503 model_unavailable`/`404` | — | ya | Ambil response tersimpan (tenant-scoped). |
| 11 | `POST /v1/responses/{id}/cancel` | `inference:chat` | ✓ | `503`/`404` | — | ya | Batalkan response (idempoten). |
| 12 | `GET /.well-known/oauth-protected-resource` | publik | mode `jwt`/`both` | sama | — | tidak | Metadata RFC 9728; `404` mode `api_key`. |

Catatan:
- Profil embed tetap mengekspos route chat/models/responses di router, tetapi layanan yang tidak ada mengembalikan `503 model_unavailable` (atau `404` untuk lookup response). Aplikasi sebaiknya memanggil endpoint sesuai profil.
- `/healthz`, `/readyz`, `/metrics`, `/.well-known/...` tidak memerlukan API key. Jangan mengekspos server secara publik tanpa reverse proxy/auth tambahan karena `/metrics` publik.

---

## 6. Detail Endpoint

### 6.1 `GET /healthz`

- Auth: publik. Respons `200`, `Content-Type: text/plain`, body persis `ok` (tanpa newline).

### 6.2 `GET /readyz`

- Auth: publik.
- `200 application/json`:
  ```json
  { "ready": true, "model": "pinned" }
  ```
  Profil embed: `"model": "pinned-embed"`.
- `503` (envelope error `model_unavailable`) bila readiness false **atau** admission saturated (slot aktif penuh dan antrean penuh). Body error mengikuti §4.

### 6.3 `GET /metrics`

- Auth: publik. `200 text/plain; version=0.0.4` berisi metrik Prometheus dengan nama persis: `requests`, `auth_rejections`, `cancellations`, `prompt_tokens`, `completion_tokens`, `ttft_ms_sum`, `ttft_seconds`, `ttft_seconds_count`, `tpot_seconds`, `prefill_tokens`, `queue_depth`, `kv_cache_utilization`, `rss_bytes`. Hanya untuk layar diagnostik/developer mode.

### 6.4 `GET /v1/models` dan `GET /v1/models/{id}`

- Auth: `models:read`; memesan kuota request.
- `GET /v1/models` → `200`:
  ```json
  {
    "object": "list",
    "data": [
      { "id": "pinned", "object": "model", "created": 0, "owned_by": "orkestra" }
    ]
  }
  ```
  Profil embed: `id: "pinned-embed"`. Hanya satu model (model pinned aktif).
- `GET /v1/models/{id}` → `200` objek model yang sama; ID lain → `404 not_found`.
- `created` selalu `0` (tidak ada timestamp model); jangan andalkan field ini untuk urutan.

### 6.5 `POST /v1/chat/completions`

Auth `inference:chat`; memesan kuota request; admission 1 slot + antrean 4.

#### Request body (JSON, `deny_unknown_fields` di semua level)

| Field | Tipe | Default | Batasan/Perilaku |
|---|---|---|---|
| `model` | string | wajib | Harus sama dengan model pinned (`pinned`) dan ada di `model_allowlist` principal. Model lain → `404`; tidak di allowlist → `403`; streaming: via error event SSE. |
| `messages` | array objek | wajib | `{"role": "...", "content": "...", "tool_call_id": "..."?}`. `role` ∈ `system`, `developer`, `user`, `assistant`, `tool`; `developer` dipetakan ke system oleh chat template. `content` **hanya string** (content-array → `400`). Field lain di message (termasuk `tool_calls`, `name`) ditolak `400`. `tool_call_id` opsional string. |
| `temperature` | number | `1.0` | Finite, `>= 0`. NaN/Inf ditolak `400`. `0` = greedy. |
| `top_p` | number | `1.0` | Finite, `0 < top_p <= 1`. |
| `top_k` | integer\|null | `null` | Bila ada: `1..=vocab_size` (vocab model; angka terlalu besar → `400`). |
| `max_tokens` | integer | `256` | Alias `max_completion_tokens` (kirim salah satu, jangan keduanya). `u32`; di-clamp ke `min(nilai, hard_max_tokens ≤ 512, context_window - prompt_tokens)`. Nilai `u32::MAX` tidak error selama budget cukup. |
| `repetition_penalty` | number | `1.0` | Finite, `> 0`. |
| `seed` | integer\|null | `null` | `u64`; dengan `temperature=0`/seed sama hasil deterministik. |
| `stop` | string \| string[] | `[]` | Maks 16 string, masing-masing non-empty ≤ 256 byte. Stop string tidak ikut dikembalikan. |
| `stream` | boolean | `false` | `true` → SSE. |
| `stream_options` | objek | `null` | Hanya `{"include_usage": bool}`; field lain ditolak. Bila `include_usage=true` dan `stream=true`, satu chunk usage dikirim sebelum `[DONE]`. |
| `response_format` | objek | `null` | `{"type":"json_object"}` atau `{"type":"json_schema","json_schema":{"name":"...","strict":true,"schema":{...}}}`. Lihat batasan strict di bawah. |
| `tools` | array | `[]` | Maks 16; tiap item `{"type":"function","function":{"name":"...","description":"..."?,"parameters":{...},"strict":true?}}`. `type` wajib `"function"`; `parameters` (JSON terserialisasi) ≤ 65.536 byte. |
| `tool_choice` | string \| objek | `null` | `"auto"`, `"none"`, `"required"`, atau objek `{"type":"auto"\|"none"\|"required"}` / `{"type":"function","function":{"name":"..."}}`. String/objek lain → `400`. |

Field yang **tidak didukung** dan akan ditolak `400` karena `deny_unknown_fields`: `n`, `logprobs`, `top_logprobs`, `presence_penalty`, `frequency_penalty`, `logit_bias`, `user`, `parallel_tool_calls`, `metadata`, `service_tier`, `chat_template`, dll. Aplikasi tidak boleh mengirimnya.

**Strict JSON Schema (`response_format.type = "json_schema"` dengan `strict=true`):**
- Root tidak boleh memiliki `anyOf`/`oneOf`.
- Setiap objek (`type: "object"` atau punya `properties`) wajib `additionalProperties: false`.
- Semua properti di `properties` wajib tercantum di `required`.
- Maks 5.000 node, 5.000 properti, kedalaman 10, `enum` ≤ 1.000 nilai.
- Pelanggaran → `400 param=response_format` (JSON non-stream) atau error event SSE (stream).
- `json_object` memakai skema objek longgar (tanpa validasi strict).

**Tool calling — perilaku aktual:**
- `tool_choice = "none"` → tools tidak dimasukkan ke prompt; output berupa chat biasa.
- `tool_choice = "required"` atau `{"type":"function","function":{"name":"X"}}` dengan `tools` tidak kosong → server masuk **tool mode**: teks mentah model diakumulasi dan **tidak** dikirim sebagai `content`; setelah selesai server memancarkan delta `tool_calls` secara inkremental (SSE), lalu `finish_reason: "tool_calls"`.
- `tool_choice` `"auto"` atau tidak diisi → model menjawab seperti chat biasa; server **tidak** memancarkan `tool_calls` di mode ini.
- Pada tool mode, jika argumen akhir bukan JSON valid atau kosong → server mengirim `event: error` (`"invalid request: tool call arguments are not valid JSON"` / `"no tool call arguments generated"`), **tidak** mengirim chunk `finish_reason`, lalu (bila `include_usage`) chunk usage dan `[DONE]`.
- Respons non-streaming (`stream=false`) **tidak** memiliki field `tool_calls` di message; hanya `content`. Untuk memakai tool calling, gunakan streaming.

**Batas prompt/budget:**
- Chat template dirender server-side; `prompt_tokens >= context_window` → `400 param=prompt` `"prompt length must be smaller than the context window"`.
- `max_tokens` efektif tidak dikembalikan di respons; hitung dari `usage` dan konfigurasi yang diketahui.

#### Respons JSON (`stream=false`)

`200 application/json`:

```json
{
  "id": "chatcmpl-18f2c1a3b7d-8",
  "object": "chat.completion",
  "created": 1790000000,
  "model": "pinned",
  "choices": [
    {
      "index": 0,
      "message": { "role": "assistant", "content": "Halo!" },
      "finish_reason": "stop"
    }
  ],
  "usage": { "prompt_tokens": 8, "completion_tokens": 2, "total_tokens": 10 }
}
```

- `choices` selalu berisi satu elemen (`index: 0`).
- `finish_reason` ∈ `"stop"`, `"length"`, `"tool_calls"`, `"cancelled"` (lowercase).
- `usage` selalu ada di JSON; `total_tokens = prompt_tokens + completion_tokens`.
- `created` detik Unix (u64); `id` string opaque.

#### Respons SSE (`stream=true`)

Header `200 text/event-stream`; setiap frame `data: <json>\n\n` (Axum SSE). Urutan normal:

```text
data: {"id":"chatcmpl-18f2c1a3b7d-8","object":"chat.completion.chunk","created":1790000000,"model":"pinned","choices":[{"index":0,"delta":{"role":"assistant","content":"Ha"},"finish_reason":null}]}

data: {"id":"chatcmpl-18f2c1a3b7d-8","object":"chat.completion.chunk","created":1790000000,"model":"pinned","choices":[{"index":0,"delta":{"content":"lo"},"finish_reason":null}]}

data: {"id":"chatcmpl-18f2c1a3b7d-8","object":"chat.completion.chunk","created":1790000000,"model":"pinned","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

data: {"id":"chatcmpl-18f2c1a3b7d-8","object":"chat.completion.chunk","created":1790000000,"model":"pinned","choices":[],"usage":{"prompt_tokens":8,"completion_tokens":2,"total_tokens":10}}

data: [DONE]
```

Ketentuan:
- `id`, `created`, `model` konstan di seluruh chunk.
- Chunk pertama yang membawa konten menyertakan `delta.role = "assistant"`. Tidak ada chunk role terpisah bila tidak ada konten.
- Chunk akhir konten normal memiliki `delta: {}` dan `finish_reason` non-null.
- Chunk usage (`choices: []`, `usage: {...}`) **hanya** dikirim bila `stream_options.include_usage = true`, setelah chunk `finish_reason`, sebelum `[DONE]`.
- `data: [DONE]` selalu menjadi frame terakhir pada penyelesaian normal maupun setelah `event: error` dari validasi prepare.
- Keep-alive berupa komentar SSE (`:_` lines, diawali `:`), harus diabaikan parser.
- **Penting — error validasi pada mode streaming:** jika body JSON valid tetapi gagal validasi di `ChatService` (model salah/allowlist/budget/sampling/tools/response_format), server sudah mengembalikan `200 text/event-stream` lalu mengirim:
  ```text
  event: error
  data: {"error":{"message":"invalid request: ...","type":"server_error","param":null,"code":"stream_error"}}

  data: [DONE]
  ```
  Jadi error validasi tidak selalu berupa HTTP `400`/`403`/`404`. Kode klien wajib memproses `event: error` dan menganggap generasi gagal. (Error auth `401`, scope `403`, kuota `429`, admission `429`/`503`, JSON malformed `400`, dan body limit `413` tetap HTTP non-200 JSON/non-envelope sebelum SSE dimulai.)
- **Error di tengah stream** (`event: error`): pesan dapat berupa `"generation failed"`, `"generation timeout"`, `"detokenization failed"`, atau error tool arguments. Setelah `event: error`, frame berikutnya bisa ada (mis. chunk `finish_reason`/usage) lalu `[DONE]`; klien harus berhenti menganggap teks parsial sebagai jawaban final dan menandai pesan gagal/batal sesuai penyebab.
- **Tool mode SSE** urutan frame:
  ```text
  data: {..."choices":[{"index":0,"delta":{"role":"assistant","tool_calls":[{"index":0,"id":"call_18f2c1a3b7d","type":"function","function":{"name":"get_weather","arguments":""}}]},"finish_reason":null}]}

  data: {..."choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\"city\":"}}]},"finish_reason":null}]}

  data: {..."choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"Jakarta\"}"}}]},"finish_reason":null}]}

  data: {..."choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}

  data: {..."choices":[],"usage":{...}}   # hanya include_usage=true

  data: [DONE]
  ```
  Argumen tool dipecah per ≤16 byte pada batas karakter UTF-8; gabungkan berdasarkan `index` (saat ini selalu `0`). Validasi JSON akhir di klien sebelum eksekusi tool.

#### Pembatalan streaming chat

- Klien menutup koneksi/`EventSource.cancel()` → server mendeteksi kanal SSE putus, membatalkan worker secara kooperatif pada token berikutnya (target < 1 s), membebaskan slot, dan mencatat usage parsial.
- Tidak ada event final `[DONE]` yang dapat diandalkan setelah klien memutus; klien menyimpan teks parsial yang sudah diterima dan menandai `finish_reason = "cancelled"`/status `CANCELLED` secara lokal. Jangan mengarang metrik usage final bila chunk usage belum tiba.

### 6.6 `POST /v1/completions` (legacy)

Auth `inference:chat`; body `deny_unknown_fields`. Diimplementasikan sebagai adapter ke pipeline chat: `prompt` dibungkus menjadi satu pesan `role: "user"`.

#### Request

| Field | Tipe | Default | Catatan |
|---|---|---|---|
| `model` | string | wajib | Model pinned chat. |
| `prompt` | string \| string[] | wajib | Array di-join dengan `"\n"`. |
| `max_tokens` | integer | `256` | Sama dengan chat (clamp). |
| `temperature` | number | `1.0` | Sama dengan chat. |
| `top_p` | number | `1.0` | Sama dengan chat. |
| `top_k` | integer\|null | `null` | Sama dengan chat. |
| `repetition_penalty` | number | `1.0` | Sama dengan chat. |
| `seed` | integer\|null | `null` | Sama dengan chat. |
| `stop` | string \| string[] | `[]` | Sama dengan chat. |
| `stream` | boolean | `false` | SSE `text_completion.chunk`. |
| `echo` | boolean\|null | `null` | `echo: true` → `400 param=echo` `"echo is not supported"`; `false`/null diterima. |

Tidak ada `stream_options`, `tools`, `response_format`, `messages`, `n`, `logprobs` (ditolak `400`).

#### Respons JSON (`stream=false`)

```json
{
  "id": "chatcmpl-18f2c1a3b7d-8",
  "object": "text_completion",
  "created": 1790000000,
  "model": "pinned",
  "choices": [
    { "index": 0, "text": "Halo!", "finish_reason": "stop" }
  ],
  "usage": { "prompt_tokens": 4, "completion_tokens": 2, "total_tokens": 6 }
}
```

#### Streaming SSE (`stream=true`)

Frame `data:` dengan `object: "text_completion.chunk"`:

```text
data: {"id":"...","object":"text_completion.chunk","created":1790000000,"model":"pinned","choices":[{"index":0,"text":"Ha","finish_reason":null}]}

data: {"id":"...","object":"text_completion.chunk","created":1790000000,"model":"pinned","choices":[{"index":0,"text":"lo","finish_reason":null}]}

data: {"id":"...","object":"text_completion.chunk","created":1790000000,"model":"pinned","choices":[{"index":0,"text":"","finish_reason":"stop"}]}

data: [DONE]
```

- Tidak ada chunk usage pada streaming completions (usage internal tidak dikirim); `[DONE]` di akhir.
- Error validasi prepare pada `stream=true` juga datang sebagai `event: error` SSE setelah HTTP `200`, diikuti `[DONE]` (sama seperti chat).
- `finish_reason` bisa `"stop"`, `"length"`, `"cancelled"`.

### 6.7 `POST /v1/embeddings` (profil embed)

Auth `models:read`; hanya berfungsi di profil `embed` (`--profile embed`). Di profil chat → `503 model_unavailable`. Body `deny_unknown_fields`.

#### Request

| Field | Tipe | Default | Batasan |
|---|---|---|---|
| `model` | string | wajib | Harus persis `"pinned-embed"`; nilai lain → `404 not_found`. |
| `input` | string \| string[] | wajib | 1..=64 string; string tunggal diperlakukan sebagai array 1 elemen. Array kosong/lebih dari 64 → `400 param=input`. String kosong? Tetap dikirim ke runtime; hindari di klien. |
| `encoding_format` | string | `"float"` | `"float"` atau `"base64"`; lainnya `400 param=encoding_format`. |
| `dimensions` | integer\|null | `null` | Bila dikirim harus sama dengan dimensi native model (contoh fixture 16); nilai lain/0 → `400 param=dimensions`. Tidak ada matryoshka/truncation. |

Batas token:
- Tiap input dibatasi `min(limits.max_model_len, max_sequence_len model)` token; total token seluruh batch ≤ `limits.max_model_len` (default 1024).
- Melebihi batas → `400 param=input` dengan pesan yang menyebut batas model/token.
- Implementasi saat ini menghitung token embedding per kata + 2 token khusus (`[CLS]`/`[SEP]`) per input; jangan mengasumsikan angka token OpenAI untuk menghitung budget lokal — tampilkan estimasi dan tangani `400`.

#### Respons (`encoding_format="float"`)

```json
{
  "object": "list",
  "data": [
    {
      "object": "embedding",
      "index": 0,
      "embedding": [0.123, -0.456, 0.789, 0.012]
    }
  ],
  "model": "pinned-embed",
  "usage": { "prompt_tokens": 4, "completion_tokens": 0, "total_tokens": 4 }
}
```

- `data` berurutan sesuai input; `index` mulai 0.
- Vektor sudah dinormalisasi L2 (norm ≈ 1.0) oleh service/runtime; tetap tangani vektor nol secara defensif di klien.

#### Respons (`encoding_format="base64"`)

`embedding` berupa **string Base64 standar** (RFC 4648, ada padding) dari byte **little-endian IEEE-754 float32** yang digabung berurutan. Di Kotlin/Android:

```kotlin
val bytes = Base64.decode(base64String, Base64.DEFAULT)
val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
val vec = FloatArray(buf.remaining()).also { buf.get(it) }
```

Byte hasil decode harus sama persis dengan representasi float32 vektor float.

**Catatan:** streaming tidak didukung; tidak ada endpoint list riwayat embedding di server — riwayat bersifat lokal (opt-in) di Room.

### 6.8 `POST /v1/responses`

Auth `inference:chat`; memesan kuota request + admission. Body `deny_unknown_fields` (`ResponseMessage` di dalam `input` array **tidak** memakai `deny_unknown_fields`).

#### Request

| Field | Tipe | Default | Batasan/Perilaku |
|---|---|---|---|
| `input` | string \| array `{role, content}` | wajib | String: tidak boleh kosong setelah trim (`400 param=input`). Array: 1..=256 pesan; `role` case-insensitive `system`/`developer`/`user`/`assistant`/`tool`; `content` string; role lain → `400 param=input`. `tool_call_id` tidak didukung di sini. |
| `model` | string\|null | model server (`pinned`) | Bila diisi dan bukan model aktif → `404 not_found`. |
| `stream` | boolean | `false` | `true` → SSE event Responses API. |
| `store` | boolean | `true` | `true` menyimpan record di server (in-memory, TTL **3600 s**). `false` menghapus record setelah selesai; selama streaming masih bisa di-cancel. |
| `max_output_tokens` | integer\|null | `256` | Diteruskan sebagai `max_tokens` chat; di-clamp ke hard cap/context window. |
| `temperature` | number\|null | `1.0` | Divalidasi seperti chat. |

Tidak ada dukungan `tools`, `response_format`, `top_p`, `stop`, `seed`, `instructions`, `previous_response_id`, `reasoning`, dll. — field tersebut ditolak `400` karena `deny_unknown_fields`.

#### Respons JSON (`stream=false`)

```json
{
  "id": "resp_18f2c1a3b7d_1",
  "object": "response",
  "created_at": 1790000000,
  "status": "completed",
  "model": "pinned",
  "output": [
    {
      "type": "message",
      "role": "assistant",
      "status": "completed",
      "content": [
        { "type": "output_text", "text": "Halo!" }
      ]
    }
  ],
  "usage": { "prompt_tokens": 6, "completion_tokens": 2, "total_tokens": 8 }
}
```

- `status` ∈ `in_progress`, `completed`, `cancelled`, `failed`. Respons HTTP non-stream biasanya `completed`/`cancelled`/`failed`.
- `output` kosong (`[]`) bila tidak ada teks output (mis. gagal sebelum token pertama). `output[0].content[0].text` berisi seluruh teks.
- `usage` dapat `null` bila gagal sebelum usage terbentuk.

#### Streaming SSE (`stream=true`)

Server membuat record (`status: in_progress`) sebelum streaming dan mengirim frame `data:` dengan `type`:

```text
data: {"type":"response.output_text.delta","id":"resp_18f2c1a3b7d_1","delta":"Ha","created_at":1790000000,"model":"pinned"}

data: {"type":"response.output_text.delta","id":"resp_18f2c1a3b7d_1","delta":"lo","created_at":1790000000,"model":"pinned"}

data: {"type":"response.completed","id":"resp_18f2c1a3b7d_1","status":"completed","usage":{"prompt_tokens":6,"completion_tokens":2,"total_tokens":8}}

data: [DONE]
```

- **Tidak ada event `response.created`/`in_progress`**: `id` pertama kali muncul pada event `response.output_text.delta` pertama (atau langsung pada `response.completed`/`response.cancelled` bila model tidak menghasilkan teks).
- Bila dibatalkan lewat endpoint cancel:
  ```text
  data: {"type":"response.cancelled","id":"resp_...","status":"cancelled","usage":null}

  data: [DONE]
  ```
  `usage` dapat berisi usage parsial atau `null` tergantung apakah chunk usage chat internal sudah diterima sebelum cancel.
- Bila error upstream: `event: error` + envelope `{"error":{"message":"...","type":"server_error","param":null,"code":"stream_error"}}`, **tanpa** `response.completed` dan **tanpa** `[DONE]`; koneksi ditutup. Klien harus memperlakukan EOF tanpa `[DONE]` sebagai stream tidak normal/error dan menyinkronkan status lokal.
- Server menyimpan `output_text` dan usage akhir ke record setelah stream selesai; `GET /v1/responses/{id}` dapat mengembalikan status `completed`/`cancelled`/`failed` sesaat setelah stream berakhir (finalisasi di task latar; beri jeda singkat sebelum polling).
- **Pembatalan:** menutup koneksi SSE saja **tidak** dijamin membatalkan task Responses di server; untuk Stop, klien harus memanggil `POST /v1/responses/{id}/cancel` begitu `id` diketahui, lalu menutup stream. Tidak ada mekanisme know id sebelum event pertama; untuk kasus tanpa output, id baru diketahui dari `response.completed` (terlalu lambat untuk cancel).

#### `GET /v1/responses/{id}`

- Auth `inference:chat`. Tenant diambil dari principal.
- `200` → objek respons yang sama dengan bentuk JSON di atas (status dapat `in_progress`, `completed`, `cancelled`, `failed`).
- `404 not_found` bila ID tidak ada, sudah kedaluwarsa (TTL 3600 s sejak dibuat), milik tenant lain, atau `store=false` setelah selesai, atau server restart (store in-memory).

#### `POST /v1/responses/{id}/cancel`

- Auth `inference:chat`. Body request diabaikan (boleh kosong/`{}`).
- Idempoten: memanggil berulang pada record yang sama tetap `200`.
- Mengubah status `in_progress` → `cancelled` dan membatalkan worker; record yang sudah `completed` dikembalikan apa adanya (status tetap `completed`, token cancel diset tetapi tidak mengubah hasil).
- `404 not_found` bila ID tidak ada/kedaluwarsa/tenant lain.

### 6.9 `GET /.well-known/oauth-protected-resource`

Lihat §2.2. Publik, tanpa kuota. `404` (body kosong) pada mode `api_key`.

---

## 7. Kontrak Klien SSE (Wajib Dipenuhi Android)

Parser SSE harus mematuhi spesifikasi `text/event-stream`:

1. Pisahkan event berdasarkan baris kosong (`\n\n` atau `\r\n\r\n`; normalisasi CRLF). Baris dapat tiba terpecah di tengah jaringan/UTF-8 — buffer byte mentah, decode UTF-8 setelah baris lengkap; **jangan** memotong karakter multi-byte per chunk.
2. Abaikan baris komentar (diawali `:`), termasuk keep-alive 10 s. Abaikan field `id:`, `retry:` yang tidak dipakai.
3. Kumpulkan `event:` (default `"message"`) dan satu atau lebih `data:` (gabung dengan `\n`).
4. Jika `event == "error"` → parse `data` sebagai envelope error (`code` biasanya `stream_error`), emit `AppError.StreamError(message)`, hentikan pemrosesan sebagai sukses.
5. Jika `data == "[DONE]"` → stream selesai normal; tutup koneksi.
6. Selain itu parse `data` sebagai JSON:
   - `/v1/chat/completions`: objek `chat.completion.chunk` (`choices[].delta.content`, `choices[].delta.tool_calls[]`, `choices[].finish_reason`, `usage` pada chunk `choices: []`).
   - `/v1/completions`: `text_completion.chunk` (`choices[].text`, `finish_reason`).
   - `/v1/responses`: `type` ∈ `response.output_text.delta` / `response.completed` / `response.cancelled`.
   - JSON tidak valid → `ProtocolError`; jangan tampilkan sebagai konten.
7. **EOF tanpa `[DONE]`** (kecuali koneksi diputus oleh pengguna / Stop): tandai `Interrupted`/`ProtocolError`; untuk chat/completions server normal selalu mengirim `[DONE]`; untuk Responses error branch bisa EOF tanpa `[DONE]`.
8. **Tanpa retry otomatis** `POST` generasi. Reconnect tidak didukung (tidak ada resume); pengguna harus mengirim ulang secara eksplisit.
9. Batasi buffer teks (mis. maks 1 MiB per respons lokal atau sesuai kebijakan) dan terapkan backpressure: persistensi Room di-throttle 150–250 ms, bukan per token.
10. Watchdog:
    - read timeout OkHttp ≥ 30 s (keep-alive 10 s);
    - tidak ada `callTimeout` total untuk SSE, tetapi watchdog inaktivitas aplikasi (mis. 30–45 s tanpa frame/keep-alive) boleh menutup koneksi sebagai `Timeout`;
    - watchdog keseluruhan 130 s (server generate timeout 120 s) untuk chat/completions; untuk Responses mengandalkan `response.completed`/`cancelled`/`error` dan batas 120 s server.
11. Saat pengguna menekan Stop:
    - chat/completions: cancel call OkHttp (`EventSource.cancel()`), simpan teks parsial, status lokal `cancelled`.
    - responses: kirim `POST /v1/responses/{id}/cancel` (jika id sudah ada), lalu tutup stream; jika id belum ada, tutup stream dan tandai `cancelled` lokal; jelaskan batasan bahwa worker server mungkin tetap selesai di latar (terlihat via GET bila store=true).
12. `Authorization` header wajib ada di request SSE; jangan menaruh token di query (EventSource browser tidak dipakai; gunakan OkHttp `EventSource.Factory` yang mendukung header).

---

## 8. Celah Kontrak & Perilaku yang Wajib Ditangani Klien

| # | Perilaku server aktual | Penanganan di Android |
|---|---|---|
| 1 | Validasi chat streaming (model/budget/sampling/tools/schema) terjadi setelah HTTP `200` → `event: error` SSE, bukan HTTP 400/403/404. | Parser SSE memproses `event: error` sebagai kegagalan; UI menampilkan pesan error dan tidak menyimpan pesan sebagai jawaban sukses. Validasi lokal sebelum kirim tetap dilakukan di use case. |
| 2 | `413` (body limit) dan `408` (middleware timeout) bukan envelope JSON. | Error mapper fallback berdasarkan status; body kosong/teks tidak boleh membuat crash parser JSON. |
| 3 | `x-request-id` pada respons error envelope dapat bernilai `-` (tidak diberi ID request asli oleh handler). | Jangan bergantung pada nilainya untuk korelasi; tampilkan bila bukan `-`, dan gunakan log lokal (tanpa prompt/key) untuk debugging. |
| 4 | `/v1/responses` streaming tidak mengirim event `created`; `id` baru muncul di event pertama yang membawa konten. | Simpan `id` begitu muncul; tombol Stop sebelum id diketahui hanya menutup stream dan menandai lokal. Jangan menampilkan tombol cancel server-side sebelum id ada. |
| 5 | Menutup koneksi `/v1/responses` streaming tidak otomatis membatalkan task server (hanya cancel endpoint yang melakukannya). | Panggil endpoint cancel saat Stop; setelah selesai, lakukan `GET /v1/responses/{id}` untuk rekonsiliasi bila perlu. |
| 6 | Request `messages` chat menolak field `tool_calls` pada pesan assistant (`deny_unknown_fields`). | Riwayat tool call disimpan di Room (`tool_calls`), tetapi saat mengirim ulang riwayat ke server, kirim hanya `role`/`content`/`tool_call_id`; hasil tool dikirim sebagai pesan `role: "tool"` dengan `tool_call_id`. Jangan mengirim `tool_calls` di request chat. |
| 7 | Tool calling hanya memancarkan `tool_calls` pada streaming dengan `tool_choice` `required`/bentuk `function`; respons JSON hanya `content`. | UI tool calling selalu memakai `stream=true`; non-streaming ditampilkan sebagai teks biasa. |
| 8 | Pada tool mode, jika argumen tool bukan JSON valid, server mengirim `event: error`, **melewati** chunk `finish_reason`, lalu (bila `include_usage=true`) chunk usage dan `[DONE]`. | Hanya jalankan tool bila argumen berhasil di-parse JSON **dan** tidak ada `event: error`; jika error, tandai tool call gagal dan jangan anggap respons selesai normal. |
| 9 | `usage` dapat `null` pada respons `/v1/responses` (gagal sebelum usage) dan chunk usage streaming chat tidak ada bila `include_usage=false`. | Jangan menampilkan angka 0 sebagai usage final; tandai "tidak tersedia"/parsial. Usage lokal hanya dari nilai yang benar-benar diterima. |
| 10 | `GET /v1/models` & `/v1/responses/{id}` memesan kuota request (60/menit). | Cache daftar model di Room; refresh manual/hemat. Jangan polling GET responses cepat-cepat; gunakan interval ≥ 1 s dengan batas percobaan. |
| 11 | Kuota disimpan in-memory; restart server mengosongkan counter; tidak ada endpoint baca sisa kuota token. | Tampilkan kuota sebagai informasi dari header respons (`X-RateLimit-*`) + perkiraan lokal dari usage Room, beri label perkiraan. Jangan mengandalkan angka persisten. |
| 12 | Profil chat dan embed adalah dua server terpisah; model ID berbeda (`pinned` vs `pinned-embed`); endpoint chat di profil embed `503` dan embeddings di profil chat `503`. | `ServerProfile` punya `chatBaseUrl` + `embedBaseUrl`; repository memilih base URL sesuai fitur; UI menonaktifkan fitur embeddings bila `embedBaseUrl` kosong. |
| 13 | `/v1/models` di profil embed hanya berisi `pinned-embed`; embeddings handler menolak model selain `pinned-embed` dengan `404`. | Simpan model default per profil; jangan hardcode `pinned` untuk embeddings. |
| 14 | `dimensions` embeddings harus native; tidak ada truncation. | Tampilkan dimensi native dari hasil pertama/pengaturan profil; tolak input dimensions lain di UI. |
| 15 | Embedding token count internal tidak sama dengan tokenizer LLM; `usage.prompt_tokens` tidak mengungkap dimensi tersembunyi. | Hitung budget lokal secara konservatif (jumlah kata/karakter) dan tangani `400 param=input` dari server. |
| 16 | Request dengan `n`, `logprobs`, `logit_bias`, `presence_penalty`, `frequency_penalty`, `parallel_tool_calls` ditolak `400`. | DTO request hanya memuat subset yang didukung server; jangan gunakan DTO OpenAI penuh. |
| 17 | `model` di `/v1/responses` opsional; jika dikirim harus sama dengan model aktif. | Kirim model dari `GET /v1/models` atau omit; jangan kirim string lain. |
| 18 | `POST /v1/completions` streaming tidak mengirim usage; `completions` juga tidak mendukung tools/structured output. | UI completions hanya menampilkan teks; usage tidak tersedia di streaming. |
| 19 | `model_allowlist` key hasil CLI selalu `["pinned"]`; embeddings tidak memeriksa allowlist tetapi butuh scope `models:read`; key JWT default allowlist `["pinned"]`. | Jangan berasumsi allowlist mengatur embeddings; tampilkan error 403/404 apa adanya. |
| 20 | Tidak ada endpoint admin HTTP (issue/rotate/revoke key, fetch/verify model) dan tidak ada login/registrasi. | Layar Connections hanya menempel key dari CLI dan menampilkan instruksi perintah `orkestra-admin`; tidak ada form manajemen key server. |
| 21 | `orkestra-admin key rotate` membuat key baru dengan env `dev` dan masa 90 hari, tanpa mencabut key lama. | Panduan rotasi: buat key baru → uji → aktifkan di aplikasi → operator revoke key lama via CLI. |
| 22 | Server bind loopback; akses perangkat butuh emulator `10.0.2.2`, `adb reverse`, atau tunnel/reverse proxy. | Validasi base URL; debug boleh HTTP ke host lokal yang diizinkan network security config; release wajib HTTPS. |
| 23 | TLS opsional di server (`APP_TLS_CERT`/`APP_TLS_KEY`). | Gunakan `https://` bila server TLS; jangan pernah menonaktifkan verifikasi sertifikat di release; opsional certificate pinning per deployment. |
| 24 | `/metrics` publik tanpa auth di port yang sama. | Hanya tampilkan di diagnostik/developer mode; jangan diaktifkan di build release atau tampilkan peringatan keamanan. |
| 25 | Error 401 tidak membedakan key unknown/expired/revoked; cross-tenant 404. | Tampilkan pesan seragam dan panduan operator; jangan mencoba menebak alasan dari server. |

---

## 9. Contoh cURL (Smoke Test Kontrak)

Ganti `BASE`, `EMBED`, dan `KEY` sesuai lingkungan. Untuk perangkat fisik, gunakan `adb reverse tcp:3000 tcp:3000` lalu `BASE=http://127.0.0.1:3000`.

```bash
BASE=http://127.0.0.1:3000
EMBED=http://127.0.0.1:3001
KEY='llm_test_a1b2c3d4.<secret>'

# Health & auth
curl -sS "$BASE/healthz"                       # ok
curl -sS "$BASE/readyz"                        # {"ready":true,"model":"pinned"}
curl -sS -H "Authorization: Bearer $KEY" "$BASE/v1/models"

# Chat JSON
curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"model":"pinned","messages":[{"role":"user","content":"hi"}],"max_tokens":8}' \
  "$BASE/v1/chat/completions"

# Chat SSE + usage
curl -sS -N -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"model":"pinned","messages":[{"role":"user","content":"hi"}],"max_tokens":8,"stream":true,"stream_options":{"include_usage":true}}' \
  "$BASE/v1/chat/completions"

# Tool call SSE (required)
curl -sS -N -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"model":"pinned","messages":[{"role":"user","content":"weather in Jakarta?"}],"stream":true,"tools":[{"type":"function","function":{"name":"get_weather","parameters":{"type":"object","properties":{"city":{"type":"string"}},"required":["city"],"additionalProperties":false}}}],"tool_choice":"required"}' \
  "$BASE/v1/chat/completions"

# Legacy completion
curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"model":"pinned","prompt":"hello","max_tokens":4}' \
  "$BASE/v1/completions"

# Responses create → get → cancel
RESP=$(curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"input":"hello","max_output_tokens":4}' "$BASE/v1/responses")
ID=$(printf '%s' "$RESP" | sed -n 's/.*"id":"\([^"]*\)".*/\1/p')
curl -sS -H "Authorization: Bearer $KEY" "$BASE/v1/responses/$ID"
curl -sS -X POST -H "Authorization: Bearer $KEY" "$BASE/v1/responses/$ID/cancel"

# Embeddings (profil embed)
curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"model":"pinned-embed","input":["hello world","goodbye"],"encoding_format":"base64"}' \
  "$EMBED/v1/embeddings"
```

---

## 10. Pemetaan ke DTO Android

Saran penamaan DTO `kotlinx.serialization` (di modul `core:network`):

| Endpoint | Request DTO | Response DTO |
|---|---|---|
| `/v1/models` | — | `ModelsListResponse(object, data: List<ModelDto>)` |
| `/v1/chat/completions` | `ChatCompletionRequest` (semua field opsional punya default sesuai server) | `ChatCompletionResponse` / `ChatCompletionChunk` |
| `/v1/completions` | `CompletionRequest` | `TextCompletionResponse` / `TextCompletionChunk` |
| `/v1/embeddings` | `EmbeddingsRequest` (`input` polymorphic string/array atau custom serializer) | `EmbeddingsResponse` |
| `/v1/responses` | `CreateResponseRequest` | `ResponseDto` / SSE `ResponseStreamEvent` (polymorphic by `type`) |
| `/v1/responses/{id}/cancel` | body kosong | `ResponseDto` |
| `/.well-known/...` | — | `ProtectedResourceMetadata` |
| Error | — | `ErrorEnvelope(error: ErrorBody)` |

Aturan DTO:
- `Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = false }` — toleran field baru di respons, tetapi request tidak mengirim field yang tidak dikenal server.
- Semua DTO request memakai nilai default server (`temperature = 1.0f`, `top_p = 1.0f`, `max_tokens = 256`, `repetitionPenalty = 1.0f`, `stream = false`, `store = true`) dan hanya menyerialisasi field yang diisi bila `encodeDefaults = false`; jangan mengirim `null` eksplisit untuk field yang ditolak.
- Untuk `stop` dan `input` (string atau array), gunakan serializer polymorphic (`JsonElement`/custom `KSerializer`) agar bentuk string/array sama-sama valid.
- `temperature`/`top_p`/`repetition_penalty` gunakan `Float`/`Double`; NaN/Inf tetap harus dicegah di validasi use case sebelum serialisasi (JSON tidak mengenal NaN).
- `FinishReason` sebagai enum dengan fallback unknown (server dapat menambah nilai di masa depan).

Kontrak ini harus dicerminkan oleh fixture MockWebServer dan test kontrak di proyek Android repository ini (lihat `03-external-project-roadmap.md`).
