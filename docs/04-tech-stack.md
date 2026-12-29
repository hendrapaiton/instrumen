# 04 — Tech Stack & Daftar Dependency Proyek Android

> Status: **Spesifikasi tech stack untuk proyek Android di repository ini** (belum implementasi kode; matriks versi Fase 0 di ADR-0003)
> Tanggal: 2026-12-28
> Acuan: `00-preparation-architecture.md` (arsitektur), `01-api-contract.md` (kontrak), `02-room-and-state-design.md` (data), `03-external-project-roadmap.md` (fase).

Dokumen ini melengkapi dokumen arsitektur dengan daftar **seluruh komponen, library, tooling, dan constraint versi** yang akan dipakai proyek Android native Kotlin. Versi konkret ditetapkan saat bootstrap proyek di repository ini (matriks Fase 0: ADR-0003) dan dipin di `gradle/libs.versions.toml` (tidak memakai wildcard/`+`); dokumen ini menetapkan komponen dan batasannya agar tidak ada lagi yang belum diperhitungkan.

---

## 1. Baseline Build & Bahasa

| Komponen | Pilihan | Keterangan |
|---|---|---|
| Bahasa | **Kotlin 1.9.22** (terkunci ADR-0003) | Tanpa Java kecuali generated code (Room/KSP). |
| Build system | **Gradle Kotlin DSL** + version catalog `gradle/libs.versions.toml` + Gradle wrapper dipin | Semua dependency & plugin lewat catalog; tanpa versi dinamis. |
| Android Gradle Plugin (AGP) | **8.2.2** dengan Gradle wrapper **8.2.1** (terkunci ADR-0003) | Catat pasangan AGP/Kotlin/Gradle di README repo ini. |
| JDK | **JDK 17** (17.0.21.1 terinstal di host; JDK 21 tidak terinstal dan tidak dipakai) | JVM target Kotlin/Java disamakan (17); hindari campuran target. |
| SDK | `minSdk = 26`, **`compileSdk`/`targetSdk` = 33** (terkunci D11) | API 26 memberi `java.time`, TLS 1.2+, Keystore AES-GCM; platform/system-image API 33 sudah terinstal. |
| Annotation processing | **KSP** (bukan KAPT) untuk Room; plugin kotlinx.serialization untuk serializer | KSP lebih cepat dan sesuai Room modern. |
| Serialization | Plugin `kotlinx.serialization` + `kotlinx-serialization-json` | Runtime JSON: `Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = false }`. |
| Compose Compiler | `kotlinCompilerExtensionVersion = **1.5.10**` untuk Kotlin 1.9.22 (terkunci ADR-0003) | Jangan hardcode versi compiler terpisah dari pasangan Kotlin-nya. |
| Minify/optimasi | R8/ProGuard `isMinifyEnabled = true`, `isShrinkResources = true` untuk release | Aturan keep untuk serializer `@Serializable`, Retrofit interface, dan metadata reflection yang diperlukan. |
| Packaging | Android App Bundle (`bundleRelease`) untuk distribusi; APK hanya debug/internal | Signing key di luar repo. |
| Reproducibility | Gradle dependency locking/verification (opsional tapi disarankan), commit `libs.versions.toml`, wrapper, dan lockfile | `scripts` bukan bagian repo server `orkestra`. |

**Konstrain kompatibilitas yang harus dicek saat bootstrap:** AGP ↔ Gradle ↔ Kotlin ↔ Compose Compiler ↔ KSP ↔ Room; JDK ↔ AGP. Jangan menaikkan salah satunya tanpa menjalankan seluruh gerbang CI.

---

## 2. UI Layer (Presentation)

