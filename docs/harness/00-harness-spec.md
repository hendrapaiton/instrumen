# Harness Proyek — OpenCode + Verifikasi + Evaluasi

Dokumen ini mendefinisikan "harness" untuk proyek ini: konfigurasi agent OpenCode lokal, alur verifikasi otomatis, dan harness evaluasi inference.

## 1. OpenCode Project Harness

| File | Peran |
|---|---|
| `opencode.jsonc` | Konfigurasi V2 proyek: `plugins` (superpowers), `instructions`, `experimental.todo`, `permissions`, `commands`, `watcher` |
| `AGENTS.md` | Aturan kerja wajib untuk setiap sesi (batas host, Rust aman, TDD, verifikasi) |
| `.opencode/agents/rust-architect.md` | Subagent arsitektur & ADR |
| `.opencode/agents/rust-reviewer.md` | Subagent review keamanan & coverage |
| `~/.config/opencode/opencode.json` | Superpowers plugin juga terpasang global agar aktif di luar proyek |

Perintah slash yang tersedia: `/arch`, `/test-all`, `/security-review`.

Permission default: menolak pembacaan `.env`, `.env.*`, `*.pem`, `*.key`; meminta konfirmasi untuk `git push`, `rm -rf`, `cargo publish`.

## 2. Verification Harness (CI Lokal)

Urutan wajib sebelum menyatakan fitur selesai (`verification-before-completion`):

```bash
rustup default stable          # sekali, jika belum di WSL
rustup component add rustfmt clippy
cargo fmt --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace --all-targets --locked
cargo audit
cargo deny check
cargo geiger                   # inventarisasi unsafe
```

Tambahan berkala:
```bash
cargo llvm-cov --workspace --html
cargo fuzz run fuzz_chat_request -- -max_total_time=60
cargo bench --workspace
```

Semua perintah dijalankan **di dalam WSL** pada `/root/rustopia/orkestra` (lihat `docs/architecture/00-host-profile.md`).

## 3. Test Harness per Fitur

- **Unit**: `#[cfg(test)] mod tests` di modul yang bersangkutan; `rstest` untuk tabel kasus; `mockall` untuk port trait.
- **Property**: `proptest` untuk invariant budget, UTF-8 detokenization, IP classifier; `proptest-regressions/` di-commit.
- **Snapshot**: `insta` untuk render chat template, envelope error, frame SSE; redacted `id`/`created`.
- **Integration**: `tower::ServiceExt::oneshot` pada `build_router(state)` tanpa socket; matriks auth 401/403/404; SSE cancel; `/healthz` & `/readyz`.
- **Model fixture**: model `tiny-random` (`safetensors`/GGUF <5 MB) dengan checksum pinned di `tests/fixtures/` agar test inference berjalan cepat tanpa unduhan jaringan.
- **Timing-safe**: uji constant-time pada build `--release` untuk jalur verifikasi API key (prefix hit vs miss).

## 4. Eval Harness (Inference)

Metrik yang dicatat untuk setiap run evaluasi:

| Metrik | Definisi | Target awal (i3-1005G1, ≤1B Q4) |
|---|---|---|
| TTFT | Time to first token | < 3 s (prompt 128 token) |
| TPOT | Time per output token | < 400 ms/token |
| Peak RSS | Memori proses saat inference | < 2,2 GiB |
| Keamanan UTF-8 | 0 `U+FFFD` pada 1000 token stream acak | 0 |
| Cancel latency | Waktu worker berhenti setelah SSE drop | < 1 s |
| Auth throughput | Verifikasi HMAC per detik | > 50k/s |

Skrip evaluasi (`scripts/eval.sh`) dijalankan terhadap server lokal `127.0.0.1:3000` dengan API key uji; tidak boleh memakai data produksi.

## 5. Supply Chain Gate

`Cargo.lock` & `rust-toolchain.toml` wajib di-commit. `cargo audit` dan `cargo deny check` adalah hard gate; `cargo geiger` bersifat informatif untuk memastikan `unsafe` hanya ada di batas FFI Candle.
