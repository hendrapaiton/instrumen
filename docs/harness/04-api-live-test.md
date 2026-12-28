# Laporan Uji API Live — Program Dimulai & Diuji Nyata

> Tanggal: 2026-12-28 · Host sandbox (EPYC 4 vCPU, 8 GiB, Debian 13) ·
> Binary: `target/debug/server` (dibangun dari HEAD `7609821` + perbaikan µs) ·
> Skrip: `scripts/live_api_test.py` (dapat diulang: `python3 scripts/live_api_test.py`) ·
> Exit code sesi final: **0 (PASS=32 FAIL=0)**

## 1. Cara Program Dimulai

Skrip memulai **dua proses server nyata** berurutan (loopback saja):

1. **Profil chat** (`127.0.0.1:3000`): model fixture `tiny-random.safetensors`
   (SHA-256 dihitung skrip), `context_window=128`, `hard_max_tokens=64`,
   DB SQLite & pepper sementara di direktori kerja temporer. API key diterbitkan
   lewat `orkestra-admin key issue` (bukan hardcode), pepper per-run dari PID.
2. **Profil embed** (`127.0.0.1:3001`): `--profile embed --bind 127.0.0.1:3001`
   (pilihan profil memang via argumen CLI, bukan env — lihat temuan §4.1),
   model `tiny-bert.safetensors`.

Kedua server dihentikan dengan `SIGTERM` di akhir fase masing-masing dan
terverifikasi keluar dengan **exit 0** (graceful shutdown); tidak ada listener
yang tertinggal sesudahnya (`ss -ltnp` kosong).

## 2. Hasil Uji per Endpoint

### Profil chat (24 pemeriksaan, semua PASS)

| Uji | Hasil | Bukti |
|---|---|---|
| `GET /healthz` | 200 `ok` | body persis `ok` |
| `GET /readyz` | 200 `{"ready":true,"model":"pinned"}` | — |
| Tanpa key / key busuk ke `/v1/models` | 401 + envelope OpenAI | `type=invalid_request_error` |
| `GET /v1/models` (key valid) | hanya `pinned` | `data[0].id == pinned` |
| `GET /v1/models/pinned` / `nope` | 200 / 404 | — |
| `POST /v1/chat/completions` JSON | 200, usage konsisten | prompt 8 + completion 8 = total 16 |
| `max_tokens=4294967295` | 200, ter-clamp | completion 47 ≤ hard cap 64, tanpa OOM |
| Field tak dikenal `logprobs` | **400 envelope** | `code=invalid_value` (dulu 422 — sudah diperbaiki) |
| Content-array message | **400 envelope** | (dulu 422 — sudah diperbaiki) |
| Prompt melebihi context window (128) | 400 `param=prompt` | — |
| Streaming SSE `include_usage` | 200 `text/event-stream`, 7 frame, chunk usage, `[DONE]`, 0 `U+FFFD` | TTFT 4,3–5,1 ms, total 14,4–14,9 ms |
| `POST /v1/completions` | 200 `text_completion` | — |
| Responses create→get→cancel | 200 semua, cancel idempoten | id `resp_…` |
| Ujung sesi: matriks auth & shaping | semua sesuai ekspektasi | — |

### Profil embed (8 pemeriksaan, semua PASS)

| Uji | Hasil | Bukti |
|---|---|---|
| `GET /readyz` | `{"ready":true,"model":"pinned-embed"}` | konsisten dengan `/v1/models` |
| `GET /v1/models` | hanya `pinned-embed` | (dulu `[]` — sudah diperbaiki) |
| `POST /v1/embeddings` float | 200, dim 16, vektor ternormalisasi L2 (`norm=1.0000`), usage prompt 4 | 6,3 ms |
| `encoding_format=base64` | byte sama persis dengan float | decode `<f32` cocok |
| Input 1000 kata (~1002 token) | **400 `param=input`** | pesan menyebut model limit (64) — dulu 500 |
| `POST /v1/chat/completions` di profil embed | 503 `model_unavailable` | isolasi profil benar |

## 3. Kinerja Terukur