| Kebutuhan | Artifact / Komponen | Keterangan |
|---|---|---|
| UI toolkit | **Jetpack Compose** via Compose BOM | `androidx.compose:compose-bom`; semua artifact Compose memakai BOM (tanpa versi individual). |
| Design system | **Material 3** (`material3`, `material-icons-extended` bila perlu) | Tema, tipografi, komponen; `core:designsystem`. |
| Activity | `androidx.activity:activity-compose` | Satu `MainActivity` + `setContent`; `enableEdgeToEdge()` bila perlu. |
| Navigation | `androidx.navigation:navigation-compose` | Route type-safe (Kotlin serialization) atau string route sesuai versi; satu NavHost di `app`. |
| Lifecycle | `androidx.lifecycle:lifecycle-runtime-compose`, `lifecycle-viewmodel-compose`, `lifecycle-runtime-ktx` | `viewModel()` Compose, `collectAsStateWithLifecycle()`, `repeatOnLifecycle`; ViewModel MVVM. |
| Splash screen | `androidx.core:core-splashscreen` (opsional) | Splash minimal untuk cold start; tidak wajib jika tema sudah cukup. |
| Markdown chat | Renderer Markdown aman untuk Compose (dipilih saat bootstrap; **tanpa eksekusi HTML/JS/WebView**) | Kandidat dievaluasi dengan kriteria: OFFLINE, tanpa JS, dukungan code block/link, lisensi permisif. Fallback: render teks polos + code block monospace. |
| Code/JSON view | Komponen Compose kustom (`BasicText` monospace + pretty-print `Json` kotlinx.serialization) | Tidak perlu library tambahan untuk pretty-print JSON. |
| Gambar/avatar | Tidak ada kebutuhan gambar dari server | Tidak perlu Coil/Glide di v1. |
| Chart usage | Compose `Canvas` kustom untuk grafik ringan (opsional) | Jika butuh chart kompleks, evaluasi library Compose chart saat fitur dashboard dikerjakan; bukan dependency v1. |
| Adaptivitas | `WindowSizeClass` (`material3-window-size-class`) opsional | Tablet/foldable fase lanjut; layout dasar sudah responsif. |

**Tidak dipakai:** XML Views/ViewBinding, Fragment, LiveData, RxJava, Hilt/Dagger, EventBus. Semua state UI memakai `StateFlow` + `UiState` immutable.

---

## 3. Dependency Injection

| Kebutuhan | Artifact / Komponen | Keterangan |
|---|---|---|
| DI inti | `io.insert-koin:koin-android` | Modul per layer/fitur; `single`, `factory`, `viewModelOf`. |
| Integrasi Compose | `io.insert-koin:koin-androidx-compose` | `koinViewModel()` di layar Compose. |
| Testing | `io.insert-koin:koin-test`, `koin-test-junit4` | `verify()`/`checkModules()` untuk graf dependency. |
| Anotasi Koin | Tidak dipakai di v1 (pakai DSL modul eksplisit) | Menghindari KSP tambahan; struktur modul tetap modular. |

**Aturan:** constructor injection; tidak ada `GlobalContext.get()`/service locator di ViewModel/domain/data; `ApiClientFactory`, repository, DAO, dan provider kredensial didaftarkan eksplisit.

---

## 4. Data Layer

| Kebutuhan | Artifact / Komponen | Keterangan |
|---|---|---|
| Database lokal | **Room**: `androidx.room:room-runtime`, `room-ktx`, `room-compiler` (KSP processor), `room-paging`, `room-testing` | Skema v1 di `02-room-and-state-design.md`; `exportSchema = true`; migrasi eksplisit. |
| Paging daftar percakapan | `androidx.paging:paging-runtime`, `paging-compose` | `PagingSource` Room untuk daftar percakapan/pesan yang panjang; alternatif `Flow` list untuk skala kecil tetap dimungkinkan. |
| Preferences non-rahasia | `androidx.datastore:datastore-preferences` | `SettingsDataStore` (profil aktif, tema, retensi, flag opt-in). Bukan untuk secret. |
| Retensi/pembersihan | `androidx.work:work-runtime-ktx` | WorkManager periodik harian untuk pembersihan record kedaluwarsa; test dengan `work-testing`. |
| Scheduler/async | `org.jetbrains.kotlinx:kotlinx-coroutines-android` (+ `kotlinx-coroutines-core`) | `Dispatchers.IO` untuk network/DB; `SupervisorJob` application scope; tanpa `GlobalScope`. |
| Waktu | `java.time` (API 26+) | Tanpa desugaring; kamus waktu UTC epoch di Room; `Clock` abstrak untuk test. |
| Encoding | `android.util.Base64` / `java.util.Base64` + `ByteBuffer`/`FloatArray` | Decode base64 embeddings little-endian float32; tidak perlu library tambahan. |
| Export/import | `kotlinx.serialization` + Storage Access Framework (opsional fase lanjut) | Hanya JSON data non-rahasia. |

**Kredensial aman (tanpa dependency eksternal wajib):**

