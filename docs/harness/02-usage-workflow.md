# Workflow Penggunaan End-to-End — AI LLM API Provider (orkestra)

> Tanggal: 2026-12-28
> Bahasa: Indonesia; identifier/perintah/kode: Inggris.
> Lingkungan acuan: WSL2 Arch Linux, working directory `/root/rustopia/orkestra`, toolchain Rust `1.100.1` (pinned di `rust-toolchain.toml`), CPU-only (Candle CPU).
> Repository: `/root/rustopia/orkestra` (diakses dari Windows sebagai `\\wsl.localhost\archlinux\root\rustopia\orkestra`).

Dokumen ini adalah panduan praktis **dari nol sampai server siap dipakai dan teruji**, disusun berdasarkan implementasi aktual dan hasil pengujian nyata:

- `docs/harness/01-acceptance-report.md` — laporan penerimaan M0–M7.
- `docs/harness/qa-e2e-output.txt` — log QA end-to-end terbaru (`PASS=159`, `FAIL=0`, `KNOWN_DEVIATIONS=9`, exit code `0`).
- `docs/harness/eval-output.txt` — output `scripts/eval.sh` (`EVAL PASS`).

> **Penting:** semua perintah build, test, dan server dijalankan **di dalam WSL** pada `/root/rustopia/orkestra`, bukan lewat UNC path Windows. Jalankan dari root repository agar path relatif (`config/...`, `tests/fixtures/...`) bekerja.

---

## 0. Ringkasan Arsitektur & Endpoint

| Komponen | Keterangan |
|---|---|
| Workspace | Cargo workspace hexagonal: `domain` → `application` ← adapter (`tokenizer`, `candle-engine`, `auth`, `http`, `telemetry`, `config`) ← `server`, plus CLI `orkestra-admin`. |
| Model runtime | Satu model pinned saat startup, satu dedicated OS thread inference, KV cache per-request, 1 slot aktif + antrean FIFO `queue_capacity=4`, timeout generate `120 s`. |
| Backend | `candle-core` / `candle-transformers` CPU (`default-features = false`), `-C target-cpu=native`. Tanpa CUDA/Metal/ROCm. |
| Model ID | `pinned` untuk profil chat (`--profile chat`, default), `pinned-embed` untuk profil embeddings (`--profile embed`). |
| Auth | API key `llm_<env>_<8-hex>.<43 base62>`, disimpan sebagai `HMAC-SHA256(pepper, secret)` di SQLite; verifikasi constant-time. Default bind `127.0.0.1:3000`. |
| Model format | Hanya `.gguf` / `.safetensors` dengan SHA-256 pinned. File `.pt`/`.pth`/`.npz` ditolak. |
| Profil | `chat` (default): `/v1/chat/completions`, `/v1/completions`, `/v1/responses`, `/v1/models`. `embed`: `/v1/embeddings`, `/v1/models`. Server chat dan embed dijalankan terpisah (tidak resident bersamaan). |

### Daftar endpoint

| Endpoint | Scope wajib | Profil | Catatan |
|---|---|---|---|
| `GET /healthz` | — | chat & embed | Body `ok`. |
| `GET /readyz` | — | chat & embed | `{"ready":true,"model":"pinned"}` (chat) atau model `pinned-embed` (embed); `503` bila belum siap / slot saturated. |
| `GET /metrics` | — (tanpa auth) | chat & embed | Prometheus text; lihat §13 dan deviasi #1. |
| `GET /v1/models` | `models:read` | chat | Hanya model pinned. |
| `GET /v1/models/{id}` | `models:read` | chat | `404` untuk ID lain. |
| `POST /v1/chat/completions` | `inference:chat` | chat | JSON atau SSE (`stream=true`). |
| `POST /v1/completions` | `inference:chat` | chat | Legacy text completion, JSON atau SSE. |
| `POST /v1/responses` | `inference:chat` | chat | JSON atau SSE; `store` default `true`. |
| `GET /v1/responses/{id}` | `inference:chat` | chat | Tenant-scoped; tenant lain → `404`. |
| `POST /v1/responses/{id}/cancel` | `inference:chat` | chat | Idempoten. |
| `POST /v1/embeddings` | `models:read` | embed | `model` harus `pinned-embed`. |
| `GET /.well-known/oauth-protected-resource` | — | chat/embed | `404` pada mode `api_key`; metadata RFC 9728 pada mode `jwt`/`both`. |

---

## 1. Prasyarat & Verifikasi Host

Jalankan di WSL (bash):

```bash
cd /root/rustopia/orkestra
grep -m1 flags /proc/cpuinfo     # AVX2/AVX-512 tersedia
free -h                          # cek RAM WSL
df -h /root
rustc --version                  # harus 1.100.1 sesuai rust-toolchain.toml
cargo --version
```

Pastikan tersedia juga: `curl`, `python3`, `sha256sum`, dan (opsional) `cargo-audit`, `cargo-deny`, `cargo-geiger`.

**Batas host yang harus dihormati:**

- RAM WSL 3,7 GiB → RSS server dijaga ≤ 2,2 GiB (`memory_budget_bytes=2_306_867_200`).
- `max_model_len` default 1024, `max_tokens` default 256, `hard_max_tokens` ≤ 512, body limit 256 KiB.
- Server **menolak** bind non-loopback (mis. `0.0.0.0`) saat validasi config.

---

## 2. Build & Gate Verifikasi

Dari `/root/rustopia/orkestra`:

```bash
# Build binary yang dibutuhkan
cargo build --locked -p server --bin server -p orkestra-admin --bin orkestra-admin

# Gate verifikasi lengkap (fmt, clippy -D warnings, test workspace, audit, deny, geiger opsional)
bash scripts/verify.sh

# Evaluasi host baseline terhadap fixture tiny-random (otomatis membuat API key via admin CLI)
bash scripts/eval.sh
```

Hasil acuan nyata (lihat `docs/harness/01-acceptance-report.md` dan `docs/harness/eval-output.txt`):

- `verify.sh` PASS: 153 test workspace lulus, `cargo audit` tanpa advisory (2 allowed warnings: `fxhash`, `paste` unmaintained), `cargo deny check -A duplicate` OK.
- `eval.sh` PASS: SSE `U+FFFD: 0`, usage chunk ada, `[DONE]` ada, RSS ≈ 35 MiB, `EVAL PASS`.

---

## 3. Konfigurasi (Environment Variables)

Mekanisme config (`figment`): **defaults di kode → `config/default.toml` (saat ini hanya komentar) → `config/config.toml` (opsional) → env `APP_*` dengan pemisah nested `__` → CLI server**. CLI `--profile` selalu menimpa nilai config/env (default CLI `chat`), jadi untuk profil embed gunakan flag `--profile embed` (bukan `APP_PROFILE`).

### 3.1 Variabel utama

