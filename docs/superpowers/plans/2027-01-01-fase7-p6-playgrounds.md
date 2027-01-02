# Fase 7 (P6): Completions, Responses, Embeddings, Diagnostics — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Empat permukaan API yang belum terekspos kini dapat dipakai dari aplikasi: Diagnostics `/metrics` (developer mode), playground Completions legacy, Embeddings dengan cosine lokal, dan playground Responses dengan cermin Room + lifecycle cancel/sync yang benar.

**Architecture:** Satu `PlaygroundRepository` (domain di `features`, implementasi `AppPlaygroundRepository` di `app/data`) men-resolution profil aktif + kredensial + `ApiClientSet` per panggilan dengan pola yang sama seperti `GenerationCoordinator`. Satu `PlaygroundViewModel` menggerakkan layar Playground bersegmen; Diagnostics digerakkan `SettingsViewModel` yang sudah ada. Fondasi yang sudah ada dipakai apa adanya: DTO + Retrofit API + stream client + `EmbeddingVectors` decoder di `core:network`, tabel `completion_runs`/`response_records`/`embedding_records` di `core:database`, toggle riwayat di `SettingsDataStore` (sudah ada `saveCompletionHistory`/`saveEmbeddingHistory` sejak P2).

**Tech Stack:** Kotlin 1.9.20, Jetpack Compose + Material 3, Room 2.5.2, Koin, kotlinx.serialization, MockWebServer (instrumented, AVD API 33; Compose di-ignore terprogram di apksim).

**Spec:** `docs/superpowers/specs/2027-01-01-fase7-p6-playgrounds-design.md`

## Global Constraints

- Kontrak `docs/01` §6.6: `echo=true` ditolak **lokal** sebelum request; streaming completions tidak pernah menampilkan usage; tidak ada field `tools`/`response_format`/`stream_options` yang dikirim.
- Kontrak `docs/01` §6.8: `id` Responses baru muncul di event pertama; Stop wajib memanggil `POST /v1/responses/{id}/cancel` begitu id diketahui lalu menutup SSE (bukan sebaliknya); EOF tanpa `[DONE]` = gagal; `GET` 404 → status lokal `EXPIRED`; record kedaluwarsa lokal setelah 3600 s; `store=false` yang sudah final tidak pernah di-GET/di-cancel.
- Kontrak `docs/01` §6.7: embeddings hanya bila `embedBaseUrl` profil terisi; input 1..64; base64 = float32 little-endian dan harus identik byte-level dengan float; `dimensions` salah → error server terpetakan, bukan truncation lokal.
- Usage semua-nol pada record Responses `failed`/`cancelled` diperlakukan tidak tersedia (M1) — UI tidak menampilkan `0` sebagai usage final.
- Setiap `GET /v1/responses/{id}` memakan kuota request: sinkronisasi hanya manual atas tindakan pengguna; tidak ada polling otomatis di mana pun (termasuk metrics).
- Riwayat opt-in default **off** (`saveCompletionHistory`/`saveEmbeddingHistory`); cermin Responses selalu disimpan sebagai catatan lifecycle.
- Tanpa perubahan skema Room (tidak ada migrasi), tanpa dependensi baru, tanpa perubahan server. SDK 33/JDK 17 tetap (D11/D2).
- Diagnostics hanya terlihat bila `developerMetricsEnabled == true`; default toggle adalah off di semua build.

## Review Focus

- **CRITICAL**: Stop pada Responses stream yang hanya menutup SSE tanpa memanggil endpoint cancel — task server tetap berjalan dan membakar kuota. Diuji Task 5 (server mencatat request cancel terjadi sebelum stream ditutup).
- **CRITICAL**: Record Responses ditandai COMPLETE padahal stream error/EOF tanpa `[DONE]` (server Responses mengirim error TANPA `[DONE]` secara desain) — pengguna mengira jawaban final. Diuji Task 5.
- **HIGH**: `GET` sync pada record `store=false` yang sudah final atau yang sudah `EXPIRED` lokal membuang kuota dan/atau menimpa status lokal yang benar. Diuji Task 5 (tidak ada request kedua).
- **HIGH**: Cosine dihitung dari vektor beda dimensi atau vektor nol menghasilkan angka meyakinkan yang salah. Diuji Task 4 (cosine null untuk kedua kasus).
- **HIGH**: Segmen Embeddings tetap tampil/terkirim pada profil tanpa `embedBaseUrl` → 503 `model_unavailable` yang membingungkan. Diuji Task 4 (repo menolak lokal) dan Task 7 (segmen tidak tampil).
- **MEDIUM**: Riwayat completion/embedding tersimpan padahal toggle opt-in off. Diuji Task 3/4.