| Metrik | Nilai | Catatan |
|---|---|---|
| Chat JSON (8 token) | 9,7 ms | termasuk HTTP loopback |
| Streaming TTFT | 4,3–5,1 ms | waktu token pertama terdeteksi klien |
| Streaming total (16 token) | 14,4–14,9 ms, 7 frame | fixture berhenti lebih awal dari `max_tokens` |
| Embedding (2 kata, fixture BERT) | 6,3 ms, dim 16 | — |
| RSS proses chat | 32,2 MB saat start → 36,3 MB sesudah workload | jauh di bawah budget 2,15 GiB |
| `/metrics` sesudah workload | `requests=5`, `prompt_tokens=40`, `completion_tokens=79`, `prefill_tokens=40`, `ttft_seconds=0.006099`, `tpot_seconds=0.003924`, `queue_depth=0`, `kv_cache_utilization=0.09375` (=12/128), `rss_bytes=37.285.888` | semua nama metrik hadir; angka cocok dengan jumlah request uji (8+47+16+8=79 token) |

**Interpretasi:** semua angka di atas mengukur overhead tumpukan HTTP + inferensi
**fixture acak 13 KiB**, bukan kualitas/throughput model nyata. Token/s model asli
tidak dapat disimpulkan dari sesi ini (memerlukan unduhan model nyata ter-pin —
disk saat ini hanya ±2,6 GiB bebas, di bawah guard). Yang terukur sahih adalah:
latensi jalur request, kebenaran envelope/usage, perilaku streaming, isolasi
profil, dan jejak memori proses.

## 4. Temuan Selama Uji (dan tindakannya)

1. **Profil embed dipilih via CLI, bukan env.** Upaya awal memakai `APP_PROFILE=embed`
   membuat server mencoba memuat config BERT sebagai model LLM dan gagal
   (`missing field rms_norm_eps`). Penyebab: pemilihan profil membaca argumen
   `--profile` (clap). Skrip uji diperbaiki memakai `--profile embed --bind …`
   (pola yang sama dengan `qa_e2e.sh` Tahap 13). Tidak ditemukan cacat produk.
2. **`tpot_seconds` tercatat 0.0 pada run pertama.** Akar masalah: akumulasi memakai
   `as_millis()` sehingga durasi antar-token sub-milidetik pada fixture terpotong ke 0.
   Diperbaiki (commit `133dd10`): akumulasi kini mikrod
   (`ttft_us_sum`/`tpot_us_sum`), rendering `ttft_ms_sum` tetap kompatibel.
   Run ulang: `tpot_seconds=0.003924 > 0`. Test penjaga baru:
   `sub_millisecond_ttft_and_tpot_are_not_truncated_to_zero` (RED→GREEN teramati).
3. **Konsistensi angka metrik.** `prefill_tokens=40` sama dengan `prompt_tokens=40`
   (5 generasi × 8 token prompt) dan `completion_tokens=79` cocok dengan jumlah
   token semua panggilan — pencatatan kuota total (perbaikan `bcbce74`) dan metrik
   (`2f1578e`) bekerja bersamaan di jalur nyata, bukan hanya di unit test.
4. **Bentuk pesan error kini seragam.** Semua penolakan client yang diuji
   (`logprobs`, content-array, prompt berlebih, embedding berlebih) mengembalikan
   envelope `{"error":{...,"type":"invalid_request_error","code":"invalid_value"}}`
   — tidak ada lagi 422 plain-text maupun 500 untuk kesalahan input.

## 5. Keterbatasan Uji Ini

- Model fixture: teks keluaran tidak bermakna (`<unk>` dst.) — uji ini memvalidasi
  **perilaku API**, bukan kualitas generasi.
- Loopback saja, satu klien sekuensial: konkurensi/admission/kancel-di-tengah-stream
  diuji terpisah oleh `scripts/qa_e2e.sh` (167 PASS, deviasi tersisa 2 fixture).
- TLS tidak diaktifkan pada sesi ini (teruji di qa_e2e Tahap 14).
- Log mentah sesi: `/data/tmp/opencode/live-api-final.txt` (ephemeral; skrip
  `scripts/live_api_test.py` dapat menghasilkan ulang kapan pun).

**Kesimpulan:** program berjalan baik pada host ini — kedua profil start,
melayani, dan shut down dengan anggun; seluruh permukaan API yang diuji
berperilaku sesuai spesifikasi OpenAI-compatible proyek, dengan dua temuan
(presisi metrik, dokumentasi pemilihan profil) yang telah diperbaiki dan
terverifikasi pada run ulang.