| Env / CLI | Default | Keterangan |
|---|---|---|
| `APP_AUTH_PEPPER` | — (wajib) | Pepper HMAC untuk API key. Server & `orkestra-admin` gagal cepat tanpa ini. |
| `APP_AUTH_PEPPER_FILE` | — | Alternatif file berisi pepper (di-trim). Jika keduanya ada, `resolve_pepper` membaca file saat `APP_AUTH_PEPPER` kosong; `orkestra-admin` memprioritaskan file. |
| `APP_DB_URL` | `sqlite://keys.sqlite` | Lokasi SQLite key store. Harus sama antara `orkestra-admin` dan `server`. |
| `APP_MODEL__PATH` | `models/pinned.gguf` | Path file model; file harus ada. Tokenizer dicari di direktori yang sama (`tokenizer.json`, `tokenizer_config.json`). |
| `APP_MODEL__SHA256` | `""` | SHA-256 hex pinned; ketidakcocokan → server gagal `DigestMismatch`. |
| `APP_MODEL__CONTEXT_WINDOW` | `1024` | Context window model (fixture QA: `128` chat, `64` embed). |
| `APP_MODEL__FORMAT` | `Gguf` | `Gguf` atau `Safetensors` (fixture memakai `Safetensors`). |
| `APP_LIMITS__MAX_MODEL_LEN` | `1024` | Batas prompt token; juga `max_input_tokens` untuk embeddings. Set `64` pada fixture tiny-bert (posisi maksimum 64). |
| `APP_LIMITS__MAX_TOKENS` | `256` | Default `max_tokens` request. |
| `APP_LIMITS__HARD_MAX_TOKENS` | `512` | Cap keras; `max_tokens ≤ hard_max_tokens ≤ 512`. |
| `APP_LIMITS__QUEUE_CAPACITY` | `4` | Kapasitas antrean admission. |
| `APP_LIMITS__GENERATE_TIMEOUT_SECS` | `120` | Timeout generate/request. |
| `APP_LIMITS__BODY_LIMIT_BYTES` | `262144` | Body limit 256 KiB (lebih dari ini → HTTP 413). |
| `APP_LIMITS__MEMORY_BUDGET_BYTES` | `2306867200` | Batas RSS host 2,15 GiB; nilai lebih besar ditolak. |
| `APP_TELEMETRY__JSON_LOGS` | `true` | Log tracing terstruktur JSON. |
| `APP_TLS_CERT`, `APP_TLS_KEY` | — | Opsional; keduanya harus diisi atau server gagal start. |
| `APP_AUTH__AUTH_MODE` | `api_key` | `api_key` \| `jwt` \| `both`. |
| `APP_AUTH__JWT__ISSUER`, `...__AUDIENCE`, `...__JWKS_URI`, `...__ALLOWED_ALGS`, `...__CLOCK_SKEW_SECS` | — / `RS256` / `5` | Wajib untuk mode `jwt`/`both`: issuer, audience, `jwks_uri` harus `https://`, `clock_skew_secs ≤ 30`, algs tidak kosong. |
| `--bind <addr>` | `127.0.0.1:3000` | Harus loopback. |
| `--model <path>` | — | Override `model.path`. |
| `--max-tokens <n>` | — | Override `limits.max_tokens`. |
| `--profile chat\|embed` | `chat` | Memilih wiring layanan. |

### 3.2 Profil chat fixture (dipakai QA)

```bash
export APP_AUTH_PEPPER="dev-pepper-$(date +%s)"   # jangan pakai di produksi
export APP_DB_URL="sqlite://keys.sqlite"
export APP_MODEL__PATH="tests/fixtures/tiny-random.safetensors"
export APP_MODEL__SHA256="$(sha256sum tests/fixtures/tiny-random.safetensors | cut -d' ' -f1)"
export APP_MODEL__CONTEXT_WINDOW=128
export APP_MODEL__FORMAT=Safetensors
export APP_LIMITS__HARD_MAX_TOKENS=64
export APP_LIMITS__MAX_TOKENS=16
```

### 3.3 Profil embed fixture

```bash
export APP_MODEL__PATH="tests/fixtures/embed/tiny-bert.safetensors"
export APP_MODEL__SHA256="$(sha256sum tests/fixtures/embed/tiny-bert.safetensors | cut -d' ' -f1)"
export APP_MODEL__CONTEXT_WINDOW=64
export APP_LIMITS__MAX_MODEL_LEN=64    # samakan dengan max_position_embeddings tiny-bert
export APP_LIMITS__HARD_MAX_TOKENS=64
export APP_LIMITS__MAX_TOKENS=16
```

> Tokenizer chat dicari relatif terhadap `APP_MODEL__PATH`: `tests/fixtures/tokenizer.json` dan `tests/fixtures/tokenizer_config.json`. Embedding membaca `tests/fixtures/embed/config.json` (tersembunyi 16, `max_position_embeddings=64`).

### 3.4 Validasi fail-fast yang diuji

| Kondisi | Hasil |
|---|---|
| Pepper tidak diset | server `Error: Config(MissingPepper)`; admin `error: set APP_AUTH_PEPPER or APP_AUTH_PEPPER_FILE` |
| SHA-256 model salah | server `Error: Model(DigestMismatch)` |
| Bind `0.0.0.0` | error validasi mengandung `loopback` |
| `max_tokens > hard_max_tokens` atau `hard_max_tokens > 512` | error `InvalidLimits` |
| `max_model_len == 0` / `queue_capacity == 0` | error `InvalidLimits` |
| `memory_budget_bytes > 2_306_867_200` | error `InvalidLimits` |
| Path model tidak ada | `MissingModel` |
| Mode JWT tidak lengkap / `jwks_uri` bukan `https://` | `InvalidLimits` |
| Hanya satu dari `APP_TLS_CERT` / `APP_TLS_KEY` diset | server gagal start (`Tls`) |

---

## 4. Verifikasi Artefak Model

### 4.1 Verifikasi file lokal (digunakan sebelum server start)

```bash
SHA="$(sha256sum tests/fixtures/tiny-random.safetensors | cut -d' ' -f1)"
./target/debug/orkestra-admin model verify \
  --path tests/fixtures/tiny-random.safetensors \
  --sha256 "$SHA"
# Output sukses: ok tests/fixtures/tiny-random.safetensors (<sha>)
```

Mismatch menghasilkan exit non-zero dan `error: artifact digest mismatch`.

### 4.2 `model fetch` dan aturan SSRF

`orkestra-admin model fetch` memakai guard SSRF (`crates/auth/src/ssrf.rs`):

- **Hanya** skema `hub://<repo>@<commit>/<filename>`; URL `http(s)://`, `file://`, IP loopback/privat/link-local/IMDS, IPv4-mapped IPv6, NAT64 ditolak → `error: SSRF guard: URL scheme or host is not allowed`.
- `rev` harus **commit SHA 40 heksadesimal** (bukan `main`) → `error: SSRF guard: model revision must be a pinned 40-hex commit SHA`.
- Repo yang diizinkan hanya `Qwen/Qwen2.5-0.5B-Instruct` dan `sentence-transformers/all-MiniLM-L6-v2`.
- Nama file hanya `.gguf` atau `.safetensors`, tanpa path traversal/karakter kontrol; `.pt`/`.pth`/`.npz` ditolak → `error: SSRF guard: artifact filename is not allowed`.

Fetch bersifat **offline/staged**: file harus sudah ditempatkan di
`models/cache/<repo dengan '/' diganti '__'>/<rev>/<filename>`, lalu:

```bash
./target/debug/orkestra-admin model fetch \
  --url hub://Qwen/Qwen2.5-0.5B-Instruct@<40-hex-rev>/model-q4_k_m.gguf \
  --dest models/pinned.gguf \
  --sha256 <sha256-hex>
# Output sukses: verified <rev> -> models/pinned.gguf (<digest>)
```

### 4.3 Model produksi (kelas ≤1B, quantized)

Untuk penggunaan nyata (bukan fixture), siapkan model GGUF/safetensors ≤ ±1 GiB, catat SHA-256-nya, lalu arahkan `APP_MODEL__PATH`, `APP_MODEL__FORMAT`, `APP_MODEL__CONTEXT_WINDOW` sesuai model. Untuk embedding gunakan `sentence-transformers/all-MiniLM-L6-v2` (safetensors) dengan `--profile embed`.

---

## 5. Inisialisasi Database & API Key (`orkestra-admin`)