---

### Task 1: Fondasi playground + parser metrics + `fetchMetrics` (7d core)

**Files:**
- Create: `features/src/main/kotlin/id/instrumen/features/domain/Playgrounds.kt`
- Create: `app/src/main/kotlin/id/instrumen/android/data/AppPlaygroundRepository.kt`
- Modify: `app/src/main/kotlin/id/instrumen/android/di/AppModule.kt` (binding repository)
- Test: `features/src/test/kotlin/id/instrumen/features/MetricParserTest.kt`

**Interfaces:**
- Consumes: pola resolusi coordinator — `CredentialProvider.tokenFor(profileId, CredentialKind.API_KEY)`, `ApiClientFactory.clientFor(baseUrl, credentialId="profile-<id>", authMode, tokenProvider)`, `ServerProfileDao.getById`, `SettingsDataStore.settings` (flow `SettingsState` untuk `activeProfileId`).
- Produces (di `Playgrounds.kt`):
  - `data class MetricLine(val name: String, val labels: String?, val value: Double)`
  - `object MetricParser { fun parse(text: String): List<MetricLine> }` — baris `#`/blank dilewati; baris tanpa nilai numerik valid dilewati; labels = teks di dalam `{...}` atau null; hasil dibatasi 500 baris pertama.
  - `interface PlaygroundRepository` dengan method Task 1 saja dulu: `suspend fun fetchMetrics(): AppResult<List<MetricLine>>` (client health dari profil aktif; tanpa profil aktif → Failure NOT_FOUND "Profil aktif tidak ditemukan"). Method sub-fitur lain ditambahkan task masing-masing ke interface yang sama.
- `AppPlaygroundRepository(database: AppDatabase, credentialProvider: CredentialProvider, factory: ApiClientFactory, settingsDataStore: SettingsDataStore, clock: Clock)`.

- [ ] **Step 1: Write the failing tests** (`MetricParserTest`)

