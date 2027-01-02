# Penerimaan v1 — Instrumen

Tanggal: 2027-01-01 · Acuan: `docs/03` §8.3 (12 skenario) dan §7 (kriteria penerimaan)

Status per skenario: **Server nyata** = dibuktikan terhadap binary orkestra
nyata (fixture tiny) dari AVD; **MockWebServer** = dibuktikan terhadap
server tiruan kontraktual (fixture sesuai `docs/01`); **Deviasi** = perilaku
fixture tiny server yang diketahui, dicatat apa adanya.

Smoke server nyata dijalankan 2027-01-01: server profil chat fixture
`tiny-random` (bind loopback 3000), key dari `orkestra-admin key issue`,
`adb reverse tcp:3000`, config via file internal aplikasi —
`RealServerSmokeInstrumentedTest` **lulus** (bukan skipped).

| # | Skenario (`docs/03` §8.3) | Status | Bukti |
|---|---|---|---|
| 1 | Tambah profil + paste key → `GET /v1/models` 200 → model `pinned` tampil | **Server nyata** | `RealServerSmokeInstrumentedTest` (2027-01-01) + Fase 4 (2026-12-31) |
| 2 | Chat streaming → teks bertahap → `stop` → usage chunk tersimpan | **Server nyata** | Smoke yang sama (balasan COMPLETE + riwayat awet setelah recreate) |
| 3 | Chat prompt multibyte streaming, teks akhir identik tanpa `U+FFFD` | MockWebServer | `SseParserTest` (split per-byte) + fixture `stream_multibyte.sse` Fase 2; tidak dijalankan khusus ke server nyata pada sesi ini |
| 4 | Stop saat streaming → `CANCELLED`, parsial tersimpan | MockWebServer | Instrumented coordinator + Compose UI test Fase 5 (latensi stop < 1 dtk pada harness lokal) |
| 5 | Structured output strict valid → output ter-parse; invalid ditolak lokal; 400 server terpetakan | **Deviasi fixture** + MockWebServer | Validasi lokal & serialisasi teruji (unit Fase 6). Server fixture tiny menghasilkan `<unk>` (deviasi harness #5/#6 yang diketahui) sehingga "output ter-parse dari server nyata" **belum terbukti**; jalur 400 `param=response_format` dibuktikan fixture kontrak Fase 2 |
| 6 | Tool calling `required` → delta terakumulasi valid → kirim `role=tool` → respons lanjutan; body bebas `tool_calls` | MockWebServer (+ deviasi) | Instrumented Fase 6/7 body-capture. Server nyata fixture: argumen menjadi `<unk>` → `event: error` (deviasi harness) — jalur sukses penuh belum terbukti di server nyata |
| 7 | Responses streaming create→delta→completed; GET setelahnya; cancel lalu GET konsisten; 404 untuk id acak | MockWebServer | Instrumented Fase 7 (lifecycle, cancel endpoint tercatat, sync 404 → `EXPIRED`) |
| 8 | Embeddings profil embed: batch 2 float & base64 identik, dimensi native, cosine | MockWebServer | Instrumented Fase 7 (`float≡base64`, dimensi, cosine). Server profil embed **tidak dijalankan** pada sesi penerimaan ini (hanya profil chat) |
| 9 | 401: key acak → UI tandai `INVALID`, tanpa retry; pulihkan key benar | MockWebServer + Server nyata (parsial) | Instrumented Fase 5 (`requestCount == 1`, kredensial INVALID) dan Fase 4 smoke; logcat bersih dari key dibuktikan Fase 4 |
| 10 | Kuota/429 → countdown `Retry-After`, POST tidak terulang | MockWebServer | VM test countdown Fase 5; sisi server dibuktikan `qa_e2e.sh` (167 PASS, ROADMAP G9) |
| 11 | Restart server → GET lama 404 → lokal `EXPIRED`; riwayat chat tetap | MockWebServer | Instrumented Fase 7 (sync 404 → EXPIRED; riwayat chat adalah tabel terpisah yang tidak disentuh) |
| 12 | Process death saat streaming → `INTERRUPTED`, tanpa request duplikat | MockWebServer | Recovery instrumented Fase 5 (`markInterruptedForStreaming` + `requestCount` tetap) |

## Kriteria penerimaan `docs/03` §7

- Seluruh endpoint relevan terakses; tidak ada admin CLI di UI; profil ganda
  berfungsi — **terpenuhi** (Fase 2–7; dua profil chat/embed di Fase 4 & 7).
- Fixture kontrak + parser SSE (413/408, split UTF-8) hijau; error mapper aman —
  **terpenuhi** (suite `:core:network` hijau pada commit ini).
- Nol secret di Room/DataStore/log/query/backup; nol auto-retry POST generasi;
  nol cleartext release; nol temuan keamanan tinggi terbuka —
  **terpenuhi** (`docs/security-audit-v1.md` 2027-01-01).
- Coordinator tahan rotasi/navigasi/process-death; migrasi Room teruji
  (skema v1, `MigrationTestHelper` Fase 3); usage null tidak tampil sebagai 0 —
  **terpenuhi**; throttle stream dibuktikan fungsional 10.000 chunk
  (hitungan write persis tidak diuji — lihat audit §4).
- CI hijau penuh + instrumented apksim (D12); Koin ter-resolve; bukti server
  nyata chat lengkap — **terpenuhi lokal** (59→62 instrumented hijau di AVD
  API 33 termasuk smoke server nyata sesi ini); **bukti embed** server nyata
  belum dijalankan pada sesi ini (skenario 8 MockWebServer) — dinyatakan
  terbuka secara jujur di tabel.

## Deviasi yang diketahui (bukan kegagalan klien)

1. Fixture `tiny-random`/`tiny-bert` menghasilkan `<unk>` untuk structured
   output dan argumen tool (deviasi harness server #5/#6) — skenario 5–6
   tidak dapat dibuktikan sukses end-to-end di server fixture mana pun.
2. Embeddings/Responses server nyata tidak dijalankan pada sesi penerimaan
   2027-01-01 ini; jalurnya dibuktikan kontraktual via MockWebServer.
