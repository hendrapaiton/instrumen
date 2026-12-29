# ADR-0001: Adaptasi Proyek ke Host Sandbox Secara In-Place

- Status: Diterima (2026-12-28)
- Konteks: `docs/architecture/02-host-profile-sandbox.md`

## Konteks

Proyek dirancang untuk host WSL (i3, RAM 3,7 GiB, disk 953 GiB). Host eksekusi aktual
adalah VM sandbox: EPYC 4 vCPU, RAM 8 GiB tersedia ±3,4 GiB, disk 20 GiB dengan
±5,5 GiB bebas, tanpa GPU. Profil lama tidak akurat untuk mesin ini dan kendala disk
tidak tertangani.

## Keputusan

**Adaptasi in-place** (Pendekatan A): proyek yang ada disesuaikan dengan host ini
melalui dokumen profil baru (dokumen ini + `02-host-profile-sandbox.md`), skrip
ujicoba dengan disk-guard 3 GiB (`scripts/host_trial.sh`), dan laporan trial —
tanpa perubahan arsitektur domain/auth/engine dan tanpa melonggarkan batas keamanan.

Alternatif yang ditolak: (B) proyek baru dari nol khusus host ini — membuang 153 test
dan harness M0–M7; (C) uji apa adanya tanpa adaptasi — profil tetap salah dan risiko
disk penuh tidak tertangani.

## Konsekuensi

- Positif: seluruh pengujian dan batas keamanan yang ada tetap berlaku; penyesuaian
  terkonsentrasi pada operasional host (disk, profil, pengukuran).
- Negatif/diterima: `target/` tetap menjadi konsumsi disk terbesar; model nyata
  ditunda hingga ruang disk memungkinkan; angka kinerja hanya berlaku untuk host ini
  dan fixture tiny.
- Tindak lanjut: bila dipindah ke host yang disknya lapang, pertimbangkan kembali
  keputusan model nyata dan `memory_budget_bytes` melalui ADR baru.
