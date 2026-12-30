# 00 — Analisa & Arsitektur Persiapan Klien Android

> Status: **Desain persiapan disetujui untuk dijadikan acuan proyek di repository ini** (belum implementasi kode; Fase 0 disinkronkan 2026-12-29 dengan ADR-0003)
> Tanggal: 2026-12-28
> Prasyarat baca: `docs/architecture/01-design.md`, `docs/01-api-contract.md`

---

## 1. Intent & Why

Proyek `orkestra` sudah menyediakan API kompatibel OpenAI (chat, completions, responses, embeddings, models) dengan autentikasi API key, kuota, streaming SSE, structured output, dan tool calling. Saat ini belum ada klien native yang memanfaatkan seluruh fungsi tersebut.

Tujuan dokumen ini: menyiapkan **aplikasi Android native Kotlin** yang:

- Menjadi klien lengkap untuk semua fungsi HTTP server `orkestra` (bukan sekadar chat UI).
- Mengikuti **MVVM + Clean Architecture** dengan **Koin** sebagai DI dan **Room** sebagai database lokal.
- Aman secara default: API key tidak bocor ke log/backup/database, tidak ada cleartext di release, tidak ada retry berbahaya untuk request generasi.
- Dikembangkan di **repository ini (`instrumen/`)**, terpisah dari repository server `orkestra` — tanpa mengubah server dan tanpa menambahkan kode Android ke repository `orkestra`.

Dokumen ini adalah *design/preparation*. Rencana eksekusi pembuatan proyek Android di repository ini ada di `03-external-project-roadmap.md`.

## 2. Goals, Non-Goals, Anti-Goals

### Goals

- G1 — Semua endpoint yang relevan untuk klien dapat diakses: `/healthz`, `/readyz`, `/v1/models`, `/v1/models/{id}`, `/v1/chat/completions` (JSON & SSE), `/v1/completions` (JSON & SSE), `/v1/responses` (JSON & SSE), `GET /v1/responses/{id}`, `POST /v1/responses/{id}/cancel`, `/v1/embeddings`, dan opsional `/metrics` untuk diagnostik.
- G2 — Fitur generasi lengkap: streaming incremental, stop/cancel, sampling (`temperature`, `top_p`, `top_k`, `max_tokens`, `repetition_penalty`, `seed`, `stop`), `stream_options.include_usage`, structured output (`json_object`, `json_schema` strict), dan tool calling (`tools`, `tool_choice`, delta `tool_calls`).
- G3 — Riwayat lokal persisten (Room): percakapan, pesan, status streaming, tool call, usage, cache model, record Responses, riwayat embedding (opt-in).
- G4 — Arsitektur modular MVVM + Clean: `presentation → domain ← data`, UDF (`UiState` + event), repository interface di domain, implementasi data di layer data; DI Koin tanpa service locator di ViewModel.
- G5 — Auth client aman: API key provisioning di luar aplikasi, penyimpanan dengan Android Keystore, header-only bearer, redaksi log, penanganan 401/403/429/503 yang eksplisit; OIDC/JWT disiapkan sebagai ekstensi.
- G6 — Konektivitas yang realistis terhadap batasan server loopback-only (emulator, `adb reverse`, tunnel) dan dukungan HTTP debug/HTTPS release.
- G7 — Strategi pengujian lengkap: unit, MockWebServer untuk kontrak REST/SSE, Room DAO/migrasi, Koin verification, Compose UI test, dan acceptance test terhadap server nyata.

### Non-Goals (persiapan ini)

- Menulis kode Android, membuat proyek Gradle, atau menambahkan modul Android ke repository `orkestra`.
- Mengubah server (bind non-loopback, CORS, admin HTTP, endpoint login/registrasi).
- Menjalankan model LLM di perangkat Android (inference tetap di server CPU).
- Fitur sosial/kolaborasi/multi-user cloud, sinkronisasi dua arah, analytics pihak ketiga, atau billing.
- Tool execution otomatis berbahaya (shell, akses file) di perangkat; tool calling server hanya menghasilkan argumen, eksekusi tetap tanggung jawab klien.

### Anti-Goals (gagal meski aplikasi "jalan")

- API key tersimpan plaintext di Room/SharedPreferences/log/crash report/URL query.
- Aplikasi mengirim key di query string (`?api_key=...`) — server memang mengabaikannya dan akan 401.
- Retry otomatis untuk POST generasi setelah timeout/koneksi putus, sehingga terjadi duplikasi request/kuota.
- Streaming menampilkan `U+FFFD` karena memotong byte UTF-8 per chunk alih-alih decode incremental.
- `max_tokens`/input tidak dibatasi sehingga request ditolak 413/400 secara membingungkan atau memenuhi kuota tanpa disadari.
- Aplikasi mengandalkan `10.0.2.2` untuk release/perangkat fisik tanpa mekanisme koneksi yang benar.
- Menyimpan seluruh prompt/riwayat sensitif ke cloud backup tanpa persetujuan pengguna.

## 3. Constraints dari Server & Host

