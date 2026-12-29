# Klien Android Native (Kotlin) — Analisa & Persiapan

> Status: **Dokumen persiapan/desain — belum ada kode Android di repository ini**
> Tanggal: 2026-12-28
> Lingkup: dokumen saja (`docs/`); kode Android Fase 1+ dibangun di **repository ini** di root folder. Folder ini mandiri untuk kontrak klien: rujukan internal menunjuk file di dalam workspace ini, termasuk salinan konteks server di `docs/architecture/` dan `docs/harness/` yang berstatus **snapshot historis bertanda SHA** (lihat `architecture/SNAPSHOT.md`; sinkronisasi terakhir 2026-12-29 pada HEAD server `f98b751…`, isi kontrak tidak berubah sejak `ae3b2648…` selain rename `proctor` → `orkestra`). Sebutan layout server (nama modul dan perintah) di dalam salinan tersebut bersifat historis pada SHA itu dan hanya berlaku di repo server.

Folder ini menyiapkan pembangunan aplikasi Android native Kotlin sebagai klien penuh untuk server **orkestra** (AI LLM API Provider, Rust + Candle). Aplikasi nantinya memakai:

- **Kotlin + Jetpack Compose + Material 3** (native Android)
- **MVVM + Clean Architecture** (presentation → domain ← data)
- **Koin** untuk dependency injection
- **Room** untuk database lokal (riwayat chat, tool call, usage, cache)
- **Retrofit + OkHttp (+ okhttp-sse) + kotlinx.serialization** untuk REST & SSE
- **Android Keystore** untuk menyimpan API key/OIDC token (tidak pernah di Room/log)

## Dokumen

| Dokumen | Isi |
|---|---|
| [`00-preparation-architecture.md`](00-preparation-architecture.md) | Tujuan, batasan server/host, pendekatan yang dipilih, arsitektur modul, MVVM/UDF, Koin, jaringan & SSE, auth client, keamanan, konektivitas emulator/perangkat, matriks fitur, strategi testing |
| [`01-api-contract.md`](01-api-contract.md) | Katalog lengkap endpoint, request/response, SSE, error envelope, kuota & header, auth API key/OIDC, dan celah kontrak yang perlu diketahui klien |
| [`02-room-and-state-design.md`](02-room-and-state-design.md) | Skema Room per tabel, relasi, DAO, migrasi, state streaming, penyimpanan kredensial aman, error domain, retensi & privasi |
| [`03-external-project-roadmap.md`](03-external-project-roadmap.md) | Checklist bootstrap proyek Android di repository ini, build variant, fase implementasi, fixture MockWebServer, kriteria penerimaan |
| [`04-tech-stack.md`](04-tech-stack.md) | Daftar lengkap tech stack & dependency per layer/modul, tooling, testing, dan library yang sengaja tidak dipakai |
| [`architecture/adr/0002-android-client-architecture.md`](architecture/adr/0002-android-client-architecture.md) | ADR keputusan arsitektur klien Android (salinan dari proyek server) |
| [`adr/0003-fase0-bootstrap-decisions.md`](adr/0003-fase0-bootstrap-decisions.md) | ADR Fase 0 repo ini: matriks versi compileSdk 33 + JDK 17, namespace, D3/D5/D6/D9 (asli repo ini, bukan salinan) |
| [`architecture/SNAPSHOT.md`](architecture/SNAPSHOT.md) | Manifest salinan snapshot server: asal SHA, berkas termasuk, dan aturan pembaruannya |

## Ringkasan Keputusan Kunci

1. **Dokumen dulu, kode belakangan.** Repository server `orkestra` tidak berubah pada fase ini; kode Android/Gradle hanya dibuat di repository ini.
2. **Server tidak diubah.** Klien mengikuti API yang ada. Bind server tetap **loopback-only** (`127.0.0.1`), sehingga koneksi perangkat memakai emulator `10.0.2.2`, `adb reverse`, atau tunnel/reverse proxy tepercaya — bukan membuka bind ke `0.0.0.0`.
3. **Dua base URL per profil server.** Profil `chat` (`pinned`) dan `embed` (`pinned-embed`) adalah dua proses terpisah. Satu `ServerProfile` di aplikasi menyimpan `chatBaseUrl` dan `embedBaseUrl` opsional.
4. **Local-first.** Riwayat percakapan, pesan, tool call, dan usage disimpan di Room. Server tidak menyediakan riwayat chat; `/v1/responses` hanya menyimpan record sementara (in-memory, TTL 1 jam).
5. **Auth client = bearer credential provider.** Mode default `api_key`: API key dibuat di luar aplikasi lewat `orkestra-admin key issue`, dimasukkan/disimpan aman di perangkat, dikirim hanya lewat header `Authorization: Bearer`. Mode `jwt`/`both` (OIDC) disiapkan sebagai abstraksi token, tetapi bukan default.
6. **Semua fungsi server dipetakan ke fitur aplikasi**, termasuk chat streaming, structured output, tool calling, Responses API (create/get/cancel), legacy completions, embeddings, models, health/ready. Operasi admin (`key issue/rotate/revoke`, `model fetch/verify`) tetap CLI dan **tidak** diekspos sebagai HTTP.

## Cara Membaca

- Untuk memahami keputusan arsitektur dan kesiapan proyek: mulai dari `00-preparation-architecture.md`.
- Untuk implementasi API client/Retrofit/SSE: `01-api-contract.md`.
- Untuk Room, Koin binding data, dan state: `02-room-and-state-design.md`.
- Untuk checklist pembuatan proyek Android di luar repo: `03-external-project-roadmap.md`.
- Untuk daftar lengkap library, tooling, dan dependency per modul: `04-tech-stack.md`.

## Sumber Kebenaran

Kontrak di dokumen ini diturunkan dari kode server aktual dan laporan uji, terutama modul server: http (router, extractor, error, middleware, SSE), handler (chat, completions, embeddings, models, responses, health), domain (chat, budget, usage), application (chat_service, embed_service, response_store, tool_calls, admission), auth (api_key, jwt, store), dan config model. Catatan endpoint hasil ekstraksi ada di `01-api-contract.md`; entitas hasil ekstraksi ada di `02-room-and-state-design.md`. Dokumen pendukung yang disalin ke workspace ini:

- `docs/harness/04-api-live-test.md`, `docs/harness/02-usage-workflow.md` — laporan uji live & workflow penggunaan server

Bila kode server berubah, perbarui `01-api-contract.md` dan fixture kontrak Android pada saat yang sama.