Kasus: baris `orkestra_requests_total{outcome="ok"} 42` → MetricLine("orkestra_requests_total", "outcome=\"ok\"", 42.0); baris tanpa label `go_goroutines 17` → labels null; komentar `# HELP` dan baris blank dilewati; baris rusak `bukan metrik sama sekali` dilewati; nilai `1.5e3` ter-parse 1500.0; input 600 baris valid → hasil 500.

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :features:testDebugUnitTest --tests "*MetricParserTest*"`
Expected: FAIL (kompilasi — simbol belum ada).

- [ ] **Step 3: Implement** `Playgrounds.kt` (MetricLine/MetricParser/interface dengan `fetchMetrics`) dan `AppPlaygroundRepository` dengan helper privat `resolveClient(embed: Boolean = false): AppResult<Pair<ServerProfileEntity, ApiClientSet>>` mengikuti pola coordinator (token → factory) + `fetchMetrics()` memakai `clients.health.metrics()` yang sudah berupa String + `MetricParser.parse`. Binding Koin `single<PlaygroundRepository>`.

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :features:testDebugUnitTest :app:assembleDebug`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add features/src/main/kotlin/id/instrumen/features/domain/Playgrounds.kt features/src/test/kotlin/id/instrumen/features/MetricParserTest.kt app/src/main/kotlin/id/instrumen/android/data/AppPlaygroundRepository.kt app/src/main/kotlin/id/instrumen/android/di/AppModule.kt
git commit -m "feat(playground): fondasi repository + parser metrics (7d core)"
```

### Task 2: Diagnostics UI di Pengaturan (7d UI)

**Files:**
- Modify: `features/src/main/kotlin/id/instrumen/features/presentation/ModelsAndSettingsScreens.kt` (seksi Diagnostics di SettingsScreen)
- Modify: `features/src/main/kotlin/id/instrumen/features/presentation/ModelsAndSettingsViewModels.kt` (`SettingsViewModel` + state)
- Modify: `app/src/main/kotlin/id/instrumen/android/di/AppModule.kt` (argumen baru SettingsViewModel)
- Test: `features/src/test/kotlin/id/instrumen/features/SettingsDiagnosticsTest.kt` (buat baru; pola fake existing di `ModelsAndSettings*Test` bila ada — bila tidak ada file test settings, buat dengan fake minimal mengikuti pola `ChatViewModelTest`)

**Interfaces:**
- Consumes: Task 1 (`PlaygroundRepository.fetchMetrics`, `MetricLine`); `SettingsItem.developerMetricsEnabled` + aksi `SetDeveloperMetricsEnabled` yang sudah ada.
- Produces:
  - `SettingsUiState` tambah: `metrics: List<MetricLine> = emptyList()`, `metricsLoading: Boolean = false`, `metricsError: String? = null`.
  - `SettingsUiAction.LoadMetrics`.
  - `SettingsViewModel(settingsStore, playgroundRepository)` — konstruktor bertambah satu parameter; `LoadMetrics` → loading → sukses mengisi `metrics`, gagal mengisi `metricsError`.
  - SettingsScreen: seksi "Diagnostics" dirender **hanya bila** `settings.developerMetricsEnabled`; berisi tombol "Muat metrik", error bila ada, dan daftar baris `nama{labels} = nilai` (maks 500 sesuai parser).

- [ ] **Step 1: Write the failing tests**

Kasus: state awal `metrics` kosong; `LoadMetrics` sukses → `metrics` terisi dari fake repository, `metricsError` null; `LoadMetrics` gagal → `metricsError` = pesan error fake. (Visibilitas seksi per toggle dibuktikan di Task 7 UI test; di sini cukup state VM.)

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :features:testDebugUnitTest --tests "*SettingsDiagnosticsTest*"`
Expected: FAIL (kompilasi).

- [ ] **Step 3: Implement** sesuai Interfaces; update binding Koin `SettingsViewModel(get(), get())`.

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :features:testDebugUnitTest :app:assembleDebug`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add features app/src/main/kotlin/id/instrumen/android/di/AppModule.kt
git commit -m "feat(settings): seksi Diagnostics developer mode (7d UI)"
```

### Task 3: Completions — repository + validasi lokal + riwayat opt-in (7a data)

**Files:**
- Modify: `features/src/main/kotlin/id/instrumen/features/domain/Playgrounds.kt` (tambah tipe + method)
- Modify: `app/src/main/kotlin/id/instrumen/android/data/AppPlaygroundRepository.kt`
- Test: `features/src/test/kotlin/id/instrumen/features/PlaygroundValidatorTest.kt` (baru)
- Test: `app/src/androidTest/kotlin/id/instrumen/android/p6/PlaygroundRepositoryInstrumentedTest.kt` (baru; pola setup meniru `GenerationCoordinatorInstrumentedTest`)

**Interfaces:**
- Produces (domain):
  - `data class CompletionParams(val promptLines: List<String>, val sampling: SamplingParams, val stream: Boolean, val saveHistory: Boolean, val echo: Boolean = false)`
  - `data class CompletionRunItem(val id: String, val promptText: String, val outputText: String, val finishReason: LocalFinishReason?, val status: CompletionRunStatus, val promptTokens: Int?, val completionTokens: Int?, val createdAt: Long)`
  - `data class CompletionProgress(val text: String, val finished: Boolean)`
  - `fun observeCompletionRuns(): Flow<List<CompletionRunItem>>`
  - `suspend fun createCompletion(params: CompletionParams): AppResult<CompletionRunItem>`
  - `fun streamCompletion(params: CompletionParams): Flow<AppResult<CompletionProgress>>`
  - `ChatRequestValidator.validateCompletionParams(params): AppResult<Unit>` — menolak `echo=true` (`param=echo`, pesan menyebut echo tidak didukung server), prompt kosong/semua blank (`param=prompt`), sampling tidak valid (delegasikan `validateSampling`), jumlah baris array > 256 (`param=prompt`).