| Constraint | Fakta server | Implikasi desain Android |
|---|---|---|
| Bind loopback-only | `server.bind` default `127.0.0.1:3000`; validasi menolak non-loopback | Tidak bisa diakses langsung lewat IP LAN. Gunakan emulator `10.0.2.2`, `adb reverse`, atau tunnel/reverse proxy di luar server. |
| Dua profil terpisah | `chat` → model `pinned`; `embed` → model `pinned-embed`; proses terpisah, default biasanya port 3000/3001 | `ServerProfile` menyimpan dua base URL; fitur embeddings aktif hanya bila `embedBaseUrl` diisi. Endpoint chat di profil embed → `503 model_unavailable`; embeddings di profil chat → `503` untuk model `pinned-embed` (model lain → `404`). |
| Auth API key | Format `llm_<env>_<8hex>.<43 base62>`; dibuat via `orkestra-admin key issue` (bukan HTTP) | Aplikasi tidak punya halaman registrasi/login API key. Pengguna menempelkan key dari CLI (atau provisioning QR di masa depan). Key disimpan aman di perangkat. |
| Scope | `inference:chat` untuk chat/completions/responses; `models:read` untuk models/embeddings | Key default `inference:chat,models:read` cocok untuk semua fitur. UI harus menjelaskan 403 scope. |
| Model allowlist | Key default allowlist `["pinned"]`; aplikasi memakai model dari `/v1/models`, bukan hardcode buta | Simpan model aktif per profil; validasi respons 403. Embeddings handler memeriksa model `pinned-embed` di handler, bukan allowlist. |
| Kuota | Per key: 60 req/menit, 2.000 token/menit, 50.000 token/hari; *semua* request ber-scope (termasuk `GET /v1/models`, `GET /v1/responses/{id}`, `cancel`) memesan slot request | Hindari polling agresif. Cache daftar model. Hormati `Retry-After`, `X-RateLimit-Remaining`, `X-RateLimit-Reset`. Tampilkan status kuota lokal. |
| Batas ukuran | Body default 256 KiB; tool ≤16, schema ≤64 KiB; prompt < context window (default 1024); `max_tokens` default 256, hard cap 512; embedding input 1..=64 string, dimensi harus native | Validasi di UI sebelum kirim. Tampilkan error 400/413 dengan pesan yang jelas. Jangan menawarkan nilai di luar batas tanpa peringatan. |
| Timeout | Middleware request timeout 120 s; admission wait 5 s; antrean 1 slot + 4; keep-alive SSE 10 s | Timeout HTTP JSON > 120 s (mis. 130 s); SSE read timeout > keep-alive (mis. 30 s) + watchdog total; tombol Stop membatalkan call. |
| Respons API terbatas | `/v1/models` hanya `{id, object, created, owned_by}`; tidak ada `context_window`/limits/daftar scope | Kapabilitas server dikonfigurasi manual di profile/advanced settings (default aman: context window 1024, max_tokens 256, hard cap 512) dan/atau ditampilkan sebagai catatan. |
| Responses store | `ResponseStore` in-memory, TTL 1 jam, hilang saat restart server; `store=false` dihapus setelah selesai | Record Responses di Room hanya cermin lokal sementara; status "remote mungkin sudah kedaluwarsa" setelah TTL/404. Riwayat chat utama tetap di Room. |
| Tool calling | Delta `tool_calls` saat ini hanya dipancarkan pada mode streaming dengan `tool_choice` bentuk `required`/`function` (bukan auto/none); respons non-streaming hanya berisi `message.content` | UI tool calling memakai SSE. Untuk `auto`/`none`, tampilkan sebagai chat biasa dan jelaskan perilaku aktual. |
| Structured output | `response_format: json_object` atau `json_schema` strict; pelanggaran skema → `400 param=response_format` | Sediakan editor JSON Schema + validasi lokal; streaming tetap bisa dipakai, hasil akhir divalidasi `serde_json`/parser lokal. |
| Error envelope | Mayoritas JSON `{"error":{message,type,param,code}}` + `x-request-id`; 413 dari body limit bisa berupa respons non-envelope | Error mapper harus menangani body non-JSON/ kosong berdasarkan status + header. |
| Audit/log | Server tidak mencatat prompt/key/body | Aplikasi juga tidak boleh mencatat prompt/key; logging debug hanya metadata dan header diredaksi. |
| TLS opsional | Server mendukung TLS via `APP_TLS_CERT`/`APP_TLS_KEY` (rustls, TLS 1.2/1.3) | Release wajib HTTPS; debug boleh HTTP lokal dengan network security config khusus. |

## 4. Pendekatan yang Dipertimbangkan