| Kebutuhan | Komponen | Keterangan |
|---|---|---|
| Enkripsi secret | **Android Keystore** (platform API) dengan `KeyGenParameterSpec` AES-256-GCM, IV acak 12 byte, AAD `credentialId || profileId` | `SecureKeyMaterial` + `KeystoreCredentialStore`; ciphertext + IV di file privat/Preferences/DataStore terpisah. |
| Wrapper AEAD | Opsional: `com.google.crypto.tink:tink-android` jika tim memilih AEAD helper | Default v1: implementasi langsung Android Keystore; Tink hanya bila disetujui saat bootstrap. |
| AndroidX Security Crypto | **Tidak dipakai** (`androidx.security:security-crypto` sudah tidak direkomendasikan untuk proyek baru) | Hidrasi kunci/API langsung lewat Keystore. |
| File/Preferences ciphertext | `java.io.File` + `AtomicFile` atau Preferences/DataStore terpisah | Tidak pernah menyimpan plaintext key/token. |

**Tidak dipakai:** SQLCipher (fase hardening opsional), Realm/ObjectBox, Room `fallbackToDestructiveMigration` di release.

---

## 5. Network Layer & Stream Processing

| Kebutuhan | Artifact / Komponen | Keterangan |
|---|---|---|
| HTTP client | `com.squareup.okhttp3:okhttp` | Satu base client + turunan timeout JSON/SSE; HTTP/2 & TLS default. |
| SSE | `com.squareup.okhttp3:okhttp-sse` (atau parser SSE manual di atas `Call`/`ResponseBody` bila kontrol lebih dibutuhkan) | Wajib mendukung header `Authorization`, parsing chunk mentah, komentar keep-alive, `event: error`, `[DONE]`. Pilihan final dicatat di ADR repo ini. |
| REST | `com.squareup.retrofit2:retrofit` + `retrofit2-kotlinx-serialization-converter` (atau converter bawaan sesuai versi Retrofit) | Hanya endpoint unary JSON; SSE tidak lewat Retrofit jika memakai `EventSource`. |
| JSON | `org.jetbrains.kotlinx:kotlinx-serialization-json` | DTO `@Serializable`; polymorphic serializer untuk `prompt`/`stop`/`input` string|array; `JsonElement` untuk schema/arguments. |
| Logging debug | `com.squareup.okhttp3:logging-interceptor` **hanya debug** | Level `BASIC`/`HEADERS` + `redactHeader("Authorization")`, `redactHeader("X-API-Key")`, tanpa `BODY`. |
| HTTP testing | `com.squareup.okhttp3:mockwebserver` | Fixture kontrak REST & SSE (chunked split UTF-8, error event, timeout, cancel). |
| Validasi base URL | Kode internal di `core:network` | `HttpUrl` OkHttp untuk parsing; hanya `http`/`https`, tanpa userinfo/fragment. |
| Parsing SSE | Parser internal (`core:network`) / `okhttp-sse` | State machine baris `event:`/`data:`/komentar; buffer byte mentah; decode UTF-8 setelah baris lengkap. |
| Watchdog/timeout | `OkHttpClient` timeout + coroutine `withTimeout`/watchdog internal | JSON: connect 10 s, read/call 130 s. SSE: connect 10 s, read 30 s, callTimeout 0 + watchdog 130 s/inaktivitas 30–45 s. |
| Validasi JSON Schema strict | Validator pure-Kotlin internal (subset strict: `additionalProperties:false`, `required` lengkap, tanpa root `anyOf`/`oneOf`, node/properti ≤5.000, depth ≤10, enum ≤1.000) | Tidak perlu library JSON Schema eksternal di v1; ditambah test unit. Bila kelak butuh JSON Schema penuh, evaluasi library Android-compatible terpisah. |
| Redaksi log | Wrapper `Logger` internal di `core:common` (`BuildConfig.DEBUG` only; redaksi key/header/body) | Tidak wajib Timber; bila memakai Timber, hanya debug tree. |
| DTO mapping | Mapper internal (`core:network`) | DTO ↔ domain model; tidak ada DTO/Retrofit di presentation/domain. |

**Tidak dipakai:** Ktor Client, Gson/Moshi, Apollo/GraphQL, gRPC, WebSocket (server tidak menyediakannya), HTML/WebView.

---

## 6. Auth & Keamanan Aplikasi

