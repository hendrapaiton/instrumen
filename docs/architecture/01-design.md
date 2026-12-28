# Desain Sistem: AI LLM API Provider (Rust + Candle)

> Status: **Design Doc — menunggu persetujuan sebelum implementasi**
> Tanggal: 2026-12-26
> Pendekatan terpilih: **#1 Candle langsung + Axum custom**
> Target: **host ini saja** (`docs/architecture/00-host-profile.md`)

---

## 1. Intent & Why

Membangun fondasi *AI provider* berbasis Rust yang dapat melayani endpoint kompatibel OpenAI (`/v1/chat/completions`, `/v1/models`, `/v1/embeddings`) dengan inference langsung dari **HuggingFace Candle**, dilengkapi autentikasi aman, subsistem tokenizer yang benar, arsitektur Rust berlapis, unit test untuk setiap fitur, serta roadmap milestone yang terukur.

Tujuannya bukan menyaingi vLLM di throughput, melainkan memiliki **provider yang dapat diaudit sepenuhnya, aman secara default, dan berjalan andal pada host CPU 8 GB / WSL 3,7 GiB**—sekaligus siap dinaikkan ke host lebih besar tanpa menulis ulang lapisan domain, auth, atau API.

## 2. Goals, Non-Goals, Anti-Goals

**Goals**
- G1 — Inference LLM & embeddings dengan Candle 0.11.x CPU, model GGUF quantized ≤1B.
- G2 — API kompatibel OpenAI (JSON & SSE streaming) untuk `chat/completions`, `completions`, `embeddings`, `models`.
- G3 — Autentikasi kuat: API key opaque ber-entropi tinggi, HMAC-SHA256 + pepper, verifikasi constant-time, scope, rotasi & revokasi instan.
- G4 — Tokenizer yang benar: special-token policy, chat template Jinja, token budget, detokenization inkremental UTF-8, stop sequence.
- G5 — Arsitektur hexagonal (`domain` / `application` / `adapters` / `server`) dengan `#![forbid(unsafe_code)]` pada seluruh crate aman.
- G6 — **Unit test untuk setiap fitur** + integrasi/property/snapshot test; CI gate `cargo test`, `clippy -D warnings`, `cargo audit`, `cargo deny`.
- G7 — Roadmap milestone terperinci dengan kriteria kelulusan (DoD) yang dapat diverifikasi.

**Non-Goals (fase ini)**
- GPU (CUDA/Metal), continuous batching, paged attention, speculative decoding, tensor/pipeline parallelism.
- Multi-tenant SaaS dengan OIDC federated, Redis terdistribusi, atau billing terhubung.
- Fine-tuning, LoRA serving, tool/shell execution, multimodal (vision/audio), Responses API / Anthropic Messages API.

**Anti-Goals (yang membuat sistem gagal meski berfungsi)**
- API key diterima tanpa scope/kuota, atau disimpan plaintext / dibanding dengan `==`.
- Request `max_tokens: u32::MAX` atau prompt besar menyebabkan OOM / crash proses.
- TEKS user dapat menyuntikkan special token atau template Jinja.
- `unwrap()` / `panic!()` di jalur request yang bisa mematikan server.
- Streaming SSE menghasilkan UTF-8 rusak (`U+FFFD`) pada token multi-byte.
- Model diunduh dari URL bebas / format pickle (`.pt`, `.pth`, `.npz`).

## 3. Constraints

| Constraint | Sumber | Dampak |
|---|---|---|
| CPU i3-1005G1 2C/4T, AVX2/AVX-512, tanpa GPU | host | Backend Candle CPU; `-C target-cpu=native` |
| RAM Windows 8 GB; WSL 3,7 GiB (2,7 GiB available) | host | Satu model aktif, RSS budget ≤2,2 GiB, `max_model_len` kecil |
| Candle 0.11.1: KV cache per-sekuens, tanpa scheduler | riset | Antrean FIFO 1 slot + admission control |
| Candle: weight tidak lazy-mmap, peak RAM ≈ ukuran file | riset | Model ≤±1,0 GB Q4_K_M, verifikasi RSS saat startup |
| Candle 0.11.1 MSRV efektif ≥1.94 (x86_64) | riset | Pin Rust 1.100.x di `rust-toolchain.toml` |
| `tokenizers` 1.0.0 modular, immutable setelah load | riset | Load sekali di startup, `Arc<Tokenizer>` |
| OWASP API4 / LLM06:2026 *Unbounded Consumption* | riset | Kuota token & waktu, batas ukuran body, `Retry-After` |