| # | Pendekatan | Kelebihan | Kekurangan | Keputusan |
|---|---|---|---|---|
| A | **Single-module MVVM + Room + Koin** (semua di `app`) | Cepat mulai, konfigurasi Gradle sederhana | Batas layer mudah bocor; fitur banyak (chat, responses, embeddings, tools) membuat paket saling bergantung; sulit diuji terisolasi | Ditolak sebagai target akhir; boleh hanya untuk spike awal |
| B | **Modular Clean Architecture: `app` + `core:*` + `feature:*`**, Compose, Retrofit/OkHttp, Koin, Room | Batas dependensi jelas; fitur dapat dikembangkan/diuji terpisah; cocok untuk permukaan API yang luas | Build time sedikit lebih lama; butuh disiplin modul & version catalog | **DIPILIH** |
| C | Modular dengan **Ktor Client** (bukan OkHttp/Retrofit) | Kotlin-first, SSE plugin tersedia, multiplatform-friendly | Tim Android umumnya lebih familiar OkHttp/Retrofit; ekosistem interceptor/SSE OkHttp matang; tidak ada kebutuhan multiplatform | Ditolak untuk fase awal; `NetworkClient` diabstraksi agar bisa ditukar |
| D | **XML Views + ViewBinding** (bukan Compose) | Stabil, tooling matang | Lebih verbose untuk UI streaming/tool call dinamis; state UDF manual | Ditolak; Compose dipilih sebagai default native modern |
| E | Android menyimpan riwayat di server via `/v1/responses` | Tanpa DB lokal | Server in-memory TTL 1 jam, lintas tenant terisolasi, tidak ada endpoint list/history, tidak menyimpan chat completions | Ditolak; **local-first Room** dipilih |

**Keputusan arsitektur (architect call):**

- Bahasa: Kotlin; UI: Jetpack Compose + Material 3; navigasi: Navigation Compose.
- Presentasi: MVVM dengan UDF (`UiState` immutable + `UiEvent`/`UiIntent`).
- DI: Koin (modul per layer + `viewModelOf`).
- Jaringan: OkHttp + Retrofit + kotlinx.serialization + `okhttp-sse` (atau streaming manual di atas OkHttp) untuk SSE.
- Database: Room + KSP, skema diekspor, migrasi eksplisit.
- Kredensial: Android Keystore (AES-GCM/Tink AEAD) + DataStore untuk ciphertext; **tidak** di Room.
- Baseline SDK (**terkunci D11**): `minSdk 26` (Android 8.0), `compileSdk`/`targetSdk` = **33**; versi library dipin di `gradle/libs.versions.toml` proyek ini sesuai matriks ADR-0003 (pasangan resmi compileSdk 33 + JDK 17). TLS 1.2+ tersedia di minSdk 26.

## 5. Arsitektur Sistem Android

### 5.1 Diagram Lapisan

```text
┌──────────────────────────────────────────────────────────────────────┐
│ app (composition root)                                               │
│  MainActivity · NavHost · Theme · Koin startKoin · App-scoped        │
│  GenerationCoordinator · WorkManager/retensi (opsional)              │
└───────────────────────────────┬──────────────────────────────────────┘
                                │ depends on
┌───────────────────────────────▼──────────────────────────────────────┐
│ feature:* (presentation + domain + data per fitur)                  │
│  presentation: Screen (Compose), ViewModel, UiState, UiAction        │
│  domain:       model, repository interface, use case                 │
│  data:         repository impl, remote API, local DAO, mapper        │
│  Fitur: chat · responses · completions · embeddings · models ·       │
│         connections · diagnostics                                    │
└───────────────┬───────────────────────────────┬──────────────────────┘
                │ depends on                    │ depends on
┌───────────────▼──────────────┐  ┌─────────────▼──────────────────────┐
│ core:model                   │  │ core:network                       │
│  pure Kotlin: ChatMessage,   │  │  Retrofit API, OkHttp factory,     │
│  SamplingParams, ToolSpec,   │  │  AuthInterceptor, SSE parser,      │
│  AppError, Usage, Profile    │  │  DTO + mapper, error mapper        │
└──────────────────────────────┘  ├────────────────────────────────────┤
                                  │ core:database (Room entities/DAO)  │
                                  │ core:datastore (settings + secure  │
                                  │ credential store / Keystore)       │
                                  │ core:common (dispatchers, clock,   │
                                  │ Result/AppError helpers)           │
                                  │ core:designsystem (theme, komponen)│
                                  └────────────────────────────────────┘
```

**Aturan dependensi:**

- `core:model` tidak bergantung pada Android/Retrofit/Room.
- `feature:*:domain` hanya bergantung pada `core:model` (dan utilitas coroutine bila perlu), bukan Retrofit/Room.
- `feature:*:data` mengimplementasikan repository interface domain dan boleh bergantung pada `core:network`, `core:database`, `core:datastore`, `core:model`.
- `feature:*:presentation` hanya bergantung pada domain/use case + Compose/designsystem; tidak mengimpor DTO atau entity Room.
- `feature` tidak saling bergantung langsung; komunikasi lintas fitur lewat `core:model`/repository di `core` atau navigasi di `app`.
- `app` merakit semua modul Koin dan navigasi; tidak ada logika bisnis di `app`.

### 5.2 Struktur Modul Proyek Eksternal