- Implementasi repository: promptLines 1 → `StringOrArray.Single`, >1 → `Multiple` (server join `\n`); `promptText` tersimpan = lines.joinToString("\n"). JSON via `clients.completions.create`; SSE via `clients.streams.completionStream` — teks diakumulasi, `finished=true` pada chunk ber-`finishReason`; tidak ada usage yang ditampilkan/dipakai dari stream (chunk tidak punya usage). Persist ke `completion_runs` hanya bila `saveHistory` (status COMPLETE/ERROR/CANCELLED sesuai akhir). `params_json` = JSON ringkas dari sampling+stream (encode manual via `OrkestraJson.encodeToString` dari map — atau DTO request-nya; pilih DTO request agar persis terkirim).

- [ ] **Step 1: Write the failing tests**

Unit (`PlaygroundValidatorTest`): echo=true → Failure param `echo`; semua baris blank → `prompt`; 257 baris → `prompt`; sampling temperature -1 → `temperature`; kombinasi valid lolos.
Instrumented (`PlaygroundRepositoryInstrumentedTest`): (a) JSON sukses → run COMPLETE teks+usage benar, tersimpan bila saveHistory=true; (b) saveHistory=false → `completion_runs` kosong; (c) SSE dua chunk teks → progress terakumulasi, `finished` pada chunk terakhir, run.stream tidak menghasilkan usage (promptTokens/completionTokens null pada item); (d) echo=true → Failure lokal, `server.requestCount == 0`.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :features:testDebugUnitTest --tests "*PlaygroundValidatorTest*"` lalu (AVD menyala) `./gradlew :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=id.instrumen.android.p6.PlaygroundRepositoryInstrumentedTest"`
Expected: FAIL (kompilasi / method belum ada).

- [ ] **Step 3: Implement** sesuai Interfaces. Instrumented setup: tirukan pola `GenerationCoordinatorInstrumentedTest.setUp` (Room in-memory, Keystore credential, profil menunjuk MockWebServer) — salin seperlunya ke file baru.

- [ ] **Step 4: Run tests to verify they pass**

Run kedua perintah Step 2.
Expected: PASS semua.

- [ ] **Step 5: Commit**

```bash
git add features app/src/main/kotlin/id/instrumen/android/data/AppPlaygroundRepository.kt app/src/androidTest/kotlin/id/instrumen/android/p6/PlaygroundRepositoryInstrumentedTest.kt
git commit -m "feat(playground): completions JSON/SSE + riwayat opt-in (7a data)"
```

### Task 4: Embeddings — repository, cosine, riwayat opt-in (7c data)

**Files:**
- Modify: `features/src/main/kotlin/id/instrumen/features/domain/Playgrounds.kt`
- Modify: `app/src/main/kotlin/id/instrumen/android/data/AppPlaygroundRepository.kt`
- Test: `features/src/test/kotlin/id/instrumen/features/CosineTest.kt` (baru)
- Test: `app/src/androidTest/kotlin/id/instrumen/android/p6/PlaygroundRepositoryInstrumentedTest.kt` (tambah kasus)

**Interfaces:**
- Produces (domain):
  - `fun cosineSimilarity(a: FloatArray, b: FloatArray): Double?` — null bila ukuran beda, salah satu vektor nol, atau ada NaN/tak hingga.
  - `data class EmbeddingVectorResult(val inputText: String, val vector: FloatArray, val dimensions: Int)` (override equals/hashCode berbasis konten agar tidak warning — atau hindari equals dengan data class biasa; ikuti pola `EmbeddingRecordEntity`).
  - `data class EmbeddingHistoryItem(val id: String, val inputText: String, val dimensions: Int, val norm: Double, val createdAt: Long)`
  - `suspend fun createEmbeddings(inputs: List<String>, format: EncodingFormat, dimensions: Int?, saveHistory: Boolean): AppResult<List<EmbeddingVectorResult>>`
  - `fun observeEmbeddingHistory(): Flow<List<EmbeddingHistoryItem>>`
  - `suspend fun embeddingVector(id: String): FloatArray?` (decode blob LE dari `embedding_records`)
  - `ChatRequestValidator.validateEmbeddingInputs(inputs): AppResult<Unit>` — 1..64 item, tidak ada item blank (`param=input`).