Semua operasi manajemen key dilakukan via CLI, **bukan** HTTP admin route. Gunakan `APP_AUTH_PEPPER` dan `APP_DB_URL` yang sama dengan server.

### 5.1 Menerbitkan key

```bash
export APP_AUTH_PEPPER="dev-pepper-pilih-sendiri"
export APP_DB_URL="sqlite://keys.sqlite"

./target/debug/orkestra-admin key issue \
  --env test \
  --tenant tim-a \
  --scopes inference:chat,models:read \
  --expires-days 90
```

- Output berisi **API key lengkap satu kali** (simpan di secret manager / variabel shell):
  `llm_test_<8-hex>.<43 base62>`. Secret tidak bisa dipulihkan lagi dari DB (DB hanya menyimpan digest HMAC).
- `--env` hanya menerima `dev`, `test`, `live` (nilai lain seperti `prod` ditolak).
- ID key = `key_<prefix>` (mis. prefix `llm_test_ab12cd34` → ID `key_llm_test_ab12cd34`).
- `model_allowlist` selalu diisi `["pinned"]` oleh CLI (dipakai pemeriksaan allowlist chat).
- Kuota default per key: 60 req/menit, 2000 token/menit, 50.000 token/hari, `rate_tier=default`.

Contoh menangkap key ke variabel:

```bash
KEY_LINE="$(./target/debug/orkestra-admin key issue --env test --tenant tim-a)"
KEY="$(printf '%s\n' "$KEY_LINE" | grep -oE 'llm_(dev|test|live)_[0-9a-f]{8}\.[A-Za-z0-9]{43}' | head -1)"
echo "prefix: ${KEY%%.*}"
```

### 5.2 Melihat daftar key

```bash
./target/debug/orkestra-admin key list
# Format: <id> <key_prefix> <tenant> scopes=<csv> revoked=<true|false>
```

### 5.3 Rotasi dengan overlap window

```bash
./target/debug/orkestra-admin key rotate --id key_llm_test_<8hex>
```

- Menerbitkan key **baru** (env selalu `dev`, mewarisi tenant/scopes/allowlist, expiry 90 hari) dan mencetak key baru satu kali.
- Key lama **tetap aktif** sampai di-revoke (overlap): lakukan cutover klien ke key baru, lalu revoke key lama.
- ID tidak dikenal → error non-zero.

### 5.4 Revokasi

```bash
./target/debug/orkestra-admin key revoke --id key_llm_test_<8hex>
# Output: revoked <id>
```

Revokasi langsung berlaku pada request berikutnya (dibaca dari SQLite saat verifikasi; diuji di QA: key yang di-revoke saat runtime langsung `401`).

### 5.5 Key dengan scope terbatas / kedaluwarsa (untuk uji RBAC)

```bash
# Hanya boleh membaca model (tidak boleh chat)
./target/debug/orkestra-admin key issue --env test --tenant tim-b --scopes models:read

# Key kedaluwarsa (expires_at di masa lalu)
./target/debug/orkestra-admin key issue --env test --tenant tim-exp --expires-days=-1
```

### 5.6 Catatan penting tentang pepper & DB

- Pepper salah/tidak sama antara admin dan server → key yang valid akan ditolak `401`. Jangan ganti pepper tanpa menerbitkan ulang key.
- Jangan pernah commit `keys.sqlite` atau pepper ke repository.
- Gunakan `APP_AUTH_PEPPER_FILE` untuk file rahasia di luar DB; pastikan permission file ketat.

---

## 6. Menjalankan Server (Profil Chat)

Jalankan dari root repo dengan env §3.2 dan DB yang sudah diinisialisasi:

```bash
./target/debug/server --bind 127.0.0.1:3000 > server.log 2>&1 &
SERVER_PID=$!
```

Tunggu sampai siap:

```bash
BASE="http://127.0.0.1:3000"
for i in $(seq 1 60); do
  curl -fsS "$BASE/readyz" && break
  sleep 0.5
done

curl -fsS "$BASE/healthz"; echo          # ok
curl -fsS "$BASE/readyz"; echo           # {"ready":true,"model":"pinned"}
curl -fsS "$BASE/metrics"                # counter Prometheus
```

Header keamanan yang selalu ada pada respons (diuji QA):

- `X-Content-Type-Options: nosniff`
- `Cache-Control: no-store`
- `Referrer-Policy: no-referrer`
- `X-Frame-Options: DENY`
- `X-Request-Id: <uuid>`

Cek cepat header:

```bash
curl -sS -D - -o /dev/null "$BASE/healthz"
```

Shutdown graceful:

```bash
kill -TERM "$SERVER_PID"
wait "$SERVER_PID"; echo "exit=$?"       # 0; port tertutup
```

> Saat `SIGTERM`/`ctrl_c`: server berhenti menerima koneksi, membatalkan generation aktif, drain maksimum 10 detik, lalu exit `0`.

---

## 7. Autentikasi & RBAC (Matriks Perilaku)

Kredensial **hanya** diterima dari header `Authorization: Bearer <key>` atau `X-API-Key: <key>`. Kredensial di query string (`?api_key=...`) diabaikan → `401`.

Contoh:

```bash
# Valid
curl -sS -H "Authorization: Bearer $KEY" "$BASE/v1/models"
curl -sS -H "X-API-Key: $KEY" "$BASE/v1/models"

# Tanpa kredensial
curl -sS -i "$BASE/v1/models"
```

Matriks yang sudah terverifikasi (QA Stage 5):

| Kasus | Status | Body / catatan |
|---|---|---|
| Tanpa kredensial | `401` | `{"error":{"message":"invalid authentication credentials","type":"invalid_request_error","param":null,"code":"invalid_api_key"}}` + `x-request-id`; tanpa detail internal |
| Format key salah / bukan `llm_...` | `401` | Envelope sama; tidak membocorkan alasan spesifik |
| Prefix tidak dikenal | `401` | Verifikasi tetap constant-time dengan dummy digest |
| Secret salah (mutasi 1 byte) | `401` | Constant-time compare |
| Key hanya di query string | `401` | Kredensial query diabaikan |
| Scope kurang (key `models:read` memanggil chat) | `403` | `code: "insufficient_scope"`, `param: null` |
| Key kedaluwarsa | `401` | — |
| Key di-revoke (sebelum/saat runtime) | `401` | — |
| Key lama setelah rotasi (belum di-revoke) | `200` | Overlap window |
| Key lama setelah di-revoke | `401` | — |
| Model unknown di chat (`"model":"other"`) | `404` | `code: "not_found"` |
| `GET /v1/models/not-pinned` | `404` | `code: "not_found"` |
| Respons milik tenant lain (`GET /v1/responses/{id}`) | `404` | Bukan `403`; mencegah existence oracle |

Model inventory:

```bash
curl -sS -H "Authorization: Bearer $KEY" "$BASE/v1/models"
# {"object":"list","data":[{"id":"pinned","object":"model","created":0,"owned_by":"orkestra"}]}

curl -sS -H "Authorization: Bearer $KEY" "$BASE/v1/models/pinned"
```

Envelope error OpenAI seragam: `{"error":{"message":"...","type":"...","param":...,"code":"..."}}` dengan `x-request-id`. Pesan `Internal` selalu generik `internal server error` tanpa path/stack.

---

## 8. Chat Completions — JSON

Endpoint: `POST /v1/chat/completions` (scope `inference:chat`).

### 8.1 Request dasar

```bash
curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{
    "model": "pinned",
    "messages": [{"role": "user", "content": "hello"}],
    "max_tokens": 8
  }' "$BASE/v1/chat/completions"
```

