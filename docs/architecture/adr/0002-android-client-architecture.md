# ADR-0002: Arsitektur Klien Android Native (Kotlin, MVVM Clean, Koin, Room)

- Status: Diterima (2026-12-28)
- Konteks: `docs/00-preparation-architecture.md`, `docs/01-api-contract.md`, `docs/02-room-and-state-design.md`, `docs/03-external-project-roadmap.md`
- Provenance: salinan dari repo server per sinkronisasi 2026-12-28 (SHA server `ae3b2648d3e171f3d89c4f71dda6c7b43d289dd8`); hanya path konteks lokal yang disesuaikan.
- Lingkup: keputusan desain untuk proyek Android di **repository `otodidak`** (terpisah dari repository server `orkestra`); tidak ada kode Android yang ditambahkan ke repo server. (Framing disesuaikan saat Fase 0 repo klien, 2026-12-29; keputusan teknis tidak berubah.)

## Konteks

Server `orkestra` (Rust + Candle) sudah menyediakan API kompatibel OpenAI untuk chat JSON/SSE, structured output, tool calling, legacy completions, Responses API (create/get/cancel), embeddings pada profil terpisah, models, health/ready, serta auth API key (OIDC/JWT opsional) dan kuota per key. Server:

- bind **loopback-only** (`127.0.0.1:3000`); dua proses/base URL terpisah untuk chat (`pinned`) dan embeddings (`pinned-embed`);
- tidak menyediakan login/registrasi, admin HTTP, riwayat chat, atau list responses; `/v1/responses` hanya in-memory dengan TTL 1 jam;
- menolak field request yang tidak dikenal (`deny_unknown_fields`), dan pada streaming beberapa error validasi baru muncul sebagai `event: error` SSE setelah HTTP `200`.

Diperlukan klien Android native Kotlin yang aman, lengkap, dan dapat diuji, tanpa mengubah server.

## Keputusan

1. **Proyek Android di repository `otodidak`** (terpisah dari repo server), dibangun dengan Kotlin + Jetpack Compose + Material 3 + Navigation Compose; `minSdk 26`, `compileSdk`/`targetSdk` **33** (D11; JDK 17), matriks versi di ADR-0003 repo klien dan dipin di version catalog. Repository `orkestra` hanya menyimpan dokumentasi persiapan server (folder `docs/` di workspace klien ini adalah salinannya, dan ADR ini).
2. **Arsitektur modular MVVM + Clean (UDF)**: `app` + `core:{common,model,network,database,datastore,designsystem}` + `feature:{connections,chat,responses,completions,embeddings,models,diagnostics}`. Batas `presentation → domain ← data`; `core:model` murni Kotlin; DTO/entity tidak bocor ke domain/presentation.
3. **DI Koin** (`single` untuk scope aplikasi, `factory` untuk use case, `viewModelOf` untuk ViewModel) dengan constructor injection; `ApiClientFactory` meng-cache Retrofit per base URL + kredensial dan di-invalidasi saat profil/kredensial berubah.
4. **Local-first dengan Room** (plus KSP, `exportSchema = true`, migrasi eksplisit tanpa destructive fallback di release). Tabel: profil server, metadata kredensial, cache model, percakapan, pesan, definisi tool, tool call, usage event, snapshot kuota, record Responses, riwayat embedding (opt-in), completion run (opt-in).
5. **Jaringan OkHttp + Retrofit + kotlinx.serialization + `okhttp-sse`/streaming OkHttp**. DTO request hanya memuat subset yang didukung server (`Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = false }`). Error mapper menangani envelope JSON maupun respons non-envelope (`413`, `408`); parser SSE wajib memenuhi kontrak `01-api-contract.md` §7.
6. **Kredensial hanya di Android Keystore** (AES-256-GCM, AAD `credentialId || profileId`; ciphertext + IV di file privat aplikasi atau Preferences/DataStore terpisah) + metadata non-rahasia di Room; tidak pernah di Room/log/backup/query string. Mode default **API key** dengan header `Authorization: Bearer`; abstraksi `CredentialProvider`/`TokenStore` disiapkan untuk OIDC/JWT di masa depan.
7. **Dua base URL per profil server**: `chatBaseUrl` dan `embedBaseUrl` opsional. Server tetap loopback-only; koneksi memakai emulator `10.0.2.2`, `adb reverse`, atau tunnel/reverse proxy HTTPS. Release wajib HTTPS; debug cleartext hanya host lokal eksplisit.
8. **Streaming dimiliki `GenerationCoordinator` application-scoped** (bukan ViewModel), dengan snapshot `StateFlow`, persistensi Room di-throttle 150–250 ms, flush saat final/error/cancel, dan recovery startup `INTERRUPTED`. Stop chat/completions menutup SSE; Stop Responses memanggil `POST /v1/responses/{id}/cancel` bila id sudah diketahui.
9. **Kebijakan retry aman**: tidak ada auto-retry untuk POST generasi; `cancel` idempoten boleh retry terbatas; GET retry terbatas dengan backoff; `401` tidak di-retry untuk API key; `429` menghormati `Retry-After`.
10. **Tool calling & structured output** mengikuti perilaku server aktual: validasi JSON Schema strict di klien sebelum kirim, output divalidasi ulang setelah diterima; UI tool calling memakai streaming dengan `tool_choice` `required`/function; argumen tool harus valid JSON dan tidak dieksekusi otomatis tanpa persetujuan pengguna; riwayat yang dikirim ulang tidak memuat `tool_calls` pada pesan assistant.

Alternatif yang ditolak:
- **Single-module MVVM** (A) — cepat dimulai tetapi batas layer bocor dan sulit diuji untuk cakupan fitur luas.
- **Ktor Client** (C) — bukan kebutuhan multiplatform; ekosistem OkHttp/Retrofit lebih umum untuk tim Android.
- **XML Views** (D) — Compose lebih sesuai untuk UI streaming/tool call dinamis.
- **Riwayat di server via `/v1/responses`** (E) — in-memory, TTL 1 jam, tanpa list/sinkronisasi; tidak memenuhi kebutuhan chat history.
- **Membuka bind server / menambah admin HTTP** — melanggar desain keamanan server; operasi admin tetap CLI `orkestra-admin`.

## Konsekuensi

- **Positif**: batas modul dan state UDF jelas; streaming tahan rotasi/navigasi; secret tidak berada di database; perilaku klien dapat diuji dengan MockWebServer + fixture kontrak; server tidak berubah dan tetap aman loopback-only.
- **Negatif/diterima**: build modular menambah waktu build; dua base URL dan dua proses server menambah langkah onboarding; pengalaman streaming di background terbatas pada masa hidup proses (tanpa foreground service di v1); tool calling hanya di streaming `required`/function; `/v1/responses` tetap sementara (riwayat utama di Room); duplikasi kontrak antara server dan fixture Android harus disinkronkan saat API berubah.
- **Tindak lanjut**:
  - Sinkronkan `01-api-contract.md` + fixture MockWebServer setiap kali handler/DTO server berubah.
  - Implementasi OIDC/JWT penuh (AppAuth/PKCE + refresh) hanya bila server dijalankan mode `jwt`/`both`.
  - Evaluasi foreground service `dataSync`, SQLCipher, export/impor, dan certificate pinning pada fase hardening.
  - Uji penerimaan end-to-end terhadap server nyata memakai fixture tiny + API key dari `orkestra-admin`, dengan bukti disimpan di repo Android.