- Implementasi repository: bila profil aktif `embedBaseUrl` blank → Failure VALIDATION `param=embed_base_url` "Profil aktif tidak memiliki URL embedding" **sebelum** request apa pun. Model = `defaultEmbedModel ?: "pinned-embed"`, baseUrl = `embedBaseUrl`. Decode tiap item via `EmbeddingVectors.decode`; validasi semua dimensi sama dalam satu respons; bila `dimensions` diminta dan respons beda → Failure dari mapping server apa adanya (server sendiri yang 400 — klien tidak memotong). Simpan blob LE float32 per input bila `saveHistory`.

- [ ] **Step 1: Write the failing tests**

Unit (`CosineTest`): identik → 1.0 (±1e-6); ortogonal → 0.0; berlawanan → −1.0; vektor nol → null; beda dimensi → null; mengandung NaN → null.
Instrumented (tambah ke `PlaygroundRepositoryInstrumentedTest`; seed profil kedua `prof-embed` dengan `embedBaseUrl` = server URL dan aktifkan via SettingsDataStore): (a) format float → vektor benar; (b) format base64 untuk vektor sama → cosine dengan hasil float = 1.0 (byte-level setara); (c) `dimensions` tidak cocok → server 400 diminta → Failure `param=dimensions`; (d) profil tanpa `embedBaseUrl` → Failure lokal `embed_base_url`, `requestCount` tidak bertambah; (e) saveHistory=true → satu baris per input dengan blob yang ter-decode kembali identik; saveHistory=false → kosong.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :features:testDebugUnitTest --tests "*CosineTest*"` dan instrumented class yang sama seperti Task 3.
Expected: FAIL.

- [ ] **Step 3: Implement** sesuai Interfaces.

- [ ] **Step 4: Run tests to verify they pass**

Run kedua perintah Step 2.
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add features app/src/main app/src/androidTest/kotlin/id/instrumen/android/p6/PlaygroundRepositoryInstrumentedTest.kt
git commit -m "feat(playground): embeddings float/base64 + cosine lokal (7c data)"
```

### Task 5: Responses — lifecycle create/stream/cancel/sync (7b data)

**Files:**
- Modify: `features/src/main/kotlin/id/instrumen/features/domain/Playgrounds.kt`
- Modify: `app/src/main/kotlin/id/instrumen/android/data/AppPlaygroundRepository.kt`
- Test: `app/src/androidTest/kotlin/id/instrumen/android/p6/PlaygroundRepositoryInstrumentedTest.kt` (tambah kasus; kelas yang sama)

**Interfaces:**
- Produces (domain):
  - `data class ResponseRecordItem(val id: String, val status: ResponseRecordStatus, val inputText: String, val outputText: String, val modelId: String?, val promptTokens: Int?, val completionTokens: Int?, val totalTokens: Int?, val storedOnServer: Boolean, val expiresAt: Long?, val lastSyncedAt: Long?, val isLocallyExpired: Boolean)`
  - `data class ResponseProgress(val serverId: String?, val text: String, val status: ResponseRecordStatus?)`
  - `fun observeResponses(): Flow<List<ResponseRecordItem>>`
  - `suspend fun createResponse(input: String, store: Boolean, maxOutputTokens: Int?, temperature: Float?): AppResult<ResponseRecordItem>` (JSON, `stream=false`)
  - `fun streamResponse(input: String, store: Boolean, maxOutputTokens: Int?, temperature: Float?, onRecordId: (String) -> Unit): Flow<AppResult<ResponseProgress>>`
  - `suspend fun cancelResponse(serverId: String): AppResult<Unit>` — POST cancel; 404 → tandai `EXPIRED` + Success; error lain → Failure (status lokal tidak diubah).
  - `suspend fun syncResponse(serverId: String): AppResult<ResponseRecordItem>` — GET; 404 → upsert `EXPIRED` + Success(item EXPIRED); sukses → upsert hasil GET (status dari wire; usage dinormalisasi M1).