| Kebutuhan | Komponen | Keterangan |
|---|---|---|
| API key (default) | Header `Authorization: Bearer` via `AuthInterceptor` | Validasi regex lokal; tidak pernah query/cookie; `CredentialProvider` + `KeystoreCredentialStore`. |
| OIDC/JWT (opsional fase lanjut) | `net.openid:appauth` + `androidx.browser:browser` (Custom Tabs) bila server mode `jwt`/`both` | Tidak diimplementasikan di v1; abstraksi `CredentialProvider`/`TokenStore` disiapkan. |
| Token refresh (JWT) | `okhttp3.Authenticator` / repository refresh sekali | Hanya untuk JWT, bukan API key; 401 API key tidak di-retry. |
| Proteksi layar input key | `WindowManager.LayoutParams.FLAG_SECURE` (platform API) | Layar tambah/ganti kredensial. |
| Network security | `network_security_config.xml` | Release: cleartext `false`; debug: hanya `10.0.2.2`, `127.0.0.1`, `localhost`/host lab eksplisit. |
| Backup | `android:allowBackup="false"` + `fullBackupContent` + `dataExtractionRules` | Exclude DB, DataStore, file kredensial. |
| Certificate pinning | Opsional per deployment (konfigurasi `CertificatePinner`) | Tidak default v1; release tetap memakai verifikasi CA sistem. |
| Dependency & supply chain | Gradle dependency verification/locking + review manual; tanpa library analytics/crash pihak ketiga | Tidak ada pengiriman prompt/secret ke pihak ketiga. |

---

## 7. Testing Stack

| Area | Artifact / Komponen | Cakupan |
|---|---|---|
| Unit test JVM | `junit:junit` (JUnit4, default Android), `kotlinx-coroutines-test` | Use case, mapper, validator schema, kalkulasi budget/cosine, error mapper. |
| Flow/state test | `app.cash.turbine:turbine` | `StateFlow`/Flow coordinator, ViewModel UDF. |
| Mock HTTP/SSE | `okhttp3:mockwebserver` | Kontrak request/response, error envelope, header auth/kuota, SSE chunked, cancel/timeout. |
| Android runtime di JVM | `org.robolectric:robolectric` + `androidx.test:core-ktx` | DAO Room in-memory, Resource string, komponen ringan tanpa emulator (di mana sesuai). |
| Instrumented Android | `androidx.test.ext:junit`, `androidx.test:runner`, `androidx.test:rules`, `androidx.test.espresso:espresso-core` (bila diperlukan) | Keystore, Room migration `MigrationTestHelper`, end-to-end UI. |
| Room | `androidx.room:room-testing` | DAO in-memory + `MigrationTestHelper`. |
| Compose UI | `androidx.compose.ui:ui-test-junit4` + `ui-test-manifest` (debug) | Layar onboarding, chat streaming, stop, tool call, responses cancel, embeddings. |
| Koin | `io.insert-koin:koin-test`, `koin-test-junit4` | Verifikasi graf modul. |
| WorkManager | `androidx.work:work-testing` | Test worker retensi. |
| Assertion | `com.google.truth:truth` (opsional) atau JUnit assertions | Pilih salah satu konsisten; Truth memudahkan pesan error. |
| Approval/snapshot | Tidak wajib; snapshot JSON/SSE dapat berupa file fixture + assert struktur | Hindari library snapshot berat. |
| UI device test | **apksim/droidsim di Linux** (D12, ADR-0003 §7): image Docker `ghcr.io/aglose/apksim:<versi terpin>` menjalankan APK aplikasi + APK androidTest headless via `instrument.py` (tanpa KVM/VM), atau droidsim via Android CLI | Bukan AVD/emulator di Linux; AVD Windows/physical hanya fallback untuk kasus di luar batas simulator (versi Android lama, Play Services, multi-proses, timing perangkat nyata). |
| Static analysis | Android Lint, detekt, ktlint (atau Spotless) | Dijalankan di CI bersama test. |

---

## 8. Tooling & Operasional Repo

| Kebutuhan | Pilihan | Keterangan |
|---|---|---|
| CI | GitHub Actions/GitLab CI (pilih sesuai hosting repo) | Job: `assembleDebug`, `testDebugUnitTest`, `lintDebug`, `detekt`, `ktlintCheck`, `assembleRelease`; instrumented nightly/manual. |
| Format & lint | `ktlint` + `detekt` (atau `spotless` wrapper) | Aturan sama dengan `orkestra`? Tidak wajib; yang penting konsisten dan gagal pada pelanggaran. |
| Version catalog | `gradle/libs.versions.toml` | Semua versi plugin/library dipin di sini. |
| Secret signing | `keystore.properties`/environment CI, di luar Git | `.gitignore` wajib mencakup file signing. |
| Dokumentasi repo ini | `README.md`, `docs/architecture.md`, `docs/acceptance/` | Mencatat commit SHA `orkestra` saat sinkronisasi kontrak dan bukti uji. |
| Crash/analytics | Tidak ada di v1; jika ditambahkan nanti: opt-in, tanpa PII/secret/prompt | Bukan dependency dasar. |

