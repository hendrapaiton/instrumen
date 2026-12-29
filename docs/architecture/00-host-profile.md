# Profil Host & Batasan Lingkungan

Dicatat: 2026-12-26. Semua pengembangan, build, test, dan demo inference dilakukan di host ini.

## Spesifikasi Fisik (Windows 11 Pro)

| Item | Nilai | Implikasi |
|---|---|---|
| CPU | Intel Core i3-1005G1 @ 1.20 GHz, 2 core / 4 thread | Inference CPU saja; AVX2, FMA, AVX-512F/BW/VL/VNNI, SHA-NI tersedia. Gunakan `-C target-cpu=native` untuk kernel Candle. |
| RAM | 8,0 GB fisik (~1,7 GB bebas saat audit) | **Batas keras**: satu model quantized kecil resident, tidak boleh memuat beberapa model sekaligus. |
| GPU | Intel UHD Graphics (integrated, ~1 GB) | **Tidak ada CUDA / Metal / ROCm**. Backend yang dipakai: `candle-core` CPU. |
| Disk | C: 254 GB (155 GB bebas) | Cukup untuk cache model & `target/`, tapi WSL memiliki 953 GB bebas. |
| OS | Windows 11 Pro build 10.0.26300 | WSL2 Arch Linux aktif untuk lingkungan build Linux. |

## Lingkungan WSL2 (Arch Linux)

| Item | Nilai | Implikasi |
|---|---|---|
| RAM WSL | 3,7 GiB total, ~2,7 GiB tersedia, 1,0 GiB swap | **Batas efektif proses server ≈ 2,0–2,4 GiB RSS**. Model ≤ ±1,2 GiB file + KV cache + overhead. |
| Disk WSL | 953 GB bebas (`/dev/sdd`) | Ruang cache model & build artifacts tidak menjadi masalah. |
| Toolchain | `rustup` ada di `/usr/bin/rustup`, **belum ada toolchain terpasang** | Perlu `rustup default stable` (≥1.94; rekomendasi pin 1.100.x) sebelum build di WSL. |
| Tool lain | `git`, `curl`, `pkg-config` tersedia | Cukup untuk build Candle CPU + `rustls`. |
| Workspace | `/root/rustopia/orkestra` (diakses Windows sbg `\\wsl.localhost\archlinux\root\rustopia\orkestra`) | Build**kan di dalam WSL**, bukan lewat UNC path dari Windows, agar inkonsistensi path/permisi & performa 9P tidak mengganggu. |

## Toolchain Windows (pembanding)

- `rustc 1.100.1 (20ddd0171 2026-11-25)`, host `x86_64-pc-windows-gnu`, `cargo 1.100.1`.
- Cocok untuk editor/LSP & verifikasi cepat, **bukan** target deploy server Linux.

## Konsekuensi Arsitektur (Turunan dari Host)

1. **Backend**: `candle-core` / `candle-transformers` CPU with `default-features = false`, tanpa `cuda`, `metal`, `mkl`, atau `flash-attn`.
2. **Model target**: kelas ≤1B parameter quantized GGUF `Q4_K_M` / `Q8_0` (mis. Qwen2.5-0.5B-Instruct, Llama-3.2-1B-Instruct Q4_K_M ±0,8 GB), plus satu model embedding kecil (`all-MiniLM-L6-v2` / `bge-small-en-v1.5`, ±90–130 MB) yang **tidak resident bersamaan** dengan LLM pada fase awal, atau di-load on-demand dengan eviksi.
3. **Memori**: Candle **tidak lazy-mmap** — peak RSS ≈ ukuran file checkpoint; wajib admission control, `max_model_len` kecil (512–2048 token), dan batas `max_tokens`.
4. **Konkurensi**: 1 slot inference aktif + antrean FIFO terbatas (`capacity` kecil), bukan continuous batching / paged attention. Cancellation kooperatif antar-token saat SSE client putus.
5. **Keamanan**: tetap menerapkan desain produksi (auth, kuota, audit, supply chain) agar siap dipindah ke host lebih besar tanpa mengubah batas domain; kuota disimpan in-memory/SQLite pada fase awal (bukan Redis).
6. **Performa yang realistis**: 2 core CPU menghasilkan orde 3–15 token/detik tergantung model; ini adalah *reference provider* untuk pengujian & pengembangan, bukan server produksi throughput tinggi.

## Verifikasi Host (Perintah Audit)

```bash
# Di WSL
grep -m1 flags /proc/cpuinfo
free -h
df -h /root
rustup toolchain list
```