Respons sukses (bentuk OpenAI): `object: "chat.completion"`, `model: "pinned"`, `choices[0].message.role = "assistant"`, `choices[0].finish_reason` (`stop`/`length`/`tool_calls`/`cancelled`), `usage.{prompt_tokens,completion_tokens,total_tokens}` dengan `total = prompt + completion`. Respons juga membawa header `X-RateLimit-Remaining` dan `X-RateLimit-Reset`.

### 8.2 Subset field yang didukung

- `messages`: array `{role, content, tool_call_id?}`; `role` ∈ `system`, `developer` (dipetakan ke system), `user`, `assistant`, `tool`; `content` **string saja**.
- `model`: harus `pinned` (dan ada di `model_allowlist` principal).
- `max_tokens` (default 256) atau alias `max_completion_tokens`.
- `temperature` (default 1.0; harus finite ≥ 0), `top_p` (default 1.0; `0 < top_p ≤ 1`), `top_k` (opsional, `1..=vocab_size`), `repetition_penalty` (default 1.0; finite > 0), `seed` (opsional), `stop` (string atau array string; non-kosong; tiap stop ≤ 256 byte; maks 16 item).
- `stream` (default `false`), `stream_options.include_usage` (default `false`).
- `response_format` (`{"type":"json_object"}` atau `{"type":"json_schema","json_schema":{...}}`) — lihat §9.3.
- `tools`, `tool_choice` — lihat §9.4.
- Field tak dikenal ditolak oleh `deny_unknown_fields`; lihat deviasi #2/#3 terkait status `422` plain text.

### 8.3 Budget token & clamp `max_tokens`

`validate_budget` menolak bila `prompt_tokens >= context_window` (`400`, `param: "prompt"`), dan mengembalikan
`min(requested_max_tokens, hard_max_tokens, context_window - prompt_tokens)`.

```bash
# max_tokens u32::MAX tidak OOM: di-clamp ke hard_max_tokens
curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"model":"pinned","messages":[{"role":"user","content":"hello"}],"max_tokens":4294967295}' \
  "$BASE/v1/chat/completions"
```

### 8.4 Determinisme & stop sequence

```bash
# temperature=0 + seed=42 → greedy deterministik (dua panggilan menghasilkan konten & usage identik)
curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"model":"pinned","messages":[{"role":"user","content":"hello"}],"max_tokens":8,"temperature":0,"seed":42}' \
  "$BASE/v1/chat/completions"

# Stop string: stop tidak muncul di output, finish_reason="stop"
curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"model":"pinned","messages":[{"role":"user","content":"hello"}],"max_tokens":16,"temperature":0,"stop":"<unk>"}' \
  "$BASE/v1/chat/completions"

# Alias max_completion_tokens
curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"model":"pinned","messages":[{"role":"user","content":"hello"}],"max_completion_tokens":3}' \
  "$BASE/v1/chat/completions"
```

Stop jail (`StreamDecoder`) menahan ekor sepanjang `max(stop.len())-1` byte sehingga stop yang terpotong antar-token tetap terdeteksi tanpa bocor ke output; UTF-8 multi-byte tidak pernah menghasilkan `U+FFFD` (diuji unit + proptest + QA SSE).

### 8.5 Validasi sampling & error `400`

Semua kesalahan berikut mengembalikan `400 invalid_request_error` dengan `param` sesuai:

```bash
# temperature negatif
-d '{"model":"pinned","messages":[{"role":"user","content":"hello"}],"temperature":-1}'
# top_p = 0
-d '{"model":"pinned","messages":[{"role":"user","content":"hello"}],"top_p":0}'
# top_k = 0
-d '{"model":"pinned","messages":[{"role":"user","content":"hello"}],"top_k":0}'
# repetition_penalty = 0
-d '{"model":"pinned","messages":[{"role":"user","content":"hello"}],"repetition_penalty":0}'
# stop kosong
-d '{"model":"pinned","messages":[{"role":"user","content":"hello"}],"stop":""}'
```

Prompt melebihi context window (`200 × "hello"` pada context 128) → `400` dengan `param: "prompt"`.

### 8.6 Batas ukuran body

Body > 256 KiB (262.144 byte) → `413 Payload Too Large`.

```bash
python3 -c 'open("/tmp/big.json","w").write("{\"model\":\"pinned\",\"messages\":[{\"role\":\"user\",\"content\":\"" + "a"*263000 + "\"}]}")'
curl -sS -o /dev/null -w '%{http_code}\n' -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  --data-binary @/tmp/big.json "$BASE/v1/chat/completions"   # 413
```

### 8.7 Kebersihan log

Log server tidak boleh memuat prompt, body, header `Authorization`, atau API key. QA memverifikasi marker prompt unik dan secret key tidak muncul di `server.log`.

---

## 9. Streaming SSE, Tools & Structured Output

### 9.1 SSE chat (`stream: true`)

```bash
curl -sS -N -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{
    "model":"pinned",
    "messages":[{"role":"user","content":"hello"}],
    "max_tokens":8,
    "stream":true,
    "stream_options":{"include_usage":true}
  }' "$BASE/v1/chat/completions"
```

Kontrak frame (terverifikasi QA):

- `Content-Type: text/event-stream`.
- Setiap frame `data: {json}\n\n`; objek `chat.completion.chunk`; `id` dan `created` konstan untuk seluruh stream.
- Chunk pertama memuat `choices[0].delta.role = "assistant"`.
- Delta konten berupa string UTF-8 valid (0 `U+FFFD`).
- Chunk akhir berisi `finish_reason` (`stop`/`length`/`tool_calls`/`cancelled`).
- Jika `stream_options.include_usage = true`: satu chunk terakhir `choices: []` dengan `usage` sebelum `data: [DONE]`.
- Jika `include_usage` tidak diset/`false`: tidak ada chunk usage; tetap diakhiri `data: [DONE]`.
- KeepAlive SSE 10 detik.
- Jika klien memutus stream: `CancellationToken` dibatalkan, worker berhenti kooperatif antar-token (< 1 s diuji unit/integration), KV cache dibebaskan, dan **partial usage** token yang sudah terkirim dicatat.

### 9.2 Streaming tanpa usage

```bash
curl -sS -N -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"model":"pinned","messages":[{"role":"user","content":"hello"}],"max_tokens":4,"stream":true}' \
  "$BASE/v1/chat/completions"
```

### 9.3 Structured output (`response_format`)

- `json_schema` dengan `strict: true` wajib memenuhi aturan strict OpenAI-like: setiap object harus punya `additionalProperties: false`, semua properti masuk `required`, tanpa root `anyOf`, jumlah properti ≤ 5000, kedalaman ≤ 10, enum ≤ 1000. Pelanggaran → `400`, `param: "response_format"`.
- `json_object` diterima (`200`).

```bash
# Ditolak 400 (strict schema tidak lengkap)
curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"model":"pinned","messages":[{"role":"user","content":"hello"}],"response_format":{"type":"json_schema","json_schema":{"name":"a","strict":true,"schema":{"type":"object","properties":{"x":{"type":"string"}}}}}}' \
  "$BASE/v1/chat/completions"

# Diterima 200
curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"model":"pinned","messages":[{"role":"user","content":"hello"}],"max_tokens":16,"response_format":{"type":"json_object"}}' \
  "$BASE/v1/chat/completions"
```