## 4. Approaches (Diputuskan Sebelum Penulisan)

| # | Pendekatan | Kelebihan | Kekurangan | Keputusan |
|---|---|---|---|---|
| **1** | **Candle langsung + Axum custom** | Kontrol penuh atas KV cache, admission, auth, tokenizer; permukaan kode dapat diaudit; ketergantungan minimal; paling cocok untuk host kecil | Kita menulis scheduler sederhana & integrasi model sendiri | **DIPILIH** (user) |
| 2 | Embed `mistralrs-core` + gateway auth | Paling cepat ke paged attention, GPTQ/AWQ/FP8, banyak arsitektur | Permukaan sangat besar, tanpa auth/TLS, bind `0.0.0.0` default, melanggar fokus "Rust + Candle" | Ditolak |
| 3 | Hybrid `ModelRuntime` trait + adapter mistral.rs opsional | Fleksibel untuk ekspansi masa depan | Dua jalur implementasi & testing, over-abstraksi untuk host 2 core | Ditolak untuk fase awal; *trait* `ModelRuntime` tetap dipakai secara internal agar backend dapat ditukar kemudian |

**Alasan #1**: pada host dengan 2 core / 3,7 GiB WSL, kita tidak membutuhkan paged attention; yang kritis adalah **prediktabilitas memori, keamanan auth, dan kualitas tokenisasi**. Candle langsung memberi kendali penuh atas ketiganya.

## 5. Arsitektur Sistem

### 5.1 Cargo Workspace (Hexagonal)

```
orkestra/
├── Cargo.toml                      # workspace resolver = "2"
├── rust-toolchain.toml             # channel = "1.100.1", components = [rustfmt, clippy]
├── .cargo/config.toml              # target-dir, rustflags = ["-C", "target-cpu=native"]
├── crates/
│   ├── domain/                     # #![forbid(unsafe_code)] — murni, tanpa I/O
│   │   ├── chat.rs                 # ChatMessage, Role, ChatRequest, SamplingParams
│   │   ├── budget.rs               # TokenBudget, validate_budget(), effective_max_tokens()
│   │   ├── usage.rs                # Usage, FinishReason
│   │   ├── auth.rs                 # Principal, Scope, TenantId, ApiKeyId, AuthError
│   │   ├── model.rs                # ModelId, ModelDescriptor, ModelState
│   │   └── error.rs                # DomainError (thiserror)
│   ├── application/                # #![forbid(unsafe_code)] — use cases & port traits
│   │   ├── ports.rs                # TokenizerPort, ModelRuntime, ApiKeyStore, QuotaStore,
│   │   │                           # MetricsSink, ModelArtifactSource, Clock
│   │   ├── chat_service.rs         # validate → budget → template → tokenize → generate → usage
│   │   ├── embed_service.rs
│   │   ├── auth_service.rs         # issue/verify/rotate/revoke + dummy-hash timing path
│   │   └── admission.rs            # AdmissionController (slot + queue + timeouts)
│   ├── tokenizer/                  # adapter: tokenizers 1.0 + minijinja/hf-chat-template
│   │   ├── encoder.rs              # special-token policy, framing, budget
│   │   ├── chat_template.rs        # Jinja render, BOS-doubling guard
│   │   ├── stream_decode.rs        # DecodeStream + stop-sequence jail
│   │   └── sampling.rs             # validasi & logits processor
│   ├── candle-engine/              # adapter: candle-core 0.11.1 CPU
│   │   ├── loader.rs               # GGUF/safetensors load, digest & shape audit, RSS guard
│   │   ├── worker.rs               # dedicated OS thread, mpsc inbox, KV cache per request
│   │   ├── kv.rs                   # Cache wrapper, context window guard
│   │   └── generate.rs             # prefill/decode loop + cooperative CancellationToken
│   ├── auth/                       # adapter: HMAC, subtle, secrecy, zeroize, Argon2id (konsol)
│   │   ├── api_key.rs              # format, generator, hasher, constant-time verifier
│   │   ├── jwt.rs                  # OIDC/JWKS validator (fase lanjutan, di-skipped default)
│   │   ├── store.rs                # SQLite store (sqlx) + in-memory test store
│   │   └── ssrf.rs                 # IP classifier untuk artifact source
│   ├── http/                       # adapter: axum + tower
│   │   ├── router.rs               # build_router(state) → Router
│   │   ├── extractors.rs           # ApiKeyPrincipal / RequireScope (FromRequestParts)
│   │   ├── handlers/               # chat.rs, embeddings.rs, models.rs, health.rs
│   │   ├── sse.rs                  # Sse<ReceiverStream> + KeepAlive + [DONE]
│   │   ├── error.rs                # IntoResponse → OpenAI error envelope
│   │   └── middleware.rs           # request id, body/timeout limits, headers, catch_panic
│   ├── telemetry/                  # tracing JSON, Prometheus /metrics, RED + LLM metrics
│   ├── config/                     # figment: defaults → config.toml → APP_* env → CLI
│   └── server/                     # main.rs: wiring, startup validation, graceful shutdown
└── docs/
    ├── architecture/               # profil host, design, ADR
    ├── roadmap/                    # milestone detail (dari writing-plans)
    ├── harness/                    # test/eval harness & runbook
    └── superpowers/specs/          # arsip spesifikasi
```