```text
instrumen/                      # repository proyek ini (di luar repo server orkestra)
├── settings.gradle.kts
├── gradle/libs.versions.toml
├── app/
│   └── src/main/kotlin/.../app/      # MainActivity, App, navigation, di/
├── core/
│   ├── common/                       # DispatcherProvider, Clock, AppResult
│   ├── model/                        # domain model murni
│   ├── network/                      # API, DTO, SSE, auth interceptor, TLS
│   ├── database/                     # Room database, entity, DAO, converter
│   ├── datastore/                    # settings DataStore + credential store
│   └── designsystem/                 # theme, komponen streaming/markdown
└── feature/
    ├── connections/                  # profil server, kredensial, health/ready
    ├── chat/                         # riwayat, chat JSON/SSE, sampling, tools
    ├── responses/                    # Responses API lifecycle
    ├── completions/                  # legacy text completions
    ├── embeddings/                   # embeddings + cosine/vector tools
    ├── models/                       # daftar/detail model
    └── diagnostics/                  # health/ready/metrics (developer mode)
```

Catatan: untuk mempercepat fase awal, `feature:*` boleh dimulai sebagai package di dalam satu modul `:features` lalu dipecah; namun batas `presentation/domain/data` tetap wajib sejak awal.

### 5.3 Pola MVVM + UDF

Setiap layar memiliki:

- `UiState` immutable (data class) yang di-expose `StateFlow<UiState>`.
- `UiAction`/`UiIntent` sealed interface dari UI ke ViewModel (tombol kirim, stop, ubah parameter, pilih model, dll.).
- `UiEffect` opsional (one-off: snackbar, navigasi, share) via `Channel`/`SharedFlow`.
- ViewModel memanggil **use case**; tidak pernah memanggil Retrofit/DAO langsung.
- UI hanya merender state dan mengirim action; `collectAsStateWithLifecycle()`.

Contoh alur kirim chat:

```text
ChatScreen --UiAction.Send--> ChatViewModel
  -> SendChatUseCase    (validasi input, budget, bentuk request)
  -> ChatRepository     (interface di domain)
       ├─ MessageDao/ConversationDao (simpan pesan user + placeholder assistant)
       ├─ StreamChatUseCase -> ChatApi (OkHttp/Retrofit/SSE)
       ├─ SSE assembler (delta content/tool_calls/usage/finish)
       └─ MessageDao/ToolCallDao/UsageEventDao (persist berkala + final)
  <- Flow<ChatStreamUpdate> (delta, toolCall, usage, selesai, error, cancelled)
  <- UiState baru -> Compose recompose
```

### 5.4 Streaming & Lifecycle

Masalah utama: rotasi layar, navigasi keluar, atau process death saat stream berjalan.

**Keputusan:** stream dimiliki oleh **`GenerationCoordinator` application-scoped** (Koin `single`), bukan langsung oleh ViewModel.

- `GenerationCoordinator` menyimpan map `requestId -> ActiveGeneration` dengan `StateFlow<GenerationSnapshot>`; ViewModel melakukan `flatMapLatest`/observe snapshot untuk percakapan aktif.
- Saat pengguna menekan **Stop**:
  - Chat/Completions SSE: tutup `EventSource`/call (`cancel()`), server membatalkan worker secara kooperatif; simpan parsial konten dan tandai `finishReason = cancelled`/status `CANCELLED`. Usage final mungkin tidak diterima karena koneksi ditutup lebih dulu; jangan mengarang angka.
  - Responses: panggil `POST /v1/responses/{id}/cancel` (idempoten) lalu tutup stream; perbarui status lokal `cancelled`; tangani kasus id belum diketahui dengan menunggu event pertama yang membawa id.
- Saat ViewModel di-clear karena navigasi: stream **tetap berjalan** di coordinator dan tersimpan ke Room saat selesai; UI berikutnya mengambil state dari DB/coordinator. Ini mencegah kehilangan hasil karena pindah layar.
- Saat aplikasi di-background: proses dapat ditangguhkan/dibunuh OS. Untuk v1, stream aktif berjalan selama proses hidup; jika butuh keandalan lebih tinggi, tambahkan foreground service bertipe `dataSync` (opsional fase lanjut) atau kata pengantar "jendela sempit". Tidak ada resume otomatis stream chat setelah reconnect (akan menduplikasi generasi).
- Persistensi selama stream di-throttle (mis. 150–250 ms) dan selalu di-flush saat selesai/gagal/cancel; jangan menulis DB per token.
- Backpressure: channel berkapasitas terbatas (mis. 64); jika konsumen UI lambat, coordinator tetap mengakumulasi teks dan hanya meng-update UI secara terkoalesensi.

### 5.5 Koin DI

Rencana modul Koin (didefinisikan di proyek ini):

| Modul Koin | Isi | Scope |
|---|---|---|
| `appModule` | `GenerationCoordinator`, `Clock`, `DispatcherProvider`, navigasi | single |
| `networkModule` | `Json`, `OkHttpClient` factory, `Retrofit`/API factory per base URL, `AuthInterceptor`, `ErrorMapper`, `ApiClientFactory` | single/factory |
| `databaseModule` | `AppDatabase`, semua DAO, `Room` migration | single |
| `storageModule` | `SettingsDataStore`, `KeystoreCredentialStore`, `CredentialProvider` | single |
| `repositoryModule` | `ServerProfileRepository`, `CredentialRepository`, `ChatRepository`, `ResponsesRepository`, `CompletionsRepository`, `EmbeddingsRepository`, `ModelsRepository`, `UsageRepository` | single |
| `useCaseModule` | use case stateless (factory) | factory |
| `feature*Module` | ViewModel per layar (`viewModelOf`) | viewModel |

