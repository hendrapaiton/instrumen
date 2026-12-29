# Snapshot Konteks Server — Manifest

> Status folder ini: **salinan historis (snapshot) dari repository server `orkestra`**,
> bukan dokumen hidup repo `otodidak` dan bukan jalur baca utama implementasi klien.
> Jalur baca utama klien adalah `docs/00–04`, `ROADMAP.md`, dan ADR asli repo ini di
> `docs/adr/` (mulai ADR-0003). Isi snapshot ini hanya diperbarui melalui gerbang
> *contract sync* (ROADMAP Fase 1) ketika kontrak/fitur server berubah.

## Asal & sinkronisasi

| Item | Nilai |
|---|---|
| Repo asal | `orkestra/` (server Rust; path WSL `/root/rustopia/orkestra`) |
| Sinkronisasi terakhir | 2026-12-29 — HEAD server `f98b751956a935d0720b3ff3f4184c4d0580f51b` |
| SHA asal konten | `ae3b2648d3e171f3d89c4f71dda6c7b43d289dd8` (isi kontrak tidak berubah sejak itu selain rename `proctor` → `orkestra`) |
| Penyesuaian saat disalin | Hanya path rujukan lokal di `docs/00–04` klien dan provenance di ADR-0002; isi teknis tidak diubah. Path UNC rusak (`\root\orkestra`) diperbaiki ke `\root\rustopia\orkestra` pada Fase 0. |

## Berkas yang termasuk

- `docs/architecture/00-host-profile.md`, `01-design.md`, `02-host-profile-sandbox.md`
  (dua terakhir ditambah pada Fase 0 agar rujukan harness di bawah terpenuhi)
- `docs/architecture/adr/0001-sandbox-host-adaptation.md` (ditambah pada Fase 0),
  `adr/0002-android-client-architecture.md` (framing repo diselaraskan pada Fase 0)
- `docs/harness/00-harness-spec.md`, `01-acceptance-report.md`,
  `02-usage-workflow.md`, `03-host-sandbox-trial.md`, `04-api-live-test.md`, dan
  `eval-output.txt`, `fuzz-output.txt`, `qa-e2e-output.txt`, `verify-output.txt`

## Cara membaca snapshot ini (penting)

- Perintah, path (`/root/rustopia/orkestra`, `scripts/*`, `crates/*`, `cargo …`),
  dan variabel `APP_*` di berkas-berkas ini adalah **operasional repo server** pada
  SHA asalnya. Semuanya benar *di sana*; semuanya tidak resolve dan tidak boleh
  dijalankan dari repo `otodidak` ini.
- Angka QA dalam output lama bersifat historis dan saling menumpuk dua generasi:
  dokumen `02-usage-workflow.md` / `qa-e2e-output.txt` memuat hasil **159 PASS / 9
  deviasi**, sedangkan addendum di `03-host-sandbox-trial.md` §7 dan
  `04-api-live-test.md` memuat hasil yang lebih baru, **167 PASS / 2 deviasi
  diketahui**. Angka yang berlaku dan terverifikasi ulang pada 2026-12-29 adalah
  yang terakhir: `scripts/qa_e2e.sh` pada HEAD `f98b751…` (167 PASS / 0 FAIL).
  Deviasi bernomor lama (mis. #8) **tidak** boleh dikutip sebagai fakta aktif.
- Contoh lama di salinan `01-design.md` (mis. status `response_format` pada masanya)
  telah terlampaui oleh `docs/01-api-contract.md` aktual di repo ini; bila berbeda,
  kontrak klien yang menang.

## Aturan pembaruan

Snapshot hanya disentuh saat *contract sync*: salin ulang berkas terkait dari repo
server pada SHA baru, perbaiki hanya path lokal, catat SHA baru pada tabel di atas
dan di `ROADMAP.md` (§2.5/§2.6, G2), lalu jalankan `scripts/qa_e2e.sh` server sebagai
bukti. Di luar itu, folder ini dibaca-saja (read-only secara konvensi).