> **Limitasi fixture (deviasi #6):** tokenizer fixture hanya 9 token WordLevel sehingga tidak dapat menghasilkan sintaks JSON; output `json_object`/`json_schema` menjadi `<unk>` (JSON invalid). Validasi constraint logits diuji unit memakai vocab single-byte. Untuk verifikasi end-to-end JSON valid diperlukan model/tokenizer nyata.

### 9.4 Tools / function calling

Bentuk yang diterima saat ini:

```bash
curl -sS -N -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{
    "model":"pinned",
    "messages":[{"role":"user","content":"hello"}],
    "max_tokens":8,
    "stream":true,
    "tools":[{
      "type":"function",
      "function":{
        "name":"get_weather",
        "description":"weather",
        "parameters":{"type":"object","properties":{"city":{"type":"string"}},"required":["city"],"additionalProperties":false}
      }
    }],
    "tool_choice":{"type":"required"}
  }' "$BASE/v1/chat/completions"
```

- `tool_choice` harus berupa **objek** bertag `type`: `{"type":"required"}`, `{"type":"auto"}`, `{"type":"none"}`, atau `{"type":"function","function":{"name":"..."}}`. Bentuk string `"required"`/`"auto"`/`"none"` ditolak `422` (deviasi #4).
- Streaming mengirim `choices[].delta.tool_calls[]` (index, id, `function.name`, `function.arguments` inkremental); argumen digabung dan harus JSON valid; jika tidak valid → `event: error` (bukan panic) — pada fixture argumen menjadi `<unk>` sehingga memicu error event (deviasi #5).
- `tool_choice` `none` menghilangkan tools dari prompt; `required` memaksa tool call (diuji unit/integration).

---

## 10. Legacy `/v1/completions`

```bash
# Prompt string → object "text_completion"
curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"model":"pinned","prompt":"hello","max_tokens":4}' "$BASE/v1/completions"

# Prompt array → digabung dengan newline menjadi satu completion (index 0)
curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"model":"pinned","prompt":["hello","world"],"max_tokens":4}' "$BASE/v1/completions"

# echo=true tidak didukung → 400, param "echo"
curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"model":"pinned","prompt":"hello","echo":true,"max_tokens":4}' "$BASE/v1/completions"

# Streaming → text_completion.chunk ... data: [DONE]
curl -sS -N -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"model":"pinned","prompt":"hello","max_tokens":4,"stream":true}' "$BASE/v1/completions"
```

Aturan budget, kuota, sampling, dan stop sama dengan chat (memakai jalur `ChatService` yang sama).

---

## 11. Responses API (`/v1/responses`)

Scope: `inference:chat`. Field request (`deny_unknown_fields`): `input` (string atau array `{role, content}` dengan role yang didukung), `model` opsional (harus `pinned`), `stream` (default `false`), `store` (default `true`), `max_output_tokens` (default 256), `temperature`.

```bash
# Create
curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"input":"hello","max_output_tokens":4}' "$BASE/v1/responses"
# → {"id":"resp_<...>","object":"response","status":"completed","model":"pinned","output":[...],"usage":{...}}

# Get (tenant sama)
curl -sS -H "Authorization: Bearer $KEY" "$BASE/v1/responses/$RESP_ID"

# Get oleh key tenant lain → 404 not_found (tidak membocorkan resource)
curl -sS -H "Authorization: Bearer $OTHER_KEY" "$BASE/v1/responses/$RESP_ID"

# Cancel (idempoten)
curl -sS -X POST -H "Authorization: Bearer $KEY" "$BASE/v1/responses/$RESP_ID/cancel"
curl -sS -X POST -H "Authorization: Bearer $KEY" "$BASE/v1/responses/$RESP_ID/cancel"
# id tidak dikenal → 404

# Ephemeral (store=false) → tidak dapat di-GET (404)
curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"input":"hello","max_output_tokens":4,"store":false}' "$BASE/v1/responses"

# Streaming
curl -sS -N -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"input":"hello","max_output_tokens":4,"stream":true}' "$BASE/v1/responses"
```

Perilaku terverifikasi:

- Streaming mengirim event `response.output_text.delta`, event terakhir `response.completed` (dengan `usage`), lalu `data: [DONE]`; 0 `U+FFFD`.
- `input` kosong → `400`, `param: "input"`; role tak didukung (mis. `wizard`) → `400`; `model` lain → `404`.
- Cancel pada respons selesai tetap `200`; cancel idempoten; cancel job aktif membatalkan `CancellationToken` (< 1 s, diuji unit).
- Penyimpanan respons in-memory dengan TTL dan terikat `tenant_id` dari principal.

---

## 12. Kuota, Rate Limit & Admission

### 12.1 Kuota per API key

| Dimensi | Limit | Implementasi |
|---|---|---|
| Request/menit | 60 | Fixed window 60 s, in-memory. |
| Token/menit | 2000 | Fixed window 60 s. |
| Token/hari | 50.000 | Fixed window 86400 s. |

- Kuota dicek **setelah auth, sebelum tokenization/admission** (middleware `enforce_scope` → `check_and_reserve`).
- Counter in-memory hilang saat restart (dapat diterima pada fase single-host).
- Pelanggaran → `429` envelope `{"type":"rate_limit_error","code":"rate_limit_exceeded"}` + header `Retry-After`, `X-RateLimit-Remaining: 0`, `X-RateLimit-Reset`.
- Respons sukses membawa `X-RateLimit-Remaining` dan `X-RateLimit-Reset`.
- Kuota dihitung per `key_id`, bukan per tenant.

Contoh uji 60 req/menit:

```bash
for i in $(seq 1 60); do
  code="$(curl -sS -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $QUOTA_KEY" "$BASE/v1/models")"
  [ "$code" = "200" ] || { echo "request $i -> $code"; break; }
done
curl -sS -i -H "Authorization: Bearer $QUOTA_KEY" "$BASE/v1/models"   # ke-61 → 429
```

Verifikasi QA:

- Request ke-61 dalam satu menit → `429` dengan `Retry-After`, `X-RateLimit-Remaining: 0`, `X-RateLimit-Reset`.
- Token per menit teruji pada profil embeddings: input 60 kata = 62 token sintetis/request → `429` pada request ke-34 (62 × 33 = 2046 > 2000).
- **Catatan/deviasi #9:** pada chat, kuota hanya mencatat `completion_tokens` (bukan prompt/total) sehingga dengan fixture kecil yang berhenti sebelum `max_tokens`, 30 chat request `max_tokens=64` masih `200`.

### 12.2 Admission control

- Satu slot inference aktif (`Semaphore(1)`); antrean FIFO ber-capacity `queue_capacity` (default 4); menunggu slot maksimum 5 detik; total generate timeout `generate_timeout_secs` (default 120 s).
- Antrean penuh atau wait timeout → `429` (`rate_limit_exceeded`) dengan `Retry-After` (diuji unit: `queue_overflow_returns_429_with_retry_after`, `wait_timeout_returns_429`, `second_concurrent_request_waits_for_slot`).
- `/readyz` mengembalikan `503` bila model belum siap **atau** slot saturated.

---

## 13. Observability, Log & Graceful Shutdown

### 13.1 `/metrics`

```bash
curl -fsS "$BASE/metrics"
```

Counter yang tersedia (format Prometheus text):

```text
requests <n>
auth_rejections <n>
cancellations <n>
prompt_tokens <n>
completion_tokens <n>
ttft_ms_sum <n>        # saat ini selalu 0
```

**Deviasi #1:** metrik `ttft_seconds`, `tpot_seconds`, `prefill_tokens`, `queue_depth`, `kv_cache_utilization`, `rss_bytes` belum diekspos, dan `ttft_ms_sum` tidak pernah diinkremen. `/metrics` berada pada listener yang sama dengan API (tanpa auth); jangan expose port server ke jaringan tak tepercaya.

### 13.2 Log

- Log tracing terstruktur (JSON secara default, `APP_TELEMETRY__JSON_LOGS=true`).
- Log tidak memuat prompt, body request, header auth, atau secret API key (terverifikasi QA).
- RSS proses dengan fixture tiny: **± 35–40 MiB** (`VmRSS` 39.136 KiB pada QA Stage 12), jauh di bawah budget 2,2 GiB.

### 13.3 Graceful shutdown

```bash
kill -TERM "$SERVER_PID"
wait "$SERVER_PID"; echo "exit=$?"   # 0
curl -sS "$BASE/healthz" || true      # koneksi ditolak / port tertutup
```

Server: stop accept → batalkan generation aktif → drain deadline 10 s → exit `0`. Terverifikasi untuk server chat, embed, dan TLS.

---

## 14. Profil Embeddings (`--profile embed`)

Server embedding dijalankan **terpisah** (tidak memuat LLM):

```bash
export APP_MODEL__PATH="tests/fixtures/embed/tiny-bert.safetensors"
export APP_MODEL__SHA256="$(sha256sum tests/fixtures/embed/tiny-bert.safetensors | cut -d' ' -f1)"
export APP_MODEL__CONTEXT_WINDOW=64
export APP_LIMITS__MAX_MODEL_LEN=64
export APP_LIMITS__HARD_MAX_TOKENS=64
export APP_LIMITS__MAX_TOKENS=16

./target/debug/server --profile embed --bind 127.0.0.1:31338 > embed.log 2>&1 &
EMBED_PID=$!
BASE="http://127.0.0.1:31338"
```

Cek kesiapan:

```bash
curl -fsS "$BASE/readyz"
# {"ready":true,"model":"pinned-embed"}
```

> **Deviasi #7:** `GET /v1/models` pada profil embed mengembalikan `{"object":"list","data":[]}` meskipun `/readyz` melaporkan `pinned-embed` (inkonsistensi inventory). Gunakan `/readyz` untuk cek kesiapan dan `model: "pinned-embed"` saat memanggil embeddings.

### 14.1 Request embeddings

Scope yang dipakai route ini adalah `models:read` (key default hasil `key issue` sudah memilikinya).

```bash
# Float, input string
curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"model":"pinned-embed","input":"hello world","encoding_format":"float"}' \
  "$BASE/v1/embeddings"

# Array input + base64 (little-endian f32)
curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"model":"pinned-embed","input":["hello","world"],"encoding_format":"base64"}' \
  "$BASE/v1/embeddings"

# dimensions harus sama dengan native (16 untuk fixture tiny-bert)
curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"model":"pinned-embed","input":"hello","dimensions":16}' "$BASE/v1/embeddings"
```

Perilaku terverifikasi:

- Output: `object: "list"`, `model: "pinned-embed"`, `data[].embedding`, `usage.prompt_tokens`. Vektor float L2-normalized (norm ≈ 1), dimensi native 16.
- Tokenisasi sintetis: `[CLS]` + 1 token per kata (hash FNV-1a → ID 3..30) + `[SEP]`, sehingga `"hello world"` = 4 token dan 60 kata = 62 token.
- Validasi: `input` harus 1..=64 string; array kosong → `400`; `dimensions` ≠ native → `400` (`param: "dimensions"`); `encoding_format` selain `float`/`base64` → `400`; `model` selain `pinned-embed` → `404`; tanpa auth → `401`.
- Kuota token dicatat dari `prompt_tokens` (berbeda dengan chat yang hanya completion); 60 kata/request memicu `429` pada request ke-34.
- Endpoint chat pada profil embed → `503 model_unavailable` (`code: "model_unavailable"`).

### 14.2 Batas panjang input embeddings

`EmbedService::with_max_input_tokens` diisi dari `limits.max_model_len` (default 1024). Jika jumlah token > nilai itu → `400 invalid_request_error` dengan `param: "input"` dan pesan `input exceeds max_input_tokens (<n>)`.

> **Deviasi #8:** nilai ini **tidak** otomatis mengikuti `max_position_embeddings` model. Fixture tiny-bert punya `max_position_embeddings=64`; jika `APP_LIMITS__MAX_MODEL_LEN` dibiarkan 1024, input ~1002 token lolos cek awal lalu gagal di forward pass dan menghasilkan `500 internal_error`. Selalu set `APP_LIMITS__MAX_MODEL_LEN` ≤ batas posisi model (mis. `64` untuk fixture; sesuai model nyata untuk produksi).

Contoh uji:

```bash
# 30 kata = 32 token ≤ 64 → 200, usage.prompt_tokens = 32
python3 -c 'import json;open("/tmp/e_short.json","w").write(json.dumps({"model":"pinned-embed","input":" ".join(["hello"]*30)}))'
curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  --data-binary @/tmp/e_short.json "$BASE/v1/embeddings"

# 1000 kata = 1002 token > 64 → 400 param input
python3 -c 'import json;open("/tmp/e_long.json","w").write(json.dumps({"model":"pinned-embed","input":" ".join(["hello"]*1000)}))'
curl -sS -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  --data-binary @/tmp/e_long.json "$BASE/v1/embeddings"
```

Shutdown embed sama seperti chat (`SIGTERM` → exit 0).

---

## 15. TLS Opsional & Mode JWT/OIDC

### 15.1 TLS

TLS diaktifkan dengan mengisi **keduanya** `APP_TLS_CERT` dan `APP_TLS_KEY` (PEM). Fixture uji tersedia di `tests/fixtures/tls_test_cert.pem` dan `tests/fixtures/tls_test_key.pem` (self-signed, hanya untuk uji lokal).

```bash
APP_TLS_CERT="tests/fixtures/tls_test_cert.pem" \
APP_TLS_KEY="tests/fixtures/tls_test_key.pem" \
  ./target/debug/server --bind 127.0.0.1:31339 > tls.log 2>&1 &

curl -kfsS https://127.0.0.1:31339/readyz
# Plain HTTP ke port TLS ditolak (bukan 200)
curl -sS -m 2 http://127.0.0.1:31339/healthz
```

Implementasi memakai `rustls` + provider `ring` (TLS 1.2/1.3, tanpa `aws-lc-sys`), tanpa client auth (mTLS belum diaktifkan). Jika hanya salah satu env diisi → server gagal start dengan pesan `both APP_TLS_CERT and APP_TLS_KEY are required`.

### 15.2 Mode JWT/OIDC (M2M)

Default `api_key`. Untuk mengaktifkan validasi JWT access token (`at+jwt`, RFC 9068):

```bash
export APP_AUTH__AUTH_MODE=jwt    # atau "both" untuk menerima API key + JWT
export APP_AUTH__JWT__ISSUER="https://issuer.example"
export APP_AUTH__JWT__AUDIENCE="orkestra-api"
export APP_AUTH__JWT__JWKS_URI="https://issuer.example/.well-known/jwks.json"
export APP_AUTH__JWT__ALLOWED_ALGS='["RS256"]'
export APP_AUTH__JWT__CLOCK_SKEW_SECS=5
```

Aturan validasi (diuji di `crates/auth/src/jwt.rs` dan test router):

- `typ` harus `at+jwt`; `iss` harus persis salah satu issuer yang dikonfigurasi; `aud` harus memuat audience kita; `exp` wajib; `nbf`/`iat` dengan toleransi `clock_skew_secs ≤ 30`.
- Algoritma di-pin per issuer; `alg:none`, konfusi `RS256→HS256`, header `jwk`/`jku`/`x5u`, JWE/JWS confusion ditolak.
- `kid` dipilih hanya dari JWKS yang terikat pada issuer; refresh JWKS saat `kid` tak dikenal di-throttle (≥ 10 detik, ada jitter); token > 8 KiB ditolak.
- Pada mode `jwt`/`both`, `GET /.well-known/oauth-protected-resource` (RFC 9728) mengembalikan metadata resource/authorization server/audience/scopes; pada mode `api_key` endpoint ini `404`.
- `both`: kredensial berawalan `llm_` diverifikasi sebagai API key; selain itu sebagai JWT.

Verifikasi otomatis JWT tersedia lewat test suite (mock JWKS); tidak dijalankan live di `qa_e2e.sh` karena memerlukan server JWKS.

---

## 16. Menjalankan QA End-to-End (`scripts/qa_e2e.sh`)

Skrip QA reproducible mencakup 14 stage (build, admin CLI, startup guards, health, auth/RBAC, chat JSON, SSE/tools, structured output, completions, responses API, kuota, metrics/shutdown, embeddings, TLS). Skrip membuat direktori kerja sementara, API key uji, dan DB sementara; semua server dihentikan di trap `EXIT`.

Jalankan di WSL:

```bash
cd /root/rustopia/orkestra
bash scripts/qa_e2e.sh
echo "exit=$?"     # 0 bila FAIL=0
```

Simpan log bukti (seperti yang ada di repository):

```bash
bash scripts/qa_e2e.sh > docs/harness/qa-e2e-output.txt 2>&1
```

Hasil nyata terakhir (`docs/harness/qa-e2e-output.txt`):

```text
== Summary ==
PASS=159 FAIL=0 KNOWN_DEVIATIONS=9
QA E2E: PASS (with documented known deviations)
```

Exit code eksekusi: **0**. Skrip tetap exit `1` jika ada `FAIL` (diverifikasi saat pengembangan skrip).

Cakupan PASS utama (159 assertion):

- Stage 1: build locked; `model verify` terima digest benar/tolak mismatch; `model fetch` tolak loopback, rev tidak pinned, file `.pt`.
- Stage 2: admin gagal tanpa pepper; tolak env invalid; issue/revoke/rotate/list; ID tidak dikenal ditolak.
- Stage 3: server fail-fast tanpa pepper / digest mismatch / bind non-loopback.
- Stage 4–5: health/readyz/header keamanan/`x-request-id`; metrics dasar; matriks 401/403/404 lengkap termasuk `X-API-Key`, query-string ditolak, expiry, revoke runtime, rotasi overlap, model pinned/unknown.
- Stage 6: bentuk chat completion, clamp `u32::MAX`, determinisme `temperature=0 + seed`, stop, alias `max_completion_tokens`, validasi sampling 400, budget prompt 400, body 413, log hygiene (prompt & key tidak muncul di log).
- Stage 7–8: SSE role/constant id/finish_reason/usage/[DONE]/UTF-8; SSE tanpa usage; tool stream + error event; schema non-strict 400.
- Stage 9: completions string/array/echo 400/streaming.
- Stage 10: responses create/get/cross-tenant 404/cancel idempoten/ephemeral/validasi input/unknown model/streaming.
- Stage 11: 60 request sukses, ke-61 `429` + `Retry-After` + `X-RateLimit-*`; 30 chat token-quota tetap `200`.
- Stage 12: metrics naik setelah workload; RSS 39.136 KiB ≤ budget; SIGTERM exit 0; port tertutup.
- Stage 13/13b/13c: embed ready, `pinned-embed`, float/base64, L2 normalized, dimensions, input length, token-per-minute 429 di request #34, validasi input/format/model/auth, chat di profil embed 503.
- Stage 14: TLS HTTPS `/readyz`, plain HTTP ditolak, shutdown exit 0.

### 16.1 Daftar Known Deviations (9 item, sesuai log)

| # | Stage | Temuan | Dampak / Rekomendasi |
|---|---|---|---|
| 1 | 4, 12 | `/metrics` hanya mengekspos `requests`, `auth_rejections`, `cancellations`, `prompt_tokens`, `completion_tokens`, `ttft_ms_sum`; metrik `ttft_seconds`, `tpot_seconds`, `prefill_tokens`, `queue_depth`, `kv_cache_utilization`, `rss_bytes` tidak ada; `ttft_ms_sum` selalu 0. | Monitoring produksi terbatas; tambahkan metrik di milestone lanjutan. |
| 2 | 6 | Field tak dikenal (`logprobs`) → HTTP `422` plain text, bukan `400` OpenAI error envelope (spesifikasi §13.5). | Klien OpenAI mungkin mengharapkan envelope JSON; pertimbangkan custom JSON rejection di `axum::Json`. |
| 3 | 6 | `content` berupa array message → HTTP `422` plain text, bukan `400` envelope. | Sama seperti #2; subset yang didukung memang string saja. |
| 4 | 7 | `tool_choice` bentuk string `"required"`/`"auto"`/`"none"` ditolak `422`; hanya bentuk objek `{"type":"required"}` yang diterima. | Tidak sepenuhnya kompatibel OpenAI; perbaiki deserializer atau dokumentasikan bentuk objek. |
| 5 | 7 | Fixture tokenizer 9-token WordLevel tidak bisa menghasilkan sintaks JSON; argumen tool call menjadi `<unk>` dan memicu `event: error` "tool call arguments are not valid JSON". | Verifikasi tool call end-to-end butuh model/tokenizer nyata. |
| 6 | 8 | `response_format` `json_object`/`json_schema` mengembalikan `<unk>` (JSON invalid) dengan tokenizer fixture; unit test constraint memakai vocab single-byte. | Structured output belum terbukti end-to-end pada fixture; uji dengan model nyata. |
| 7 | 13 | Profil embed `/v1/models` mengembalikan `data: []` padahal `/readyz` melaporkan `pinned-embed`. | Inkonsistensi inventory; gunakan `/readyz` atau perbaiki `list_models`. |
| 8 | 13b | `max_input_tokens` embeddings mengikuti `limits.max_model_len` (default 1024), bukan `max_position_embeddings` model. Tanpa `APP_LIMITS__MAX_MODEL_LEN=64`, input ~1002 token ke tiny-bert (64 posisi) → HTTP `500 internal_error`, bukan `400 invalid_request_error`. Dengan `MAX_MODEL_LEN=64` → `400` param `input`. | Set `APP_LIMITS__MAX_MODEL_LEN` sesuai model; jangka panjang turunkan batas dari metadata model. |
| 9 | 11 | Kuota token chat hanya mencatat `completion_tokens` (`chat_service.rs:285/503`), bukan prompt/total token; 30 chat request `max_tokens=64` pada key token-quota tetap `200` (fixture berhenti sebelum batas). | Kuota token chat lebih longgar dari desain; embeddings sudah mencatat prompt token. Perbaiki pencatatan pemakaian chat. |

### 16.2 Catatan implementasi tambahan (bukan bagian 9 deviasi, tetapi perlu diketahui operator)

1. **`/metrics` tanpa auth pada listener utama** — pada fase ini `/metrics` dapat diakses tanpa API key di port server yang sama. Pastikan bind tetap `127.0.0.1` dan gunakan reverse proxy/auth bila diekspos.
2. **Scope embeddings** — route `/v1/embeddings` saat ini menggunakan scope `models:read`, bukan `inference:chat`. Key default hasil `key issue` sudah memuat keduanya.
3. **Allowlist model & profil embed** — `orkestra-admin key issue` selalu mengisi `model_allowlist=["pinned"]`; handler embeddings tidak memeriksa `model_allowlist` terhadap `pinned-embed` (hanya mencocokkan `model` request). Key yang sama dapat dipakai di kedua profil selama scope mencukupi.
4. **`--profile` CLI** — gunakan flag `--profile embed`; `APP_PROFILE` kalah oleh default CLI `chat`.
5. **Rotasi key** — `key rotate` selalu menerbitkan key env `dev`, bukan env key lama.
6. **JWT/OIDC** — hanya tervalidasi lewat unit/integration test (mock JWKS), belum diuji live di `qa_e2e.sh`.

---

## 17. Troubleshooting

| Gejala / Error | Penyebab | Solusi |
|---|---|---|
| `Error: Config(MissingPepper)` | `APP_AUTH_PEPPER` / `APP_AUTH_PEPPER_FILE` tidak diset saat start server | Set env pepper yang sama dengan saat `orkestra-admin key issue`. |
| `error: set APP_AUTH_PEPPER or APP_AUTH_PEPPER_FILE` | Admin CLI tanpa pepper | Export pepper sebelum memanggil `orkestra-admin`. |
| `Error: Model(DigestMismatch)` | SHA-256 file model ≠ `APP_MODEL__SHA256` | Hitung ulang `sha256sum` dan samakan, atau verifikasi file via `orkestra-admin model verify`. |
| Error validasi mengandung `loopback` | `--bind 0.0.0.0:...` atau IP non-loopback | Gunakan `127.0.0.1:<port>` (atau `[::1]`). |
| `MissingModel` | Path `APP_MODEL__PATH` tidak ada (relatif terhadap cwd) | Jalankan server dari root repo atau gunakan path absolut. |
| `Error: Config(InvalidLimits(...))` | `max_tokens > hard_max_tokens`, `hard_max_tokens > 512`, `max_model_len=0`, `queue_capacity=0`, `memory_budget_bytes` > 2,15 GiB, atau konfigurasi JWT tidak lengkap | Perbaiki nilai env sesuai §3. |
| `Tls("both APP_TLS_CERT and APP_TLS_KEY are required")` | Hanya satu dari cert/key diisi | Isi keduanya atau hapus keduanya untuk HTTP. |
| Semua request `401 invalid_api_key` setelah ganti pepper/DB | Pepper berbeda dengan saat key dibuat, atau `APP_DB_URL` berbeda | Gunakan pepper & DB yang sama; terbitkan ulang key. |
| `403 insufficient_scope` pada chat | Key hanya punya `models:read` | Terbitkan key dengan `inference:chat` (default `inference:chat,models:read`). |
| Request chat `422` plain text | Field tak dikenal (mis. `logprobs`), `content` array, atau `tool_choice` string | Hapus field/ubah bentuk sesuai §8–§9; lihat deviasi #2–#4. |
| `500 internal_error` pada embeddings input panjang | `APP_LIMITS__MAX_MODEL_LEN` > `max_position_embeddings` model | Set `APP_LIMITS__MAX_MODEL_LEN=64` untuk fixture tiny-bert (atau sesuai model). |
| `/v1/models` kosong pada profil embed | Deviasi #7 | Gunakan `/readyz` untuk kesiapan; panggil `/v1/embeddings` dengan `model: "pinned-embed"`. |
| Structured output / tool args `<unk>` | Tokenizer fixture 9 token (deviasi #5/#6) | Uji dengan model/tokenizer nyata. |
| `429 rate_limit_exceeded` tak terduga | Kuota per key 60 req/menit atau token/menit/hari | Tunggu sesuai `Retry-After`, gunakan key lain/tenant lain, atau restart server untuk reset counter in-memory (fase single-host). |
| `413` pada request | Body > `body_limit_bytes` (256 KiB) | Perkecil prompt/body. |
| `503 model_unavailable` | Model belum siap, slot saturated, atau endpoint chat dipanggil di profil embed | Cek `/readyz`; pastikan profil server sesuai endpoint. |
| `tool call arguments are not valid JSON` pada SSE | Argumen tool tidak membentuk JSON valid (pada fixture selalu `<unk>`) | Wajar pada fixture; gunakan model/tokenizer nyata; klien harus menangani `event: error`. |
| `orkestra-admin model fetch` gagal `scheme or host is not allowed` / `pinned 40-hex` / `filename is not allowed` | URL bukan `hub://`, commit bukan 40-hex, atau file bukan `.gguf`/`.safetensors` | Ikuti §4.2. |
| `staged artifact not found at models/cache/...` | `model fetch` bekerja offline dari cache | Letakkan artefak di path cache yang disebut, atau salin manual dan verifikasi SHA-256. |

---

## 18. Checklist Go-Live Singkat (Fixture / Referensi)

1. [ ] `bash scripts/verify.sh` PASS (test + clippy + audit + deny).
2. [ ] `bash scripts/eval.sh` PASS (`EVAL PASS`).
3. [ ] Model tersedia dan `orkestra-admin model verify --path ... --sha256 ...` → `ok`.
4. [ ] Pepper tersimpan aman (`APP_AUTH_PEPPER` atau `APP_AUTH_PEPPER_FILE`), tidak di-commit.
5. [ ] Key diterbitkan via `orkestra-admin key issue`, secret disimpan sekali, ID dicatat.
6. [ ] Server start dengan env sesuai (§3.2 chat atau §3.3 embed), `/readyz` → `200`.
7. [ ] Smoke test: `/healthz`, `/v1/models`, chat JSON, SSE `include_usage` (0 `U+FFFD`, `[DONE]`), `/metrics`.
8. [ ] Uji auth: tanpa key `401`, scope kurang `403`, tenant lain `404`.
9. [ ] Uji batas: body > 256 KiB `413`, `max_tokens:u32::MAX` di-clamp, sampling invalid `400`.
10. [ ] Uji kuota: request ke-61 `429` + `Retry-After`; siapkan penanganan retry di klien.
11. [ ] Matikan dengan `SIGTERM` → exit `0`; pastikan tidak ada file DB/log sensitif tertinggal.
12. [ ] Jalankan `bash scripts/qa_e2e.sh` → exit `0`, `FAIL=0`; catat known deviations yang relevan bagi operator.

---

## 19. Referensi File

| File | Isi |
|---|---|
| `scripts/qa_e2e.sh` | Skrip QA E2E 14 stage (reproducible). |
| `docs/harness/qa-e2e-output.txt` | Log hasil nyata QA E2E (`PASS=159 FAIL=0 KNOWN_DEVIATIONS=9`). |
| `docs/harness/01-acceptance-report.md` | Laporan penerimaan M0–M7 + lampiran output verifikasi/fuzz/eval. |
| `docs/harness/00-harness-spec.md` | Spesifikasi harness verifikasi & evaluasi. |
| `scripts/verify.sh`, `scripts/eval.sh` | Gate verifikasi workspace dan evaluasi host baseline. |
| `crates/config/src/model.rs`, `crates/config/src/lib.rs` | Default config, validasi fail-fast, pembacaan env/CLI, resolusi pepper. |
| `crates/server/src/main.rs`, `crates/server/src/tls.rs` | Wiring profil chat/embed, auth, model ID, TLS rustls. |
| `crates/orkestra-admin/src/main.rs` | CLI `key issue/rotate/revoke/list`, `model fetch/verify`, SSRF guard. |
| `crates/auth/src/api_key.rs`, `crates/auth/src/ssrf.rs`, `crates/auth/src/jwt.rs` | Format/HMAC/constant-time key, guard artefak, validator JWT. |
| `crates/http/src/router.rs`, `extractors.rs`, `middleware.rs`, `handlers/` | Routing, scope, kuota middleware, header keamanan, handler endpoint. |
| `crates/application/src/{chat_service,embed_service,admission,response_store}.rs` | Use case chat/embed, kuota & admission, penyimpanan response. |
| `tests/fixtures/` | Fixture model tiny-random, embed tiny-bert, tokenizer mini, sertifikat TLS uji. |