Aturan:

- Constructor injection (Koin `get()`), tanpa service locator di dalam ViewModel/domain.
- `ApiClientFactory` membuat/meng-cache API interface berdasarkan `baseUrl` + credential aktif; saat profil aktif/kredensial berubah, cache di-invalidate.
- `AuthInterceptor` membaca kredensial dari `CredentialProvider` (bukan menyimpan key di singleton tak terenkripsi).
- Verifikasi graf Koin diuji di JVM/instrumented test (Koin `verify()`/`checkModules`) agar semua dependensi resolve.

### 5.6 Jaringan, SSE, dan Penanganan Error

- **Retrofit** untuk endpoint JSON `GET`/`POST`; **OkHttp `EventSource`** atau `Call` streaming untuk SSE.
- Satu `OkHttpClient` dasar (connection pool, HTTP/2, TLS) + turunan konfigurasi timeout:
  - JSON unary: `connectTimeout` 10 s, `readTimeout` 130 s, `callTimeout` 130 s (server 120 s + margin).
  - SSE: `connectTimeout` 10 s, `readTimeout` 30 s (server keep-alive 10 s), `callTimeout` 0 (tanpa batas total) + watchdog aplikasi 130 s/atau sampai selesai; batalkan segera saat Stop.
- `AuthInterceptor`: menambahkan `Authorization: Bearer <token>` per request; jika token/credential tidak ada → gagal lokal `AppError.NotAuthenticated` tanpa mengirim request. Tidak menambahkan query param.
- **DTO terpisah dari domain model.** `Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = false }` untuk toleran terhadap field baru server; request DTO hanya mengirim field yang dikenal server (server menolak field tak dikenal).
- **Error mapper** memetakan status + envelope + header ke sealed `AppError`:
  - `400 invalid_value` → `ValidationError(param, message, requestId)`
  - `401 invalid_api_key` → `Unauthorized` (key salah/expired/revoked; tandai credential `INVALID`, jangan retry)
  - `403 insufficient_scope` → `Forbidden` (scope kurang / model allowlist; tampilkan saran)
  - `404 not_found` → `NotFound` (model/response tidak ada, cross-tenant, record kedaluwarsa)
  - `413` → `PayloadTooLarge` (body > 256 KiB; bisa tanpa envelope JSON)
  - `429 rate_limit_exceeded` → `RateLimited(retryAfter, remaining, reset)` (hormati header)
  - `503 model_unavailable`/`engine_overloaded` → `ServerBusy(retryAfter?)`
  - `500 internal_error` → `ServerError(requestId)` (tanpa stack/path)
  - Non-JSON body/status tak terduga → `ProtocolError(status)` dengan fallback pesan.
- **Retry policy:**
  - Jangan auto-retry POST generasi (`/v1/chat/completions`, `/v1/completions`, `/v1/responses`) karena server mungkin sudah memakai slot/kuota dan menghasilkan token; retry hanya atas aksi eksplisit pengguna.
  - `POST /v1/responses/{id}/cancel` idempoten → boleh retry terbatas saat error jaringan/5xx.
  - GET aman (`/v1/models`, `/v1/responses/{id}`, `/readyz`) boleh retry terbatas dengan backoff + hormati `Retry-After`; jangan polling < 1 s.
- **TLS/cleartext:** `network_security_config.xml` — release: cleartext `false`, hanya CA sistem, opsional certificate pinning per deployment; debug: cleartext hanya untuk `10.0.2.2`, `127.0.0.1`, `localhost` (dan domain lab yang eksplisit). Jangan pernah `usesCleartextTraffic="true"` di manifest release.
- **Validasi base URL:** hanya `http`/`https`, tanpa userinfo/fragment; normalize trailing slash; tolak URL kosong; di release tolak `http` ke host non-lokal kecuali debug build.
- **Tidak ada CORS/CSRF**: native client tidak tunduk CORS; jangan tambahkan cookie/session.

### 5.7 Auth Client

Dokumen ini menyebut "auth client" sebagai modul autentikasi di sisi Android, bukan OAuth client terdaftar di Orkestra. Server tidak menyediakan endpoint registrasi/login/refresh.

#### Mode default: API Key