**Aturan dependensi**: `domain` tidak boleh bergantung pada crate lain selain `thiserror`; `application` hanya bergantung pada `domain`; arah panah selalu ke dalam (*dependency inversion*). `unsafe` hanya diperbolehkan di `candle-engine` (FFI/mmap pustaka) dan harus didokumentasi dengan komentar `// SAFETY:`.

### 5.2 Alur Request `POST /v1/chat/completions`

```
Client
  │ Authorization: Bearer llm_dev_<prefix>.<secret>
  ▼
[tower] SetRequestId → CatchPanic → RequestBodyLimit(256 KiB) → Timeout
  ▼
[axum] RequireScope("inference:chat")  ── 401/403 (seragam, constant-time)
  ▼
[admission] cek slot & antrean (capacity=4, wait≤5s) ── 429 + Retry-After
  ▼
[chat_service]
  1. render chat template (minijinja) → string prompt
  2. tokenize: add_special_tokens = !template_emits_bos;
     encode_special_tokens = true (blokir injeksi <|...|> dari user)
  3. budget: prompt_tokens < context_window;
     max_tokens = min(req.max_tokens, context_window - prompt_tokens)
  4. kirim Job{ids, params, cancel, reply_tx} ke worker thread Candle
  ▼
[worker] prefill → loop decode:
  - cek cancel.is_cancelled() tiap token
  - logits processor (penalties → bias → temp/top-k/top-p)
  - sampel next token → DecodeStream → stop-sequence jail → mpsc delta
  ▼
[SSE] data: {"choices":[{"delta":{"content":"..."}}]}\n\n
      ... data: {"choices":[],"usage":{...}} (jika include_usage)
      ... data: [DONE]\n\n
  ▼
[telemetry] usage dicatat di server (meski client memutus stream)
```

### 5.3 Candle Engine & Admission Control

- **Satu dedicated OS thread** untuk **satu model pinned yang di-load saat startup** memegang `Pipeline` + `Cache` (`candle-transformers`), menerima `Job` via `std::sync::mpsc::Receiver`. Tokio **tidak pernah** menjalankan forward pass (`spawn_blocking` dilarang untuk inference panjang; thread khusus lebih mudah dibatalkan & diukur). Tidak ada hot-swap / eviksi model saat runtime; mode embedding dijalankan lewat profile/binary terpisah (`--profile embed`).
- **Cancellation**: `tokio_util::sync::CancellationToken` diperiksa di loop token; saat receiver SSE di-drop, token dicancel dan KV cache dibebaskan. Tidak ada `std::process::abort` atau `panic` untuk pembatalan.
- **Admission**: `Semaphore(1)` untuk slot inference, antrean bounded `mpsc::channel(4)`, `tokio::time::timeout` untuk menunggu slot & total durasi generate (default 120 s), batas `max_tokens` (default 256, hard 512) dan `max_model_len` (default 1024).
- **Startup guard**: sebelum menerima koneksi, verifikasi ukuran file model ≤ `memory_budget_bytes`, hitung/sha256 digest yang di-pin di `models.toml`, cek tensor shapes/finiteness, lalu ukur RSS; gagal cepat (*fail-fast*) jika melebihi batas.

