# Laporan Ujicoba Host Sandbox — Proses, Hasil & Kinerja

> Tanggal: 2026-12-28 · Host: VM instabox `balasiaga` (Firecracker), Debian 13,
> AMD EPYC 4 vCPU AVX-512, RAM 8 GiB, disk `/data` 20 GiB, tanpa GPU ·
> Rust 1.100.1 · Model uji: fixture `tiny-random.safetensors` (13 KiB, ctx 128)
> Rancangan: `docs/superpowers/specs/2026-12-28-sandbox-host-adaptation-design.md` (Pendekatan A)

## 1. Inspeksi Host (langkah 0)

Fakta terukur dan implikasinya dicatat di `docs/architecture/02-host-profile-sandbox.md`
(+ ADR-0001). Ringkas: CPU 2× lebih kuat dari host desain, RAM tersedia ±3,4 GiB
(berbagi), **disk hanya ±5,5 GiB bebas** — kendala terberat host ini. Sebelum ujicoba,
disk dibersihkan dengan persetujuan eksplisit (artefak `target/` milik `orkestra`,
`ulangan`, `boonarga` dihapus; kode sumber utuh), toolchain 1.100.1 dipastikan aktif,
dependensi diambil `cargo fetch --locked`, dan `cargo-audit`/`cargo-deny` dipasang.

## 2. Proses Ujicoba (berurutan, semua dijalankan sesi ini)

| # | Langkah | Perintah | Hasil |
|---|---|---|---|
| 1 | Profil host + ADR (TDD) | `cargo test --test host_profile --locked` | RED (2 fail, file belum ada) → GREEN (2 pass) |
| 2 | Skrip trial + disk-guard (TDD) | `bash -n scripts/host_trial.sh`, test host_profile | RED (1 fail) → GREEN (3 pass), fmt/clippy bersih |
| 3 | Snapshot + disk-guard | bagian awal `host_trial.sh` | Bebas 5.120.180.224 byte ≥ ambang 3 GiB → lanjut |
| 4 | Fetch dependensi | `cargo fetch --locked` | PASS |
| 5 | Gerbang verifikasi | `bash scripts/verify.sh` | **PASS (exit 0)** — lihat §3 |
| 6 | Evaluasi ×3 | `bash scripts/eval.sh` ×3 dalam `host_trial.sh` | **EVAL PASS ×3** — lihat §4 |
| 7 | QA end-to-end | `bash scripts/qa_e2e.sh` | **PASS=159 FAIL=0**, 9 known deviations — lihat §5 |
| 8 | Kebersihan akhir | `ss -ltnp`, `df -h /data` | Tidak ada server tertinggal; disk bebas 4,3 GiB (79% terpakai) |

## 3. Hasil Gerbang Verifikasi (`scripts/verify.sh`, exit 0)

- `cargo fmt --check` — PASS
- `cargo clippy --workspace --all-targets -- -D warnings` — PASS
- `cargo test --workspace --all-targets --locked` — **156 passed, 0 failed** (14 suite:
  24+22+15+6+5+38+3+3+3+2+2+6+2+25; naik dari 153 karena 3 test host_profile baru)
- `cargo audit` — PASS dengan 2 allowed warnings (`fxhash`, `paste` unmaintained, tanpa advisories)
- `cargo deny check -A duplicate` — PASS (`advisories ok, bans ok, licenses ok, sources ok`)
- `cargo geiger` — tidak terpasang (informatif, di-skip oleh skrip)

## 4. Kinerja Terukur (fixture tiny, 3 run berurutan)

| Run | Latensi SSE (`elapsed_ms`) | RSS server (`server_vm_rss_kib`) |
|---|---|---|
| 1 | 15 ms | 36.600 KiB (±35,7 MiB) |
| 2 | 17 ms | 36.412 KiB (±35,6 MiB) |
| 3 | 17 ms | 36.364 KiB (±35,5 MiB) |

- Output eval lain: 0 `U+FFFD`, frame SSE berakhir `[DONE]` + chunk usage, cancel < 1 s
  (teruji di suite), RSS ±36 MiB jauh di bawah budget 2,15 GiB.
- Konfirmasi ulang setelah perbaikan review (skrip diperketat, lihat ledger): 18–20 ms,
  RSS 35.780–36.388 KiB — konsisten dengan tabel di atas.
- **Interpretasi jujur:** angka ini mengukur overhead tumpukan HTTP + inferensi fixture
  13 KiB, **bukan** throughput model nyata. Klaim token/detik untuk model asli tidak
  dapat dibuat dari ujicoba ini; itu memerlukan unduhan model nyata (ditunda, §6).
- Disk: bebas turun dari 5.120.180.224 byte (±4,77 GiB, awal trial) menjadi **4,3 GiB**
  setelah build ulang + QA E2E — `target/` proyek tetap konsumen terbesar.
  Disk-guard 3 GiB di `host_trial.sh` adalah ambang konservatif yang dipilih dari
  pengalaman kegagalan `No space left on device` di mesin ini; ia **belum divalidasi
  pada batas bawah** (tidak ada run yang membuktikan build muat saat bebas ≈3,1 GiB),
  dan hanya memeriksa sekali sebelum fetch/build — bukan gerbang yang terbukti cukup
  untuk build dingin dari keadaan bersih.