---

## 9. Pemetaan Fitur → Komponen (Antisipasi Celah)

| Fitur | Komponen kunci yang dipakai |
|---|---|
| Onboarding, profil, kredensial | Compose + Navigation + Koin + DataStore + Keystore + OkHttp/Retrofit |
| Models cache | Room + Retrofit + Paging/Flow |
| Chat history panjang | Room + Paging 3 (`room-paging`, `paging-compose`) |
| Chat streaming & Stop | `okhttp-sse`/parser internal + `GenerationCoordinator` + coroutines + Room |
| Markdown aman | Renderer Markdown Compose tanpa JS/WebView (dipilih saat bootstrap) |
| Structured output | kotlinx.serialization + validator schema internal |
| Tool calling | Room (`tool_definitions`, `tool_calls`) + parser SSE + Compose UI |
| Completions/Responses | Retrofit + SSE + WorkManager (retensi) + Room |
| Embeddings | OkHttp/Retrofit + Base64/FloatArray + Room (opt-in) + cosine internal |
| Usage & kuota | `QuotaHeaderInterceptor` + Room (`quota_snapshots`, `usage_events`) + Compose Canvas/teks |
| Diagnostics | OkHttp/Retrofit + parser teks Prometheus sederhana |
| Pemulihan process death | Room + `markInterruptedForStreaming()` + WorkManager retensi |
| Pengujian kontrak | MockWebServer + fixture JSON/SSE + Robolectric/instrumented |

---

## 10. Ringkasan Library per Modul

| Modul | Dependency utama |
|---|---|
| `app` | Compose BOM, Material 3, Activity Compose, Navigation Compose, Lifecycle Compose/ViewModel, Koin Android/Compose, WorkManager, core-splashscreen (opsional) |
| `core:common` | Coroutines core/android, Logger internal |
| `core:model` | Kotlin stdlib + kotlinx.serialization core bila model perlu `@Serializable` (domain model sebaiknya murni; serializer di DTO) |
| `core:network` | OkHttp, okhttp-sse (atau parser sendiri), Retrofit + kotlinx.serialization converter, kotlinx-serialization-json, logging-interceptor (debug) |
| `core:database` | Room runtime/ktx/compiler (KSP), room-paging, Paging, kotlinx-coroutines |
| `core:datastore` | DataStore Preferences, Android Keystore (platform), Tink (opsional) |
| `core:designsystem` | Compose BOM, Material 3, Material Icons Extended (opsional), Markdown renderer (dipilih) |
| `feature:*` | `core:*` terkait, Koin, Lifecycle/Compose; tidak mengimpor Retrofit/Room langsung di presentation/domain |
| Test semua modul | JUnit4, kotlinx-coroutines-test, Turbine, MockWebServer, Robolectric, Koin-test, Room-testing, Compose UI test, Work-testing |

---

## 11. Yang Sengaja Tidak Dipakai di v1

- Hilt/Dagger, Koin Annotations, XML Views/ViewBinding, LiveData, RxJava.
- Ktor Client, GraphQL/Apollo, WebSocket, gRPC.
- Gson/Moshi (pakai kotlinx.serialization).
- SQLCipher, Realm/ObjectBox.
- Firebase Analytics/Crashlytics/Remote Config (tidak ada telemetry pihak ketiga yang mengirim prompt/secret).
- AppAuth/OIDC penuh (ditunda sampai server mode `jwt`/`both`).
- Coil/Glide (tidak ada gambar dari server), library chart berat.
- WebView/HTML rendering untuk output model (risiko injeksi skrip).

---

## 12. Catatan Sinkronisasi

- Dokumen ini melengkapi `00-preparation-architecture.md` §4–§5 dan `03-external-project-roadmap.md` §2; bila tim memilih library berbeda saat bootstrap, catat keputusan + alasan di ADR repo ini (`docs/adr/`, mulai ADR-0003) dan perbarui tabel di sini agar tidak ada dependency "liar".
- Penambahan dependency baru wajib melalui review: cek lisensi, ukuran, maintenance, izin, dan dampak keamanan; tambahkan ke version catalog dan daftar ini.
- Semua versi library/plugin dipin di repo ini sesuai ADR-0003; dokumen server `orkestra` di luar repo ini tidak menetapkan nomor versi Android. Bila matriks harus berubah, catat ADR baru di `docs/adr/` repo ini.