## 6. Subsistem Tokenizer

| Aspek | Keputusan | Rasional |
|---|---|---|
| Crate | `tokenizers = "1.0"` dengan feature minimal (`bpe`, `unigram`, `serialize`) | 1.0 modular, immutable, `DecodeStream` tersedia |
| Special token | `encode_special_tokens = true` untuk input user; `add_special_tokens` mengikuti apakah chat template sudah memancarkan `bos_token` | Mencegah *control-token injection* & BOS doubling |
| Chat template | `minijinja` (+ shim `.strip()`, `namespace()`); sumber `tokenizer_config.json` / `chat_template.jinja`; **tidak** menerima template dari request | Jinja évaluasi pada data terstruktur, bukan string arbitrary user |
| Budget | `prompt_tokens = ids.len()`; tolak jika `>= context_window`; `effective_max_tokens = min(req, window - prompt)` | Menutup `u32::MAX` DoS & menjaga indeks RoPE/KV |
| Detokenization | `DecodeStream` + sliding window, seed dengan ekor prompt token | UTF-8 multi-byte & `▁`/`##` tidak rusak |
| Stop sequences | Jail buffer `max(stop.len()) - 1` byte pada teks terdekode + stop token IDs | Stop yang terpotong antar-token tetap terdeteksi |
| Sampling | `candle_transformers::generation::Sampling` + validasi finite: `temp≥0`, `top_p∈(0,1]`, `0<top_k≤vocab`, bias key `< vocab` | Tolak NaN/Inf & nilai di luar rentang sebelum mask |
| Structured output | `llguidance` ditunda ke M6 (setelah streaming stabil) | Menambah kompleksitas grammar mask pada CPU 2-core |

## 7. Autentikasi & Keamanan API

### 7.1 API Key (aktif sejak M2)
- Format: `llm_<env>_<8-byte hex prefix>.<32-byte base62 secret>`; prefix dipakai untuk lookup indeks tunggal & deteksi secret scanner.
- Penyimpanan: `HMAC-SHA256(pepper, secret)` dengan `pepper` dari KMS/Vault/file rahasia di luar DB. **Bukan Argon2id** (kunci adalah bearer token entropi ≥256 bit; Argon2id per-request = vektor CPU DoS). Argon2id (`m=19456, t=2, p=1`) hanya untuk password konsol admin di masa depan.
- Verifikasi: `SELECT` berdasarkan `key_prefix` → `subtle::ConstantTimeEq`. Untuk prefix miss, tetap jalankan verifikasi terhadap *dummy digest* agar timing tidak membocorkan keberadaan prefix. `secrecy::SecretString` + `zeroize` untuk plaintext.
- Error seragam `401 Unauthorized` untuk malformed / unknown / expired / revoked; `403 Forbidden` hanya untuk authenticated-but-insufficient-scope; `404` untuk akses lintas-tenant (menghindari existence oracle).
- Lifecycle: `scopes`, `model_allowlist`, `rate_tier`, `token_quota`, `spend_cap`, `expires_at` (default 90 hari), `revoked_at`; rotasi dengan *overlap window* (A+B aktif → revoke A), cache revokasi TTL pendek. **Operasi issue/rotate/revoke/list dilakukan lewat CLI `orkestra-admin`** (bukan HTTP admin route); pepper berasal dari `APP_AUTH_PEPPER` / `APP_AUTH_PEPPER_FILE`.
- Extractor `FromRequestParts` membuat auth **wajib secara compile-time** untuk setiap handler; middleware hanya untuk request-id & pre-check. Kredensial hanya di `Authorization: Bearer` / `X-API-Key`, **tidak pernah** di query string.