1. **Provisioning di luar aplikasi:** operator menjalankan `orkestra-admin key issue --env test --tenant ... --scopes inference:chat,models:read` (opsional `--expires-days 90`). Secret ditampilkan sekali; pengguna menyalin ke aplikasi.
2. **Input di aplikasi:** layar tambah kredensial; validasi format lokal `^llm_(dev|test|live)_[0-9a-f]{8}\.[A-Za-z0-9]{43}$`; tidak menampilkan secret setelah disimpan (hanya `key_prefix` mis. `llm_test_a1b2c3d4`). Layar input memakai `FLAG_SECURE` (cegah screenshot) dan tidak menyediakan tombol "salin key" setelah tersimpan.
3. **Penyimpanan:** `KeystoreCredentialStore` — envelope AES-GCM dengan kunci non-exportable di Android Keystore; ciphertext + metadata non-rahasia (prefix, label, waktu) di DataStore/file privat aplikasi; AAD mengikat `profileId` + `credentialId`. Room hanya menyimpan `credential_id`, `key_prefix`, status, dan timestamp. Lihat `02-room-and-state-design.md`.
4. **Validasi kredensial:** panggil `GET /v1/models` (butuh `models:read`) atau endpoint sesuai scope; 200 = valid untuk scope tersebut, 401 = invalid/expired/revoked, 403 = scope/allowlist kurang. Jika key hanya `inference:chat`, `/v1/models` 403 tetapi chat tetap bisa; UI menawarkan "Uji dengan chat" atau key default dengan kedua scope.
5. **Rotation/revocation:** tambah kredensial baru → uji → jadikan aktif → hapus kredensial lama (overlap window didukung server). Revoke di server menyebabkan 401 seketika; aplikasi menandai kredensial invalid dan meminta pengguna memilih/menambah key.
6. **Header:** selalu `Authorization: Bearer <key>` (bukan `X-API-Key`, bukan query). `Authorization` diredaksi pada semua log.
7. **Tidak ada auto-refresh API key.** Jangan retry 401.

#### Mode lanjutan: OIDC/JWT (`auth_mode=jwt|both`)

- Orkestra tidak mengeluarkan token; token diterbitkan identity provider eksternal (Authorization Code + PKCE / client credentials untuk M2M). Untuk aplikasi pengguna, gunakan AppAuth/Custom Tabs dengan PKCE; **tanpa client secret tertanam**.
- Server memvalidasi `at+jwt` (header `typ`), `iss`, `aud`, `exp`/`nbf`/`iat` dengan skew ≤30 s, `kid` dari JWKS `https://`, algoritma non-HMAC yang diizinkan, dan scope dari klaim `scope`/`scopes`; `model_allowlist` opsional. Token maksimal 8 KiB.
- Aplikasi menyimpan access token (dan refresh token bila ada) di KeystoreCredentialStore; `CredentialProvider` mengembalikan token yang belum kedaluwarsa; `Authenticator`/repository melakukan refresh ter-throttle saat 401 (hanya untuk JWT, bukan API key). Logout menghapus token.
- `GET /.well-known/oauth-protected-resource` hanya metadata bantuan (404 pada mode `api_key`). Field `resource` saat ini berformat `http://{model_id}` (mis. `http://pinned`) — **jangan** dipakai sebagai base URL; gunakan `authorization_servers`/`audience` sebagai petunjuk dan konfigurasi issuer/audience/Token endpoint secara manual di profil.
- Prioritas implementasi: API key dulu (default, semua fitur), abstraksi `CredentialProvider` + `TokenStore` sudah disiapkan agar JWT dapat ditambahkan tanpa mengubah repository.

#### Kebijakan keamanan kredensial

- `android:allowBackup="false"` (atau data extraction rules yang mengecualikan DB, DataStore, file kredensial) agar percakapan & ciphertext tidak masuk cloud backup.
- Nonaktifkan logging body & header sensitif; jika memakai `HttpLoggingInterceptor`, hanya debug build, level `BASIC`/`HEADERS` dengan `redactHeader("Authorization")`, `redactHeader("X-API-Key")`, tanpa `BODY`.
- Jangan kirim crash report/analytics yang memuat prompt, body, token, atau riwayat.
- Masking secret di UI & `toString()` data class (custom `toString`/wrapper `Secret`).
- Clipboard: setelah paste key, jangan sediakan salin ulang; bersihkan clipboard bila memungkinkan atau tampilkan peringatan.

## 6. Konektivitas Server Loopback (Emulator, Perangkat, WSL, Remote)

Server **menolak** bind non-loopback. Jadi skema koneksi yang didukung:

| Skenario | Base URL di aplikasi | Catatan |
|---|---|---|
| Emulator Android + server di host yang sama dengan emulator | `http://10.0.2.2:3000` (chat), `http://10.0.2.2:3001` (embed) | `10.0.2.2` memetakan loopback host emulator. Hanya cocok untuk debug (cleartext dikecualikan di network security config). |
| Perangkat fisik via USB | `http://127.0.0.1:3000` setelah `adb reverse tcp:3000 tcp:3000` (dan `tcp:3001` untuk embed) | `adb reverse` memetakan port localhost perangkat ke host tempat adb server berjalan. Pastikan server dan adb server berada di host yang sama/terjangkau. |
| Server di WSL2/VM terpisah dari emulator | `http://127.0.0.1:3000` lewat `adb reverse`/tunnel, atau port forwarding yang dijalankan operator | `10.0.2.2` menunjuk host Windows, bukan otomatis loopback WSL2. Jalankan adb/tunnel di lingkungan yang tepat atau gunakan reverse proxy. |
| **App di apksim Linux sehost dengan server WSL (D12)** | `http://127.0.0.1:3000` (chat), `http://127.0.0.1:3001` (embed) langsung | Jalur utama di Linux: simulator dan server sama-sama di WSL sehingga loopback langsung berlaku — tanpa `10.0.2.2`/`adb reverse`. Baris emulator/adb di atas hanya untuk fallback AVD Windows/perangkat fisik. |
| Remote/VPN/HTTPS | `https://host-anda:port` lewat reverse proxy/tunnel yang meneruskan ke `127.0.0.1:3000` | Di luar lingkup server; tetap HTTPS dengan sertifikat valid. Aplikasi tidak perlu mengubah kode untuk ini. |
| TLS lokal (debug) | `https://10.0.2.2:3000` / `https://127.0.0.1:3000` dengan cert uji | Butuh trust anchor debug (user CA atau bundled debug cert). Release wajib CA tepercaya/pinning. |