- Implementasi repository:
  - Mapping status wire: `in_progress→IN_PROGRESS`, `completed→COMPLETED`, `cancelled→CANCELLED`, `failed→FAILED`, lain → FAILED.
  - Normalisasi usage (M1): bila status FAILED/CANCELLED dan usage (0,0,0) → simpan null.
  - JSON: upsert record dari `ResponseDto` (`expiresAt = createdAt + 3600` bila createdAt ada; `storedOnServer = store`).
  - SSE: kumpulkan `ResponseStreamEvent`; pada event pertama ber-id → upsert record `IN_PROGRESS` + panggil `onRecordId`; delta → akumulasi teks, throttle upsert 200 ms; `response.completed/cancelled` → finalisasi; `event: error`/EOF `incomplete_stream` dari stream client → record FAILED + error_message (jangan pernah COMPLETE). Bila stream berakhir tanpa id dan tanpa teks → tidak ada record; emit Failure.
  - `isLocallyExpired` dihitung saat mapping item: `expiresAt != null && clock.nowSeconds() > expiresAt && status == IN_PROGRESS` — item tetap ditampilkan dengan status efektif EXPIRED di UI (status tersimpan tidak diubah; efektif hanya untuk tampilan label). *(Catatan builder: bila ini terbukti membingungkan, persistenkan EXPIRED lokal saat observe bila lewat TTL — satu tempat di repository.)*
  - Input kosong setelah trim → Failure `param=input` lokal sebelum request.

- [ ] **Step 1: Write the failing tests** (instrumented, MockWebServer)

(a) JSON create → record COMPLETED, outputText benar, usage terisi, `storedOnServer=true`.
(b) SSE delta→completed → record COMPLETED teks tergabung, `onRecordId` terpanggil dengan id server.
(c) Stop/ cancel: mulai stream yang menggantung (throttle), tunggu `onRecordId`, panggil `cancelResponse(id)` lalu batalkan koleksi → server menerima `POST /v1/responses/{id}/cancel` (assert dari recorded requests: path cancel ada) — inilah bukti Review Focus pertama.
(d) SSE error event + EOF tanpa `[DONE]` → record FAILED, bukan COMPLETED; flow menghasilkan Failure.
(e) `syncResponse` pada id yang GET-nya 404 → item EXPIRED tersimpan; panggilan sync kedua untuk item yang sudah EXPIRED lokal (lewat TTL via clock yang dimajukan) tidak menembak server (`requestCount` tidak bertambah) — repository menolak sync untuk record EXPIRED/`storedOnServer=false` dengan Failure `param=stored` sebelum request.
(f) `store=false` JSON selesai → `storedOnServer=false`; `syncResponse`/`cancelResponse` sesudahnya ditolak lokal tanpa request.
(g) usage (0,0,0) pada respons failed → item promptTokens/completionTokens/totalTokens null.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=id.instrumen.android.p6.PlaygroundRepositoryInstrumentedTest"`
Expected: FAIL (method belum ada).

- [ ] **Step 3: Implement** sesuai Interfaces + catatan mapping di atas.

- [ ] **Step 4: Run tests to verify they pass**

Run: perintah Step 2.
Expected: PASS semua kasus 7a/7b/7c dalam kelas yang sama.

- [ ] **Step 5: Commit**

```bash
git add features app/src/main app/src/androidTest/kotlin/id/instrumen/android/p6/PlaygroundRepositoryInstrumentedTest.kt
git commit -m "feat(playground): responses lifecycle create/stream/cancel/sync (7b data)"
```

### Task 6: PlaygroundViewModel (semua segmen)

**Files:**
- Create: `features/src/main/kotlin/id/instrumen/features/presentation/PlaygroundViewModel.kt`
- Modify: `app/src/main/kotlin/id/instrumen/android/di/AppModule.kt`
- Test: `features/src/test/kotlin/id/instrumen/features/PlaygroundViewModelTest.kt` (baru, pola fake mengikuti `ChatViewModelTest`)