### 7.2 OIDC / JWT (fase lanjutan, M7)
- OAuth 2.0 client credentials + `at+jwt` (RFC 9068/9700), JWKS terikat `iss`, allowlist algoritma per issuer, tolak `alg:none`, `jwk`, `jku`, `x5u`, cek `aud`/`exp`/`nbf`/`typ`, refresh JWKS ter-throttle saat `kid` baru.

### 7.3 Hardening (OWASP API & LLM Top 10)

| Risiko | Mitigasi di desain |
|---|---|
| API4 / LLM06 *Unbounded Consumption* | Body limit, prompt token cap, `max_tokens` cap, kuota token/menit & hard spend cap, timeout, queue depth, `Retry-After` |
| API1/3/5 BOLA/BFLA | `tenant_id` dari principal, bukan body; `#[serde(deny_unknown_fields)]`; route admin terpisah + scope |
| API2 Broken Auth | constant-time, seragam 401, tanpa key di URL |
| API7 SSRF | **Hanya** `hub://` / `file://` dengan allowlist repo + pinned commit SHA; tolak URL user; blokir `.pt`/`.pth`/`.npz`; verifikasi SHA-256 |
| API8 Injection | `encode_special_tokens=true`, template dari file tepercaya, `sqlx` parameterized, `tower_http::catch_panic` |
| API9 Inventory | OpenAPI generated di CI, `/metrics` & `/readyz` terikat `127.0.0.1`, semua environment memakai auth yang sama |
| API10 Unsafe Consumption | Batas ukuran unduhan & rasio dekompresi, checksum wajib |

Default jaringan: bind **`127.0.0.1:3000`**, TLS opsional via `axum-server` + `rustls` (sertifikat disediakan operator); TLS produksi di-terminasi proxy tepercaya dengan hop internal terenkripsi.

Header respons: `X-Content-Type-Options: nosniff`, `Cache-Control: no-store`, `Referrer-Policy: no-referrer`, `X-Frame-Options: DENY`, `x-request-id`. Logging **tidak pernah** mencatat header auth, prompt, body, atau kunci; hanya `key_prefix`, `tenant_id`, token count, latensi, status.

## 8. API Surface (Kompatibel OpenAI)

| Endpoint | Fase | Catatan |
|---|---|---|
| `GET /healthz` | M1 | liveness |
| `GET /readyz` | M1 | model & tokenizer ter-load, slot siap |
| `GET /metrics` | M4 | Prometheus, bind internal |
| `GET /v1/models`, `GET /v1/models/{id}` | M3 | dari `models.toml` |
| `POST /v1/chat/completions` (JSON + SSE) | M3–M4 | `stream_options.include_usage` |
| `POST /v1/completions` | M5 | legacy adapter |
| `POST /v1/embeddings` | M5 | model embedding terpisah / eviksi |
| `POST /v1/responses` + cancel | M7 | opsional |

Error envelope seragam:
```json
{"error":{"message":"...","type":"invalid_request_error","param":"max_tokens","code":"invalid_value"}}
```
dengan `x-request-id`. Tidak pernah membocorkan stack trace / path internal.

## 9. Konfigurasi, Observabilitas, Shutdown

- **Config** (`figment`): `config/default.toml` → `config/config.toml` → `APP_*` env → `clap`; divalidasi menjadi `Config` tertyped saat startup; fail-fast untuk pepper/model path yang hilang.
- **Telemetri** (`tracing` JSON + Prometheus): RED + LLM metrik: `ttft_seconds`, `tpot_seconds`, `prefill_tokens`, `completion_tokens`, `queue_depth`, `kv_cache_utilization`, `cancellations_total`, `auth_rejections_total`, `rss_bytes`.
- **Graceful shutdown**: `SIGTERM`/`ctrl_c` → hentikan accept → broadcast cancel ke stream aktif → drain deadline 10 s → flush telemetry → exit 0.

## 10. Strategi Testing (Unit Test per Fitur)

Setiap fitur yang diimplementasikan **wajib** memiliki unit test di modul yang sama (`#[cfg(test)] mod tests`), ditambah integrasi/property sesuai risiko.