**Yang tidak boleh dilakukan:** membuka `APP_SERVER__BIND=0.0.0.0` (ditolak validasi), menonaktifkan TLS/verifikasi sertifikat di release, atau mengirim API key lewat HTTP di jaringan non-lokal. Aplikasi menampilkan peringatan bila pengguna memasukkan `http://` pada release build.

## 7. Matriks Fitur: Server → Aplikasi Android

| Fungsi server | Endpoint | Fitur/screen Android | Data lokal utama |
|---|---|---|---|
| Liveness/readiness | `GET /healthz`, `/readyz` | Connections: status server, tombol "Tes koneksi"; indikator siap/sibuk | `server_profiles.last_connected_at`; status tidak perlu persisten |
| Manajemen profil & key | (CLI di luar app) | Connections: tambah/edit profil, paste/uji/ganti/hapus key, instruksi `orkestra-admin` | `server_profiles`, `credentials` (secret di Keystore) |
| Daftar/detail model | `GET /v1/models`, `/v1/models/{id}` | Models: daftar model pinned, detail, refresh (hemat kuota), pilih model default | `models_cache` |
| Chat non-streaming | `POST /v1/chat/completions` (`stream=false`) | Chat: kirim pesan, tampilkan konten, usage, finish reason, error | `conversations`, `messages`, `usage_events` |
| Chat streaming SSE | `POST /v1/chat/completions` (`stream=true`) | Chat: streaming token, role delta, stop/cancel, increment usage chunk, simpan parsial | `messages` (status streaming), `usage_events` |
| Sampling & stop | field request chat/completions | Panel parameter per percakapan: temperature, top_p, top_k, max_tokens, repetition_penalty, seed, stop | kolom sampling di `conversations` |
| Structured output | `response_format` | Chat: mode output Text / JSON Object / JSON Schema (editor + validasi strict lokal) | `conversations.response_format_json` |
| Tool calling | `tools`, `tool_choice`, SSE `tool_calls` | Chat: kelola tool (≤16, schema ≤64 KiB), pilih tool_choice, kartu tool call, validasi argumen JSON, kirim hasil sebagai pesan `tool` | `tool_definitions`, `tool_calls` |
| Legacy completions | `POST /v1/completions` | Completions playground: prompt tunggal/array, sampling, streaming, output teks/usage; `echo` ditampilkan tidak didukung | `completion_runs` (opsional) atau dibuang setelah sesi |
| Responses API | `POST /v1/responses`, `GET /v1/responses/{id}`, `POST .../cancel` | Responses playground: input teks/pesan, stream, store on/off, lihat status/usage/output, ambil ulang, cancel; penjelasan TTL 1 jam | `response_records` (cermin sementara) |
| Embeddings | `POST /v1/embeddings` (profil embed) | Embeddings: input 1..64 (single/batch), format float/base64, dimensi native, tampilkan vektor + norm, cosine similarity, riwayat opt-in | `embedding_records` (opt-in) |
| Observability | `GET /metrics` | Diagnostics (developer mode): parse Prometheus (requests, token, ttft, tpot, queue_depth, kv, rss) | tidak persisten |
| OAuth metadata | `GET /.well-known/oauth-protected-resource` | Connections (mode JWT, opsional): bantuan konfigurasi issuer/audience | bagian dari `credentials` JWT |
| Kuota & rate limit | header `X-RateLimit-*`, `Retry-After` | Banner/snackbar rate limit + countdown; Usage dashboard lokal | `quota_snapshots`, `usage_events` |
| Admin key/model | `orkestra-admin` CLI | **Tidak ada di aplikasi** — hanya instruksi di layar bantuan | — |

## 8. Keamanan & Privasi Aplikasi