## 5. QA End-to-End (`scripts/qa_e2e.sh`)

Fresh run sesi ini mereproduksi hasil historis secara identik:
**PASS=159, FAIL=0, KNOWN_DEVIATIONS=9**, exit 0, semua server (chat, embed, TLS)
shutdown anggun (exit 0). Kesembilan deviasi yang sama masih terbuka:

1. Permukaan metrik hanya `requests/auth_rejections/cancellations/prompt_tokens/completion_tokens/ttft_ms_sum`; `ttft_seconds`, `tpot_seconds`, `prefill_tokens`, `queue_depth`, `kv_cache_utilization`, `rss_bytes` absen dan `ttft_ms_sum` tidak pernah naik.
2. Field tak dikenal `logprobs` → HTTP 422 plain-text, seharusnya 400 OpenAI envelope.
3. Content-array message → HTTP 422 plain-text, seharusnya 400 OpenAI envelope.
4. `tool_choice` bentuk string (`"required"`/`"auto"`/`"none"`) ditolak 422; hanya bentuk objek diterima.
5. Tokenizer fixture (9 token WordLevel) tidak dapat menghasilkan byte JSON — argumen tool menjadi `<unk>`.
6. `json_object`/`json_schema` menghasilkan `<unk>` pada fixture; M6 strict-JSON belum terverifikasi E2E.
7. Kuota chat hanya mencatat `completion_tokens` (bukan prompt/total) di `chat_service.rs`.
8. Profil embed: `/v1/models` mengembalikan `data: []` sementara `/readyz` melaporkan `pinned-embed`.
9. Input embedding berlebih mengikuti `limits.max_model_len` (1024), bukan `max_position_embeddings` model → dapat mencapai model dan menjadi HTTP 500, seharusnya 400.

## 6. Deviasi & Keterbatasan Ujicoba Ini

- Model nyata (Qwen2.5-0.5B GGUF Q4_K_M) **tidak** diunduh: ruang disk dan waktu tidak
  mendukung; kinerja token/detik model asli belum terukur di host ini.
- `cargo llvm-cov`, `cargo-geiger`, `cargo cyclonedx`, `cargo auditable` tidak terpasang.
- RAM tersedia host berfluktuasi (berbagi dengan proses lain); angka RSS/latensi dapat
  berbeda antar-sesi.
- Log mentah sesi ini: `host-trial-output.txt` dan `qa-e2e-sandbox-output.txt`
  (diretakan ke `/data/tmp/opencode/`; tidak di-commit karena memuat output panjang).

## 7. Addendum 2026-12-28 (sesi lanjutan): Perbaikan Deviasi §5

Deviasi #1, #2, #3, #4, #7, #8, #9 dari §5 di atas telah diperbaiki dengan TDD
(test gagal dulu → hijau) dan commit terpisah:

| Deviasi | Perbaikan | Commit |
|---|---|---|
| #9 embedding 500 | `EmbeddingRuntime::max_sequence_len()` (dari `max_position_embeddings`); cek per-sequence di service → 400 `InvalidRequest(input)` | `4715dbe` |
| #2/#3 envelope 422 | Extractor `AppJson` memetakan `JsonRejection` → 400 envelope `invalid_value` di semua handler POST | `5bcaed4` |
| #4 tool_choice string | `Deserialize` manual: bentuk string `"auto"/"none"/"required"` + bentuk objek lama | `50c5e2c` |
| #7 kuota completion-only | `record_tokens(total_tokens)` di jalur non-streaming & streaming | `bcbce74` |
| #1 metrik tidak lengkap | `ttft_seconds(+count)`, `tpot_seconds`, `prefill_tokens`, `queue_depth`, `kv_cache_utilization`, `rss_bytes` ter-render & ter-wire (chat_service + admission + server) | `2f1578e` |
| #8 embed /v1/models kosong | Fallback ke `model_id` profil (`pinned-embed`) | `7609821` |

Verifikasi fresh pasca-perbaikan: `scripts/verify.sh` **exit 0, 166 test passed**;
`scripts/qa_e2e.sh` **PASS=167 FAIL=0 KNOWN_DEVIATIONS=2**. Dua deviasi tersisa
murni keterbatasan fixture tokenizer 9-token (argumen tool & strict-JSON M6 tidak
dapat diverifikasi E2E pada fixture), bukan cacat kode produksi.

**Peringatan disk:** setelah seluruh build+QA, bebas `/data` turun ke ±2,7 GiB —
di bawah ambang guard 3 GiB `host_trial.sh` (skrip akan menolak dengan benar).
Bebaskan ruang (mis. `cargo clean` atas persetujuan, ±8 GiB) sebelum build/unduhan
model berikutnya.

## 7b. Rekomendasi Tindak Lanjut (urutan prioritas QA)

1. ~~Perbaiki deviasi #9 dan #2–#4~~ — selesai (addendum §7).
2. ~~Lengkapi metrik #1 dan kuota #7~~ — selesai (addendum §7).
3. Bila disk dibebaskan (mis. `cargo clean` atas persetujuan; saat ini bebas ±2,7 GiB): unduh model 0,5B Q4_K_M ter-pin, ukur ulang token/detik & RSS nyata, dan perbarui laporan ini. Ini juga menutup dua deviasi fixture yang tersisa.