| Fitur | Unit test | Integrasi / lain |
|---|---|---|
| Budget & validasi sampling | batas `u32::MAX`, NaN/Inf, `prompt >= window`, `top_p` invalid | `proptest` invariant `max_tokens ≤ window - prompt` |
| Tokenizer & template | BOS doubling, special-token escaping, decode round-trip | `insta` snapshot template; `proptest` UTF-8 split |
| Stream decode & stop jail | token multi-byte terpecah, stop terpotong | `proptest` arbitrary token sequence → valid UTF-8 |
| API key & auth | format, HMAC round-trip, single-byte diff, dummy-hash path | `tower::ServiceExt::oneshot` matriks 401/403/404; timing test release build |
| Admission & cancellation | semaphore/queue penuh, timeout | integrasi SSE disconnect → worker berhenti |
| Candle loader | digest mismatch, ukuran > budget, shape invalid | fixture model mini (`tiny-random`) di `tests/fixtures/` |
| HTTP & SSE | error envelope, `x-request-id`, header aman | `insta` snapshot JSON/SSE frame |
| SSRF classifier | loopback, RFC1918, link-local, IPv4-mapped IPv6, NAT64 | `proptest` IP canonicalization |

Tool: `cargo nextest`, `rstest`, `mockall`, `proptest`, `insta`, `criterion`, `cargo llvm-cov`, `cargo fuzz` (terjadwal), `cargo audit`, `cargo deny`, `cargo geiger`.

## 11. Supply Chain &Unsafe Policy

- `Cargo.lock` & `rust-toolchain.toml` di-commit; build dengan `--locked`.
- CI gate: `cargo fmt --check`, `cargo clippy --workspace --all-targets -- -D warnings`, `cargo test --workspace`, `cargo audit`, `cargo deny check`, `cargo geiger` (inventarisasi `unsafe`).
- `#![forbid(unsafe_code)]` di semua crate kecuali `candle-engine`; setiap `unsafe` wajib punya `// SAFETY:` dan dibenarkan oleh review.
- Hanya `safetensors` / `gguf`; `.pt`/`.pth`/`.npz` diblokir. Digest model di-pin di `models.toml`.

## 12. Risiko Utama & Mitigasi

| Risiko | Dampak | Mitigasi |
|---|---|---|
| WSL 3,7 GiB + model 1B Q4 ≈1 GB + overhead | OOM | Model ≤1B, RSS guard startup, 1 slot, `max_model_len` ≤1024, swap 1 GiB |
| CPU 2-core lambat | Timeout / antrean penuh | Default `max_tokens=256`, timeout 120 s, queue 4, pesan 429 jelas |
| Candle 0.11.1 bug x86_64 (fixed di main, belum rilis) | Build gagal di <1.94 | Pin Rust 1.100.1; pantau rilis 0.11.2 |
| `tokenizers` 1.0 API berbeda dari 0.x | Integrasi meleset | Kunci `tokenizers = "1.0"` & baca docs 1.0 saat implementasi |
|client memutus SSE di tengah generate | Kebocoran thread/KV | `CancellationToken` + drop receiver + tes integrasi |

## 13. Keputusan yang Diambil sebagai Architect (Call)

1. Bind default `127.0.0.1:3000` (bukan `0.0.0.0`).
2. SQLite + penyimpanan kuota in-memory untuk fase awal (bukan Redis) — cukup untuk single-host.
3. Satu model aktif pinned saat startup, 1 slot inference; embeddings lewat profile/binary terpisah (tanpa eviksi runtime).
4. OIDC/JWKS & `llguidance` ditunda ke fase lanjutan (M6–M7), tetapi **port**-nya disiapkan sejak M1.
5. "Harness" diartikan sebagai: `opencode.jsonc` + `AGENTS.md` + `.opencode/agents`, `.opencode/commands`, serta dokumentasi test/eval harness di `docs/harness/`.

### 13.5 Keputusan Tambahan (Hasil Builder Check — Architect Call)