- **Secret:** hanya di KeystoreCredentialStore; tidak di Room/DataStore plaintext; tidak di log/crash/analytics; `toString` teredaksi; masked UI.
- **Network:** release HTTPS-only, certificate validation standar (opsional pinning); debug cleartext hanya host lokal eksplisit. Tidak ada bypass `TrustManager`/`HostnameVerifier` di release.
- **Logging:** `BuildConfig.DEBUG` saja; metadata request (method, path tanpa query sensitif, status, durasi, `x-request-id`); tidak pernah body, prompt, header auth, token, key.
- **Backup:** `allowBackup=false` dan/atau exclude database, DataStore, credential file; export/import manual hanya jika fitur ekspor ditambahkan (tanpa secret).
- **Privasi konten:** prompt & riwayat berada di DB privat aplikasi; OS file-based encryption melindungi saat perangkat terkunci. Untuk ancaman lebih tinggi (root/physical extraction), opsi Room + SQLCipher dapat ditambahkan di fase hardening; default tidak menambah kompleksitas.
- **Prompt/content rendering:** jangan render HTML/JavaScript dari output model; Markdown dirender aman tanpa eksekusi script; link dibuka dengan konfirmasi; clipboard salin teks biasa.
- **Tool calling:** argumen tool ditampilkan sebelum eksekusi; tidak ada eksekusi otomatis tanpa persetujuan; tool lokal (bila ada) harus allowlist dan tidak mengakses data sensitif tanpa izin.
- **Data retention:** pengguna dapat menghapus percakapan, riwayat embedding, usage, atau seluruh data; hapus profil menghapus secret + data terkait setelah konfirmasi.

## 9. Strategi Testing (Proyek Eksternal)

| Area | Jenis test | Cakupan minimum |
|---|---|---|
| Domain/use case | JUnit + kotlinx-coroutines-test | validasi input/parameter, budget `max_tokens`, mapping finish reason, alur cancel, SSE accumulator |
| Network DTO/mapper | Unit + MockWebServer | semua endpoint (200/400/401/403/404/413/429/500/503), header `Authorization` benar, tidak ada key di query/log, parsing error envelope & non-JSON |
| SSE parser | Unit + MockWebServer | chunk terpecah di tengah UTF-8 multi-byte, `\n\n` vs `\r\n\r\n`, `data: [DONE]`, keep-alive comment, `event: error`, usage chunk, delta `tool_calls`, koneksi drop |
| Room | Instrumented/Robolectric + `MigrationTestHelper` | DAO queries, FK cascade, indeks, migrasi v1→v2, transaksi persistensi streaming, tidak ada secret di tabel |
| Auth/Keystore | Instrumented | simpan/baca/hapus kredensial, AAD salah gagal dekripsi, key invalid → 401 menandai credential, JWT refresh hanya mode JWT |
| Koin | Unit/instrumented | `verify()` semua modul; binding repository & ViewModel |
| ViewModel/UDF | Unit + Turbine | state loading/streaming/sukses/error/cancel; rotasi/navigasi tidak kehilangan stream |
| Compose UI | Compose UI test | alur tambah profil/key, kirim chat, stop, ganti parameter, buka tool call, responses cancel, embeddings hitung cosine |
| Kontrak server nyata | Instrumented/manual script | terhadap `orkestra` dengan fixture tiny-random/tiny-bert (chat+embed) via emulator/adb reverse; hasil dicatat di laporan proyek Android |

## 10. Keputusan yang Masih Terbuka (untuk Proyek Eksternal)

| Isu | Rekomendasi default | Dampak bila diubah |
|---|---|---|
| Application ID & nama paket | **Terkunci (D1): `applicationId = id.instrumen.android`**; `namespace` AGP ditetapkan saat bootstrap Fase 1 (default: samakan dengan `applicationId`) | Signing, deep link, penyimpanan |
| UI toolkit | Jetpack Compose + Material 3 | XML Views mengubah struktur presentation |
| Versi SDK/library | minSdk 26; **compile/target SDK 33 (D11)**; matriks versi ADR-0003, dipin di version catalog | Kompatibilitas perangkat & API |
| OIDC/JWT client | Siapkan abstraksi; implementasi penuh hanya jika server dijalankan mode `jwt`/`both` | Menambah AppAuth, refresh token, Custom Tabs |
| Enkripsi Room | Default DB privat + FBE OS; SQLCipher opsional | Kinerja, ukuran, kompleksitas migrasi |
| Foreground service streaming | Tidak untuk v1 (generation ≤120 s); tambahkan bila perlu keandalan background | Notifikasi, izin `POST_NOTIFICATIONS`, lifecycle |
| Pilihan model | Ambil dari `GET /v1/models`; default `pinned` (chat), `pinned-embed` (embed) | Bila server mendukung multi-model di masa depan, cache model perlu diperluas |
| Format templating chat/JSON | Markdown aman untuk chat; JSON pretty-print untuk structured output | Library markdown dapat menambah dependensi |
| Export data | Opsional fase lanjut (JSON tanpa secret) | Privasi & dukungan pengguna |

## 11. Referensi

- `docs/01-api-contract.md` — kontrak endpoint & auth client.
- `docs/02-room-and-state-design.md` — skema Room, state, kredensial.
- `docs/03-external-project-roadmap.md` — roadmap proyek Android di repository ini.
- `docs/04-tech-stack.md` — daftar lengkap tech stack, dependency, dan tooling proyek Android.
- `docs/architecture/adr/0002-android-client-architecture.md` — ADR keputusan arsitektur klien Android.
- `docs/architecture/01-design.md`, `docs/architecture/00-host-profile.md` — batasan server/host.