**Interfaces:**
- Consumes: Task 1–5 (`PlaygroundRepository`, `MetricParser` tidak langsung).
- Produces:
  - `enum class PlaygroundSegment { COMPLETIONS, RESPONSES, EMBEDDINGS }`
  - `PlaygroundUiState(segment, completions: CompletionsSegState, responses: ResponsesSegState, embeddings: EmbeddingsSegState, embedAvailable: Boolean)` — sub-state per segmen menampung input teks, sampling ringkas (temperatureText/maxTokensText/stopText/stream), output berjalan, loading, error, dan pilihan riwayat.
  - `PlaygroundUiAction`: `SelectSegment`, `CompletionInputChanged`, `CompletionRun`, `CompletionStop`, `ToggleCompletionHistory`, `ResponsesInputChanged`, `ResponsesRun`, `ResponsesStop`, `ResponsesSync(id)`, `ResponsesCancel(id)`, `ToggleResponseStore`, `EmbeddingsInputChanged`, `EmbeddingsRun`, `PickCosineVector(slot, id)`, `ToggleSaveEmbeddingHistory` — nama sampling ringkas disamakan dengan pola field SamplingPanel yang ada.
  - `embedAvailable` diturunkan dari profil aktif (`embedBaseUrl` non-blank) via `ProfileStore.observeProfiles()` + `observeActiveProfileId()` yang sudah ada.
  - `ResponsesStop`: bila `serverId` terakhir diketahui DAN record `storedOnServer` → `repository.cancelResponse(serverId)` **sebelum** membatalkan job koleksi; bila id belum diketahui → langsung batalkan job.
  - `ResponsesRun` mengabaikan run baru bila segmen lain sedang berjalan (satu job aktif per ViewModel).

- [ ] **Step 1: Write the failing tests**

Fake `PlaygroundRepository` in-memory. Kasus: (a) `embedAvailable=false` saat profil aktif tanpa embedBaseUrl, berubah true setelah profil aktif berganti; (b) `CompletionRun` dengan stream → teks terakumulasi di state, selesai tanpa error; (c) `ResponsesStop` setelah id diketahui → fake mencatat urutan `cancel` sebelum pembatalan koleksi (log urutan panggilan fake); (d) `ResponsesStop` sebelum id diketahui → cancel endpoint TIDAK dipanggil; (e) `EmbeddingsRun` → hasil tampil dan cosine dua vektor terpilih terhitung (null untuk vektor nol tidak crash).

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :features:testDebugUnitTest --tests "*PlaygroundViewModelTest*"`
Expected: FAIL (kompilasi).

- [ ] **Step 3: Implement** sesuai Interfaces; binding Koin `viewModel { PlaygroundViewModel(get(), get()) }` (ProfileStore + PlaygroundRepository).

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :features:testDebugUnitTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add features app/src/main/kotlin/id/instrumen/android/di/AppModule.kt
git commit -m "feat(vm): PlaygroundViewModel semua segmen P6"
```

### Task 7: PlaygroundScreen + navigasi + UI test

**Files:**
- Create: `features/src/main/kotlin/id/instrumen/features/presentation/PlaygroundScreen.kt`
- Modify: `app/src/main/kotlin/id/instrumen/android/MainActivity.kt` (destinasi `playground`)
- Test: `app/src/androidTest/kotlin/id/instrumen/android/p6/PlaygroundComposeUiTest.kt` (baru, pola `runWith` AVD-only mengikuti `ChatComposeUiTest`)

**Interfaces:**
- Consumes: Task 6 (`PlaygroundViewModel`, `PlaygroundUiState`, actions).
- Produces: layar Playground dengan chip segmen (Embeddings hanya bila `embedAvailable`), form + hasil per segmen sesuai spec (riwayat opt-in, penjelasan store/TTL Responses, cosine picker), route `playground` terdaftar di NavHost dengan label "Playground".

- [ ] **Step 1: Implement layar** sesuai spec seksi Presentation. Teks penjelasan Responses wajib memuat: record server TTL 1 jam, hilang bila server restart, `store=false` menghapus record setelah selesai. Embeddings: dimensi + norm + 5 nilai pertama per hasil.

- [ ] **Step 2: Write the failing tests** (`PlaygroundComposeUiTest`, AVD; di-ignore terprogram di apksim dengan pola yang sama seperti ChatComposeUiTest)