- **Kuota awal (Q4)**: per API key — `requests_per_minute = 60`, `tokens_per_minute = 2000`, `tokens_per_day = 50000`, **tanpa spend cap / pricing** (billing adalah non-goal). Counter disimpan di SQLite dengan cache in-memory; hilangnya counter saat restart dapat diterima pada fase single-host. Pelanggaran → `429 Too Many Requests` + `X-RateLimit-*` + `Retry-After`. Pemeriksaan kuota terjadi **setelah** auth dan **sebelum** tokenization/admission; penghitungan token aktual diperbarui setelah generation selesai/dibatalkan.
- **Pembatalan SSE & usage (Q5)**: saat client memutus SSE, worker **membatalkan segera** (cooperative check antar-token), membebaskan KV cache, dan mencatat **partial usage** hanya untuk token yang benar-benar sudah di-sample & dikirim ke kanal. Ini menghilangkan kontradiksi §5.2 ("meski client memutus stream" → dimaksudkan: usage parsial tetap dicatat, bukan generasi sampai selesai).
- **Subset OpenAI yang didukung (Q6)**: `content` string saja; role `system`, `developer` (dipetakan ke system), `user`, `assistant`, `tool`; `stop` string atau array string; `n = 1` saja; `seed` diterima untuk RNG deterministik; `max_completion_tokens` diterima sebagai alias `max_tokens`; `logprobs`, `response_format`, `n > 1`, dan content-array ditolak dengan `400 invalid_request_error` (param eksplisit) hingga fase lanjutan. `#[serde(deny_unknown_fields)]` dipakai pada request struct; `stream_options.include_usage = true` menghasilkan satu chunk usage terakhir sebelum `[DONE]`.

### 13.6 Keputusan Pengguna (Builder Check — Theirs)

- **Cakupan roadmap (Q1)**: roadmap **M0–M7 seluruhnya detail**, termasuk `llguidance` (M6), OIDC/JWKS & `/v1/responses` (M7) dengan kriteria kelulusan & test suite lengkap. Implementasi tetap bertahap dengan persetujuan per milestone.
- **Model runtime (Q2)**: **satu model pinned saat startup** (dari `config/models.toml`), tanpa hot-swap/eviksi; `/v1/models` hanya mengembalikan model aktif; mode embedding memakai profile/binary terpisah. `/readyz` false sampai model & tokenizer selesai dimuat; selama proses berjalan tidak ada transisi model.
- **Bootstrap & admin (Q3)**: **CLI admin `orkestra-admin`** untuk `key issue|rotate|revoke|list` dan `model fetch|verify` (digest + ukuran + checksum), **tanpa HTTP admin route**. HMAC pepper dibaca dari `APP_AUTH_PEPPER` atau file rahasia di luar DB (`APP_AUTH_PEPPER_FILE`); startup gagal cepat bila tidak ada. API key pertama dibuat via `orkestra-admin key issue`; test/dev memakai key seeded oleh harness, bukan hardcoded di kode produksi.

## 14. Yang Masih Terbuka untuk Builder

- Pilihan model konkret & commit SHA HuggingFace yang di-pin (usulan awal: `Qwen/Qwen2.5-0.5B-Instruct` GGUF Q4_K_M untuk M3; `sentence-transformers/all-MiniLM-L6-v2` untuk embeddings M5).
- Format penyimpanan key: SQLite via `sqlx` sejak M2 (rekomendasi architect, disetujui implisit lewat keputusan CLI admin).
- Strategi `rust-toolchain.toml`: pin exact `1.100.1` (disarankan) vs `stable`.

---

## Lampiran: Referensi Riset Utama

- Candle 0.11.1: https://github.com/huggingface/candle · https://crates.io/crates/candle-core
- Candle MSRV/security: https://github.com/huggingface/candle/issues/3708 · PR #3556/#3585/#4097
- `tokenizers` 1.0: https://huggingface.co/docs/tokenizers/api/rust · https://github.com/huggingface/tokenizers/releases/tag/v1.0.0
- `hf-chat-template`: https://github.com/GregoryBolshakov/hf-chat-template
- `llguidance`: https://github.com/guidance-ai/llguidance
- OWASP API Top 10 2023: https://owasp.org/API-Security/editions/2023/en/0x11-t10
- OWASP LLM Top 10 2026: https://genai.owasp.org/top-10-for-llm-applications-2026
- RFC 9700 / 9068 / 8725bis: https://oauth.net/2/oauth-best-practice/
- OpenCode V2 config: https://opencode.ai/docs/config
