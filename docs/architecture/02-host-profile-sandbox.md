# Profil Host Sandbox (instabox) & Batasan Lingkungan

Dicatat: 2026-12-28 dari pengukuran langsung di mesin ini. Dokumen ini melengkapi
`00-host-profile.md` (host WSL desain) untuk host eksekusi aktual. Bila profil lama
dan dokumen ini berbeda, **dokumen ini yang berlaku untuk mesin ini**.

## Identitas & Fakta Terukur

| Item | Nilai terukur |
|---|---|
| Mesin | VM Firecracker (instabox, ID `m_agrkry5pmxikkyljyzpuuixjjq`, nama `balasiaga`) |
| OS | Debian GNU/Linux 13 (trixie), kernel `6.18.60-instabox`, x86_64 |
| CPU | AMD EPYC, **4 vCPU** efektif (`nproc` = 4; 4 core, 1 thread/core), cache L3 32 MiB |
| Fitur CPU | AVX, AVX2, AVX-512F/BW/CD/DQ/VL/VNNI/BF16, FMA, SSE4 — lengkap untuk kernel Candle CPU |
| GPU | **tanpa GPU** — tidak ada `/dev/dri`, tidak ada perangkat VGA/3D terdeteksi |
| RAM | **8 GiB** total; terpakai ±4,4 GiB oleh proses lain, tersedia ±3,4 GiB; swap 4,0 GiB (terpakai ±1 GiB) |
| Disk | `/data` 20 GiB (bebas ±5,5 GiB saat dicatat); disk root 16 GiB (bebas ±4,1 GiB) |
| Jaringan | Keluar (outbound) berfungsi; tanpa port publik bawaan — akses masuk via SSH/dashboard instabox |
| Toolchain | Rust 1.100.1 terpasang & aktif (rustfmt, clippy); cargo-audit & cargo-deny dipasang manual |

## Perbandingan dengan Host Desain (`00-host-profile.md`)

| Aspek | Host desain (WSL/i3) | Host sandbox ini | Konsekuensi |
|---|---|---|---|
| CPU | i3-1005G1 2C/4T | EPYC 4 vCPU AVX-512 | ±2× inti; `-C target-cpu=native` tetap dipakai |
| RAM efektif | 3,7 GiB WSL, tersedia 2,7 GiB | 8 GiB, tersedia ±3,4 GiB (berbagi) | Budget RSS 2,15 GiB tetap aman; **tidak dinaikkan** |
| Disk bebas | 953 GiB | ±5,5 GiB di `/data` | Kendala terberat: `target/` (±4,2 GiB) mendominasi |
| GPU | Intel UHD (tidak dipakai) | tanpa GPU | Backend Candle CPU `default-features = false` tetap benar |

## Implikasi & Penyesuaian

1. **Disk adalah batas keras.** Build workspace penuh gagal di tengah bila bebas < ±3 GiB
   (`No space left on device` pernah terjadi). Artefak `target/` proyek lain tidak boleh
   dihapus tanpa persetujuan eksplisit; pembersihan hanya untuk artefak build yang dapat
   dibangun ulang.
2. **RAM tersedia fluktuatif** karena berbagi dengan proses/proyek lain. Admission
   1 slot + antrean terbatas di `orkestra` tetap dipertahankan.
3. **Port tidak publik.** Bind `127.0.0.1:3000` tetap benar; ujicoba cukup via loopback.
   Publikasi port hanya bila diminta eksplisit (`instabox-port publish`).
4. **Model nyata ditunda.** Unduhan model 0,5B (~400 MB) secara ruang mungkin, tetapi
   dikombinasikan dengan `target/` akan menekan disk di bawah ambang aman; fase ini
   memakai fixture tiny.

## Perintah Audit (dapat diulang)

```bash
cat ~/MACHINE.md
lscpu | grep -E 'Model name|^CPU\(s\)|Thread|Core'
grep -m1 flags /proc/cpuinfo
free -h
df -h /data /
ls /dev/dri || echo "no GPU"
nproc
rustup toolchain list && rustc --version
```