(a) Buka Playground → segmen Completions terlihat, Embeddings tidak terlihat (profil seed tanpa embedBaseUrl); (b) kirim completion SSE dari MockWebServer → teks hasil tampil; (c) Responses: kirim → delta tampil → Stop → status record CANCELLED/FAILED tampil dan request cancel tercatat server; (d) Diagnostics tidak muncul di mana pun pada run ini (bukti UI ada di Settings bila toggle on — cukup buktikan segmen/label metrics tidak ada di layar default). Seed profil+key mengikuti helper ChatComposeUiTest (profil chat; untuk kasus embeddings tidak wajib di UI test ini karena segmennya memang tersembunyi).

- [ ] **Step 3: Run UI tests**

Run: `./gradlew :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=id.instrumen.android.p6.PlaygroundComposeUiTest"`
Expected: PASS di AVD API 33.

- [ ] **Step 4: Commit**

```bash
git add features app/src/main/kotlin/id/instrumen/android/MainActivity.kt app/src/androidTest/kotlin/id/instrumen/android/p6/PlaygroundComposeUiTest.kt
git commit -m "feat(ui): PlaygroundScreen bersegmen + navigasi + UI test P6"
```

### Task 8: Gerbang penuh + ROADMAP

**Files:**
- Modify: `ROADMAP.md` (centang Fase 7 sub-per-sub dengan bukti, pola fase sebelumnya)

- [ ] **Step 1: Full local gate**

Run: `scripts/verify.ps1 -SkipInstrumented` lalu `./gradlew :app:connectedDebugAndroidTest` (suite penuh di AVD)
Expected: semua hijau (assemble debug+release, unit test, lint, detekt, ktlint, instrumented).

- [ ] **Step 2: Push + PR**

Branch `feat/fase7-p6-playgrounds` (bertumpuk di atas PR #11 Fase 6 — setelah #11 merge, diff PR ini otomatis menyusut ke commit Fase 7 saja); tunggu CI hijau; merge hanya setelah required check hijau.

- [ ] **Step 3: Update ROADMAP**

Centang gate 7a–7d dengan bukti (commit, hasil CI), perbarui header status (Fase 7 selesai bila PR merge; langkah berikutnya Fase 8/P7), dan §9.

- [ ] **Step 4: Commit**

```bash
git add ROADMAP.md
git commit -m "docs: Fase 7 (P6) selesai — playgrounds & diagnostics"
```

---

## Self-review

- **Spec coverage:** D-P6-1 navigasi → Task 7; D-P6-2 urutan → urutan task 1–5; D-P6-3 VM-scoped + cancel-order → Task 5/6; D-P6-4 repository tunggal → Task 1; D-P6-5 opt-in (toggle yang sudah ada di DataStore dipakai apa adanya, koreksi dari spec yang menyebut menambahkannya) → Task 3/4; D-P6-6 cosine → Task 4; D-P6-7 metrics manual → Task 1/2; D-P6-8 status/EXPIRED/M1 → Task 5. Gerbang roadmap: JSON/SSE+echo+tanpa-usage (T3), float≡base64+cosine+menu nonaktif (T4/T7), lifecycle+cancel endpoint+404 EXPIRED+EOF+store=false (T5), parse metrics + tak tampil default (T1/T2/T7).
- **Step scan:** tiap step satu tindakan terperiksa; bodies tidak ditulis ulang di plan selain nilai kontrak yang dikunci (status mapping, urutan cancel, ambang 3600/500/64).
- **Type consistency:** `PlaygroundRepository` bertumbuh per task dengan nama konsisten (`createCompletion`, `streamCompletion`, `createEmbeddings`, `streamResponse`, `cancelResponse`, `syncResponse`, `fetchMetrics`); item/item-state dipakai persis di Task 6/7.
- **Review Focus:** keenam baris terpetakan — cancel sebelum tutup SSE (T5c+T6c), EOF→FAILED (T5d), sync dilarang untuk EXPIRED/store=false (T5e/f), cosine null (T4 unit), segmen embeddings tersembunyi (T4d+T7a), riwayat hanya bila opt-in (T3b/T4e).
- **Proportion:** plan ini sebanding spec (spec adalah empat sub-desain pendek); tidak ada transkrip kode.
