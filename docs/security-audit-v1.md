# Audit Keamanan v1 — Instrumen

Tanggal: 2027-01-01 · Periode: Fase 0–8 (P0–P7) · Acuan: `docs/03` §7 kriteria penerimaan (baris keamanan), `docs/02` §7/§9

Setiap item di bawah dipasangkan dengan bukti yang dapat dijalankan ulang
dari repo ini (perintah, test, atau file:line). Status: **LULUS** = bukti ada
dan hijau pada commit audit ini; **CATATAN** = perilaku disengaja dengan
justifikasi.

## 1. Kredensial & secret

| Item | Status | Bukti |
|---|---|---|
| Secret tidak pernah di Room (hanya metadata + storageKey) | LULUS | `core/database/.../entity/Profiles.kt` (`CredentialEntity` tanpa kolom secret); test instrumented Fase 3 membaca semua kolom `credentials` dan memastikan tidak ada secret — suite instrumented hijau |
| Secret tidak pernah di DataStore | LULUS | `core/datastore/.../SettingsDataStore.kt` hanya menyimpan preferensi non-rahasia (komentar kelas + isi `Keys`); grep pola `llm_(dev\|test\|live)_[0-9a-f]` di `src/main` seluruh modul: **tidak ada hasil** (2027-01-01) |
| Ciphertext AES-256-GCM + AAD per entri di file privat | LULUS | `core/datastore/.../security/KeystoreCredentialStore.kt` (IV 12 byte acak || ciphertext, AAD `credentialId‖profileId`); roundtrip + AAD salah gagal dibuktikan instrumented test Fase 3 |
| `RedactedSecret.toString()` tidak membocorkan nilai | LULUS | `core/datastore/.../security/CredentialSecretStore.kt` (`toString() = "***"`) |
| File kredensial yatim dibersihkan retensi | LULUS | `RetentionExecutor.runRetention` + `RetentionInstrumentedTest` (file yatim terhapus, file sah tetap) |

## 2. Jaringan & log

| Item | Status | Bukti |
|---|---|---|
| Cleartext release tertutup | LULUS | `app/src/main/res/xml/network_security_config.xml`: `cleartextTrafficPermitted="false"` (base-config); override debug hanya untuk `127.0.0.1`/`localhost`/`10.0.2.2` di `app/src/debug/...` dan tidak ikut ke release (`assembleRelease` hijau) |
| Header auth teredaksi di log, tanpa BODY | LULUS | `core/network/.../ApiClientFactory.kt`: `HttpLoggingInterceptor` level `HEADERS` + `redactHeader("Authorization")`/`redactHeader("X-API-Key")` |
| Key tidak pernah di query/URL | LULUS | Auth hanya header-only (`AuthInterceptor`); test keamanan logging Fase 2 assert header benar dan key tidak muncul di URL/query |
| `/metrics` tidak tampil default | LULUS | Toggle `developerMetricsEnabled` default `false` (`SettingsDataStore`); seksi Diagnostics hanya dirender bila toggle aktif (`feature/settings/.../SettingsScreen.kt`); UI test Fase 7 membuktikan label metrik tidak ada di layar default |

## 3. Penyimpanan & backup

| Item | Status | Bukti |
|---|---|---|
| `allowBackup=false` | LULUS | `app/src/main/AndroidManifest.xml` |
| Backup rules mengecualikan database/sharedpref/file | LULUS | `res/xml/backup_rules.xml` + `res/xml/data_extraction_rules.xml` (cloud-backup dan device-transfer sama-sama exclude ketiganya) — lapis kedua bila backup kelak diaktifkan |
| `FLAG_SECURE` pada layar input key | LULUS | `feature/connections/.../ConnectionsScreen.kt` (`addFlags(FLAG_SECURE)` saat layar key tampil, dibersihkan saat dispose) |

## 4. Perilaku generasi & kuota

| Item | Status | Bukti |
|---|---|---|
| Nol auto-retry POST generasi | LULUS | Coordinator menjalankan tepat satu POST per kirim; instrumented Fase 4/5 assert `requestCount == 1` setelah 401/Stop |
| Tidak ada request tanpa kredensial | LULUS | `AuthInterceptor` gagal lokal tanpa token; test Fase 2 assert `requestCount` tidak bertambah |
| Throttle persistensi stream | LULUS (fungsional) | Konstanta `PERSIST_THROTTLE_MS = 200` di `GenerationCoordinator`; instrumented `tenThousandChunkStreamAccumulatesCorrectly` membuktikan akumulasi 10.000 chunk benar & selesai cepat. **Catatan:** penghitungan pasti jumlah write Room tidak diuji karena `MessageDao` tidak dapat di-wrap tanpa refactor coordinator — bukti bersifat fungsional, bukan hitungan write |
| Usage null tidak tampil sebagai 0 | LULUS | Aturan M1 di seluruh jalur (chat Fase 5, responses Fase 7 `normalizedUsage`); instrumented `responseFailedZeroUsageTreatedAsUnavailable` |

## 5. Build & dependensi

| Item | Status | Bukti |
|---|---|---|
| R8 aturan serializer/Retrofit | LULUS | `app/proguard-rules.pro` (`-keep @Serializable`, `$$serializer`, signature annotations); `assembleRelease` hijau |
| Tanpa wildcard versi | LULUS | `gradle/libs.versions.toml` — grep `+` hanya menemukan baris komentar; semua versi terpin eksplisit |
| Signing keys di luar Git | LULUS | `.gitignore` memuat `*.keystore`, `*.jks`, `keystore.properties`, `google-services.json` (sejak Fase 0) |
| Graf Koin produksi ter-resolve | LULUS | `KoinGraphInstrumentedTest` (semua binding kunci + kelima ViewModel dapat dibuat) |

## 6. Catatan yang disengaja

- **`/metrics` publik tanpa auth di server** adalah kontrak server (`01` §5); mitigasi klien: hanya tampil via opt-in developer dan tidak pernah di-fetch otomatis. Eksposur jaringan server adalah tanggung jawab deployment (bind loopback), di luar kendali aplikasi.
- **Cleartext debug untuk host lokal** dibatasi tiga hostname eksplisit dan hanya di source-set debug; release tidak memilikinya.
- **Tidak ada certificate pinning** (roadmap §7 ditunda dengan pemicu) — komunikasi diasumsikan ke server lab tepercaya via HTTPS di luar host lokal.

## Hasil

Tidak ada temuan kategori tinggi yang terbuka pada audit ini. Seluruh item
gerbang keamanan `docs/03` §7 terpenuhi dengan bukti yang dapat diulang
dari repo; dua butir di atas (§4 throttle, §6 pinning) terdokumentasi
apa adanya.
