# Fase 6 (P5): Structured Output & Tool Calling — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Chat memperoleh mode output Text/JSON Object/JSON Schema strict per percakapan dan tool calling streaming (definisi tool ≤16, `tool_choice`, kartu tool call, kirim hasil sebagai pesan `role=tool`) — tervalidasi lokal sebelum request dan terbukti lewat gerbang Fase 6 di `ROADMAP.md`.

**Architecture:** Fondasi yang sudah ada dipakai apa adanya: DTO+serializer di `core:network`, kolom `conversations.response_format_json/tool_choice/use_tools`, tabel `tool_definitions`/`tool_calls` + DAO, `StrictJsonSchemaValidator` di `core:network`, dan akumulasi delta tool di `GenerationCoordinator`. Fase ini menambah: tipe domain murni di `features/domain`, wiring repository (`app/data`) yang menjalankan validator JSON, pengisian field request + persistensi tool streaming + `submitToolResult` di coordinator, dan panel Output/Tools + kartu tool call di `ChatScreen`.

**Tech Stack:** Kotlin 1.9.20, Jetpack Compose + Material 3, Room 2.5.2, Koin, kotlinx.serialization, MockWebServer (instrumented, apksim/AVD).

**Spec:** `docs/superpowers/specs/2026-12-31-fase6-structured-output-tools-design.md`

## Global Constraints

- Kontrak `docs/01` §6.5: strict = root tanpa `anyOf`/`oneOf`; setiap objek (`type:"object"` atau punya `properties`) wajib `additionalProperties:false` dan semua properti di `required`; maks 5.000 node, 5.000 properti, kedalaman 10, `enum` ≤1.000.
- Batas byte lokal: schema `response_format` ≤64 KiB (65.536 byte; kebijakan klien lebih ketat), `parameters` tool ≤65.536 byte (batas server). Tools enabled ≤16.
- Tool calling hanya streaming dengan `tool_choice` `required`/`function:<name>`; `auto`/`none` tidak memancarkan `tool_calls`; respons non-streaming tidak punya field itu. Mode tool **memaksa** `stream=true` (D-P5-1).
- Request lanjutan tidak pernah memuat field `tool_calls`/`name` pada pesan assistant apa pun; hasil tool dikirim sebagai `{"role":"tool","content":...,"tool_call_id":"call_..."}`.
- Tanpa auto-retry POST generasi; tanpa eksekusi tool otomatis — kirim hasil hanya atas tindakan eksplisit pengguna, dan hanya untuk tool call `RECEIVED`/`APPROVED`.
- Tanpa perubahan skema Room (tidak ada migrasi), tanpa dependensi baru, tanpa perubahan server, tanpa library Markdown (D3); modul tetap `:features` (pecah di P7 per D6).
- Argumen tool call divalidasi JSON di akhir stream: valid → `RECEIVED`, invalid/kosong/`event: error` → `INVALID` (dan pesan assistant tetap `ERROR` bila stream error).
- SDK dikunci 33, JDK 17 (D11/D2); gerbang tiap task = test terkait hijau, gerbang akhir fase = `scripts/verify.ps1` penuh + CI Linux hijau.

## Review Focus

- **CRITICAL**: Request lanjutan setelah tool call memuat `tool_calls` pada pesan assistant → server `400`. Diuji Task 5 (body-capture) — ini kegagalan paling mungkin dan paling senyap.
- **CRITICAL**: `submitToolResult` tertekan dua kali / setelah gagal jaringan setelah pesan tool tersimpan → pesan tool ganda atau generasi dobel. Diuji Task 5: panggilan kedua untuk tool call `EXECUTED` ditolak lokal, nol request tambahan.
- **HIGH**: Schema valid menurut validator lama tetapi ditolak server karena celah `type:"object"` tanpa `properties` (validator saat ini `return` lebih awal). Diperbaiki + diuji Task 1.
- **HIGH**: `tool_choice=required`/function dengan `stream=false` tersimpan dari panel mematikan tool mode diam-diam. Task 6: panel menonaktifkan toggle stream; Task 4: coordinator memaksa stream.
- **HIGH**: Argumen tool terpecah di tengah karakter multibyte (≤16 byte/frame) tergabung rusak → `INVALID` palsu. Task 5 memakai fixture multibyte yang sudah ada.
- **MEDIUM**: Definisi tool dihapus/dinonaktifkan saat percakapan masih mereferensikannya via `function:<name>` → request berikutnya ditolak lokal (bukan 400 server). Task 2 + Task 4.

---

### Task 1: Perbaiki celah `StrictJsonSchemaValidator` + perluas testnya

**Files:**
- Modify: `core/network/src/main/kotlin/id/instrumen/core/network/StrictJsonSchemaValidator.kt`
- Test: `core/network/src/test/kotlin/id/instrumen/core/network/StrictJsonSchemaValidatorTest.kt` (buat bila belum ada; bila sudah ada, perluas)

**Interfaces:**
- Consumes: `StrictJsonSchemaValidator.validate(schema: JsonElement): List<String>` (signatur tidak berubah).
- Produces: validator yang juga memeriksa objek `type:"object"` tanpa `properties`.

- [ ] **Step 1: Write the failing test**

Tambahkan kasus: `{"type":"object","additionalProperties":true}` (tanpa `properties`) → pelanggaran memuat pesan `additionalProperties`; `{"type":"object","properties":{"x":{"type":"string"}},"required":["x"],"additionalProperties":false}` → tidak ada pelanggaran; root `{"anyOf":[...]}` → pelanggaran root; properti hilang dari `required` → pelanggaran menyebut nama properti; enum 1001 nilai → pelanggaran; kedalaman 11 → pelanggaran. (Kasus yang sudah ada di file test dipertahankan.)

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :core:network:testDebugUnitTest --tests "*StrictJsonSchemaValidatorTest*"`
Expected: FAIL pada kasus `type:"object"` tanpa `properties` (validator saat ini keluar lebih awal di `checkObjectSchema`).

- [ ] **Step 3: Implement the fix in `StrictJsonSchemaValidator.kt`**

Di `checkObjectSchema`: tentukan `isObjectSchema` dari `type == "object"` **atau** adanya `properties`, sebelum early-return; hitung properti hanya bila `properties` ada; selalu jalankan `checkAdditionalProperties` untuk skema objek. Jangan ubah pesan pelanggaran yang sudah ada (test lama bergantung padanya) selain menambah kasus baru.

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :core:network:testDebugUnitTest`
Expected: PASS semua.

- [ ] **Step 5: Commit**

```bash
git add core/network/src/main/kotlin/id/instrumen/core/network/StrictJsonSchemaValidator.kt core/network/src/test/kotlin/id/instrumen/core/network/StrictJsonSchemaValidatorTest.kt
git commit -m "fix(network): validator strict periksa objek type:object tanpa properties"
```

### Task 2: Tipe domain murni + validasi struktural output/tools

**Files:**
- Create: `features/src/main/kotlin/id/instrumen/features/domain/StructuredOutput.kt`
- Modify: `features/src/main/kotlin/id/instrumen/features/domain/Chat.kt` (`ChatRequestValidator`, `ToolCallItem`, `ConversationItem`)
- Test: `features/src/test/kotlin/id/instrumen/features/ChatValidatorTest.kt` (perluas)

**Interfaces:**
- Produces:
  - `sealed interface OutputMode { data object Text; data object JsonObject; data class JsonSchema(val name: String, val schemaJson: String) }`
  - `OutputMode.toResponseFormatJson(): String?` — Text→null; JsonObject→`{"type":"json_object"}`; JsonSchema→`{"type":"json_schema","json_schema":{"name":<name ter-escape>,"strict":true,"schema":<schemaJson apa adanya>}}`. Escape nama dengan fungsi kecil lokal (kutip, backslash, newline) — tanpa dependensi serializer.
  - `fun outputModeFromResponseFormatJson(json: String?): OutputMode` — kebalikan best-effort untuk membaca balik dari Room: null/blank→Text; mengandung `"json_object"`→JsonObject; selain itu→Text (nilai rusak diperlakukan Text; coordinator tetap memvalidasi ulang, Task 4). Komentar kode menyebut keterbatasan ini.
  - `sealed interface ToolChoiceMode { data object Auto; data object None; data object Required; data class Function(val name: String) }` + `val ToolChoiceMode.isToolMode: Boolean` (Required/Function) + `fun ToolChoiceMode.toColumn(): String` (`auto`/`none`/`required`/`function:<name>`) + `fun toolChoiceFromColumn(String?): ToolChoiceMode?`.
  - `data class ToolDefinitionItem(val id: String, val name: String, val description: String = "", val parametersJson: String, val strict: Boolean? = null, val enabled: Boolean = false)`
  - `ToolCallItem` diperluas **di akhir** dengan default: `resultJson: String? = null, errorMessage: String? = null` (konstruksi posisional lama tetap kompil).
  - `ConversationItem` diperluas **di akhir** dengan default: `outputMode: OutputMode = OutputMode.Text, toolChoice: ToolChoiceMode? = null, useTools: Boolean = false`.
  - `ChatRequestValidator.validateOutputConfig(outputMode: OutputMode, toolChoice: ToolChoiceMode?, enabledTools: List<ToolDefinitionItem>): AppResult<Unit>`:
    - JsonSchema: nama blank → invalid `param=response_format`; byte UTF-8 `schemaJson` > 65.536 → invalid `response_format`.
    - `enabledTools.size > 16` → invalid `param=tools`.
    - `toolChoice` Function dengan nama tak ada di `enabledTools` → invalid `param=tool_choice`.
    - `toolChoice.isToolMode && enabledTools.isEmpty()` → invalid `param=tool_choice` ("tool_choice mode tool membutuhkan minimal satu tool enabled").
    - Semua pesan Bahasa Indonesia, pola `invalid(...)` yang sudah ada di file yang sama.

- [ ] **Step 1: Write the failing tests** di `ChatValidatorTest.kt`

Kasus: schema 65.537 byte ditolak; nama schema blank ditolak; 17 tool enabled ditolak; `Function("x")` tanpa tool `x` ditolak; `Required` tanpa tool ditolak; kombinasi valid lolos; `JsonSchema(...).toResponseFormatJson()` menghasilkan string yang memuat `"strict":true` dan teks schema apa adanya; round-trip `toColumn`/`toolChoiceFromColumn` untuk keempat mode.

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :features:testDebugUnitTest --tests "*ChatValidatorTest*"`
Expected: FAIL (kompilasi — simbol belum ada).

- [ ] **Step 3: Implement** types + `validateOutputConfig` sesuai Interfaces di atas. Normalisasi nama tool: trim; perbandingan nama persis (case-sensitive) mengikuti server.

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :features:testDebugUnitTest --tests "*ChatValidatorTest*"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add features/src/main/kotlin/id/instrumen/features/domain/StructuredOutput.kt features/src/main/kotlin/id/instrumen/features/domain/Chat.kt features/src/test/kotlin/id/instrumen/features/ChatValidatorTest.kt
git commit -m "feat(features): tipe domain OutputMode/ToolChoiceMode + validasi output config"
```

### Task 3: Repository — konfigurasi output + CRUD definisi tool

**Files:**
- Modify: `core/database/src/main/kotlin/id/instrumen/core/database/dao/ChatDaos.kt` (tambah query, tanpa ubah skema)
- Modify: `features/src/main/kotlin/id/instrumen/features/domain/Chat.kt` (`ChatRepository`)
- Modify: `app/src/main/kotlin/id/instrumen/android/data/AppChatRepository.kt`
- Test: `features/src/test/kotlin/id/instrumen/features/ChatViewModelTest.kt` (perbarui fake agar kompil + tetap hijau)

**Interfaces:**
- Consumes: Task 2 (`OutputMode`, `ToolChoiceMode`, `ToolDefinitionItem`, `ChatRequestValidator.validateOutputConfig`); `StrictJsonSchemaValidator` dari `core:network` (app sudah bergantung ke sana).
- Produces (di `ChatRepository`):
  - `suspend fun updateOutputConfig(id: String, outputMode: OutputMode, toolChoice: ToolChoiceMode?, useTools: Boolean): AppResult<Unit>` — validasi: `validateOutputConfig` terhadap definisi enabled saat ini + (JsonSchema) parse `schemaJson` via `OrkestraJson.parseToJsonElement` (gagal parse → invalid `response_format`) + `StrictJsonSchemaValidator.validate(...)` (pelanggaran → invalid `response_format`, pesan = pelanggaran pertama). Sukses → upsert percakapan dengan `responseFormatJson = outputMode.toResponseFormatJson()`, `toolChoice = toolChoice?.toColumn()`, `useTools`.
  - `fun observeToolDefinitions(): Flow<List<ToolDefinitionItem>>`
  - `suspend fun upsertToolDefinition(definition: ToolDefinitionItem): AppResult<Unit>` — validasi: nama blank → invalid `param=tools`; byte `parametersJson` > 65.536 → invalid `tools`; parse gagal → invalid `tools`; `StrictJsonSchemaValidator` pada parameters → invalid `tools`; nama duplikat (definisi lain dengan nama sama) → invalid `tools` "nama tool sudah ada". Id kosong → UUID baru (repository yang membuat), `createdAt/updatedAt` dari `Clock`.
  - `suspend fun deleteToolDefinition(id: String): AppResult<Unit>`
  - `suspend fun setToolEnabled(id: String, enabled: Boolean): AppResult<Unit>` — mengaktifkan saat sudah 16 enabled → invalid `param=tools` "maksimal 16 tool enabled"; tidak ditemukan → `notFound()` yang sudah ada.
- DAO baru: `ToolDefinitionDao.getEnabled(): List<ToolDefinitionEntity>`, `ToolDefinitionDao.getById(id: String): ToolDefinitionEntity?`, `ToolCallDao.getById(id: String): ToolCallEntity?`. (Query saja — skema ekspor tidak berubah.)
- `AppChatRepository` konstruktor mendapat `toolDefinitionDao: ToolDefinitionDao`; pemetaan `toItem()` percakapan mengisi `outputMode/toolChoice/useTools` dari kolom; pemetaan `ToolCallItem` mengisi `resultJson/errorMessage`.
- `GenerationController` mendapat: `suspend fun submitToolResult(conversationId: String, profileId: String, toolCallId: String, resultJson: String): AppResult<Unit>` (implementasi di Task 4/5 — Task ini cukup deklarasi + fake di test diperbarui; implementasi coordinator menyusul sebelum Task 5 selesai. **Urutan**: deklarasikan di Task 3, implementasikan di Task 4 bersamaan wiring coordinator, agar tidak ada commit tak terkompil.)

- [ ] **Step 1: Update fakes + write repository-facing failing tests**

Perbarui `FakeChatRepository`/`FakeController` di `ChatViewModelTest.kt` dengan implementasi stub untuk method baru (mengembalikan `AppResult.Success(Unit)` / `emptyFlow()`), lalu jalankan test lama.

Run: `./gradlew :features:testDebugUnitTest`
Expected: PASS (test lama tetap hijau dengan fake baru).

- [ ] **Step 2: Implement DAO queries + `ChatRepository` + `AppChatRepository`**

Sesuai Interfaces. `ConversationEntity.toItem()`: `outputMode = outputModeFromResponseFormatJson(responseFormatJson)`, `toolChoice = toolChoiceFromColumn(toolChoice)`, `useTools = useTools`.

- [ ] **Step 3: Wire DI**

Cari konstruksi `AppChatRepository(...)` di modul Koin app dan tambahkan argumen `toolDefinitionDao = get()` (pola binding yang sama dengan DAO lain di file itu).

Run: `./gradlew :app:assembleDebug`
Expected: sukses kompilasi app.

- [ ] **Step 4: Run affected tests**

Run: `./gradlew :features:testDebugUnitTest :core:database:testDebugUnitTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add core/database features app/src/main/kotlin/id/instrumen/android
git commit -m "feat(data): repository konfigurasi output & CRUD definisi tool"
```

### Task 4: Coordinator — wiring request, paksa stream, persistensi tool streaming, `submitToolResult`

**Files:**
- Modify: `app/src/main/kotlin/id/instrumen/android/data/GenerationCoordinator.kt`
- Test: tidak ada test baru di task ini (dibuktikan Task 5); task ini selesai bila gerbang kompilasi + test instrumented lama tetap hijau.

**Interfaces:**
- Consumes: Task 2 (`validateOutputConfig`, `toolChoiceFromColumn`, `OutputMode` tidak langsung — coordinator bekerja dari kolom Room), Task 3 (`ToolCallDao.getById`, `ToolDefinitionDao.getEnabled`, deklarasi `submitToolResult`).
- Produces: perilaku coordinator berikut; tidak ada perubahan signatur publik selain `submitToolResult` dari Task 3.

- [ ] **Step 1: `buildChatRequest` mengisi field baru**

Parameter tambahan: `enabledTools: List<ToolDefinitionEntity>`. Isi:
  - `responseFormat`: parse `conversation.responseFormatJson` via `OrkestraJson.decodeFromString<ResponseFormatDto>` (gagal parse → null + sudah ditolak lebih awal di validasi, lihat Step 2).
  - `tools`: bila `conversation.useTools && enabledTools.isNotEmpty()` → `enabledTools.map { ToolDto(function = FunctionToolDto(name, description.takeIf{it.isNotBlank()}, parametersJson = it.parametersJson, strict = it.strict)) }` else null.
  - `toolChoice`: `toolChoiceFromColumn(conversation.toolChoice)` → `Auto/None/Required`→`ToolChoiceDto.Keyword(...)`; `Function(name)`→`ToolChoiceDto.Function(name)`; null→null. Hanya dikirim bila `tools != null` (server menolak tool_choice tool-mode tanpa tools; `auto`/`none` tanpa tools juga tidak berguna).
  - `stream = conversation.stream || toolChoiceMode.isToolMode`.

- [ ] **Step 2: Validasi output di `validateAndBuild`**

Sebelum `buildChatRequest`: muat `enabledTools`, bangun `OutputMode` dari kolom, panggil `ChatRequestValidator.validateOutputConfig(...)` dengan daftar enabled sebagai `ToolDefinitionItem`; kegagalan → kembalikan Failure (nol request). Juga parse `responseFormatJson` dan jalankan `StrictJsonSchemaValidator` untuk JsonSchema (defense in depth, D-P5-4 di spec): pelanggaran → invalid `param=response_format`.

- [ ] **Step 3: Persistensi tool call selama stream (D-P5-3)**

Di blok throttle yang sama dengan `appendContent` pada `runStreaming`: upsert setiap `accumulator.tools` sebagai `ToolCallEntity(..., status = STREAMING, argumentsValid = false, toolDefinitionId = enabledTools.firstOrNull{name==tool.name}?.id)`. `persistTools` finalisasi tetap seperti sekarang (validasi JSON → `RECEIVED`/`INVALID`), ditambah pengisian `toolDefinitionId` yang sama.

- [ ] **Step 4: `finalizeCancelled` mempertahankan tool terpersist**

Ganti `tools = emptyMap()` dengan snapshot accumulator — coordinator harus menyimpan `StreamAccumulator` terakhir per generasi (properti sesi di job) atau membaca baris `tool_calls` yang sudah terpersist untuk pesan itu. Cara yang dipilih implementer harus membuat tool call yang sudah diterima sebelum Stop tetap tampil dan tervalidasi. `persistTools` di finalisasi cancel menjalankan validasi yang sama.

- [ ] **Step 5: `submitToolResult` (D-P5-6)**

```kotlin
override suspend fun submitToolResult(
    conversationId: String, profileId: String, toolCallId: String, resultJson: String
): AppResult<Unit>
```
Langkah: (a) parse `resultJson` — gagal → invalid `param=tool_result`, nol simpan; (b) dalam `withTransaction`: muat `toolCallDao.getById(toolCallId)`; tidak ada / pesan induk bukan milik `conversationId` → `NOT_FOUND`; status bukan `RECEIVED`/`APPROVED` → invalid `param=tool_result` "tool call belum dapat dikirim" (ini yang menolak pengiriman dobel); (c) insert `MessageEntity(role = TOOL, content = resultJson, toolCallId = toolCallId, status = COMPLETE, sequence = nextSequence)`; (d) `toolCallDao.setResult(toolCallId, resultJson, EXECUTED, now)`; (e) jalankan generasi lanjutan: `prepare` yang sama seperti `send` tetapi **tanpa** menambah pesan user — refaktor `startGeneration(prepared, opener: MessageEntity?)` di mana `send` membuat pesan user dan `submitToolResult` meneruskan null. Bila (e) gagal validasi (mis. prompt terlalu panjang) → Failure dikembalikan, tetapi pesan tool **tetap tersimpan** dan tombol kirim di UI disembunyikan karena status sudah `EXECUTED` (tidak ada cara mengirim ulang — disengaja, lihat spec D-P5-6).

- [ ] **Step 6: Verify compile + old tests**

Run: `./gradlew :app:assembleDebug :features:testDebugUnitTest`
Expected: sukses. (Instrumented lama dibuktikan di Task 5.)

- [ ] **Step 7: Commit**

```bash
git add app/src/main/kotlin/id/instrumen/android/data/GenerationCoordinator.kt
git commit -m "feat(coordinator): wiring response_format/tools, paksa stream tool-mode, submitToolResult"
```

### Task 5: Instrumented coordinator tests — tool stream, INVALID, body-capture lanjutan

**Files:**
- Modify: `app/src/androidTest/kotlin/id/instrumen/android/p4/GenerationCoordinatorInstrumentedTest.kt`
- Test resources: pakai fixture yang sudah ada `core/network/src/test/resources/contract/chat/stream_tool_calls.sse`; bila pola fixture test app menyalin dari sana, ikuti pola file existing. Tambahkan fixture `stream_tool_calls_multibyte.sse` terpecah ≤16 byte di tengah karakter CJK/emoji bila belum ada di set fixture app.

**Interfaces:**
- Consumes: Task 4 coordinator (`submitToolResult`, persistensi streaming, final), `ToolCallDao.observeByMessage`.
- Produces: bukti gerbang Fase 6 untuk coordinator.

- [ ] **Step 1: Write failing tests**

Test baru pada kelas instrumented yang ada (pola setup MockWebServer + Room in-memory mengikuti test existing di file yang sama):
  1. `toolStreamArgsAssembledAndReceived` — enqueue `stream_tool_calls.sse`; setelah DONE: satu baris `tool_calls`, `toolName="get_weather"`, `argumentsJson` tergabung sama dengan `{"city":"Jakarta"}`, `argumentsValid=true`, `status=RECEIVED`; pesan `finishReason=TOOL_CALLS`.
  2. `toolStreamMultibyteArgsAssembled` — fixture multibyte terpecah → argumen tergabung valid, tanpa karakter pengganti `U+FFFD`, status `RECEIVED`.
  3. `toolInvalidArgsBecomeInvalidAndNotSubmittable` — fixture argumen invalid dan/atau `event: error` → `INVALID`; `submitToolResult` → Failure dan `requestCount` tidak bertambah.
  4. `submitToolResultSendsRoleToolWithoutToolCallsField` — setelah (1) sukses: enqueue respons lanjutan; panggil `submitToolResult(...)`; **body-capture** request kedua: memuat `"role":"tool"` dan `"tool_call_id":"call_18f2c1a3b7d"`, dan **tidak** memuat substring `"tool_calls"` pada pesan mana pun; `tool_calls.status == EXECUTED` dan `resultJson` tersimpan.
  5. `submitToolResultTwiceRejected` — panggilan kedua setelah sukses → Failure, `requestCount` tidak bertambah (Review Focus).

- [ ] **Step 2: Run to verify they pass** (implementasi sudah ada dari Task 4; kegagalan di sini = bug Task 4 yang diperbaiki di task ini)

Run: `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=id.instrumen.android.p4.GenerationCoordinatorInstrumentedTest`
Expected: PASS kelima test baru + test lama tetap hijau. Bila AVD tidak tersedia di host: jalankan via `scripts/verify.ps1` penuh dan catat; jangan tandai selesai tanpa bukti salah satunya.

- [ ] **Step 3: Commit**

```bash
git add app/src/androidTest
git commit -m "test(p5): instrumented tool stream, invalid, body-capture role=tool"
```

### Task 6: ViewModel — state/aksi panel & kirim hasil

**Files:**
- Modify: `features/src/main/kotlin/id/instrumen/features/presentation/ChatViewModel.kt`
- Test: `features/src/test/kotlin/id/instrumen/features/ChatViewModelTest.kt`

**Interfaces:**
- Consumes: Task 2–3 (`ChatRepository.updateOutputConfig/observeToolDefinitions/upsertToolDefinition/deleteToolDefinition/setToolEnabled`, `GenerationController.submitToolResult`).
- Produces:
  - `ChatUiState` tambah: `outputMode: OutputMode = Text`, `toolChoice: ToolChoiceMode? = null`, `useTools: Boolean = false`, `toolDefinitions: List<ToolDefinitionItem> = emptyList()`, `showOutputPanel: Boolean = false`, `showToolsPanel: Boolean = false`, `toolResultDrafts: Map<String, String> = emptyMap()`, `configErrorMessage: String? = null`.
  - `ChatUiAction` tambah: `ToggleOutputPanel`, `ToggleToolsPanel`, `UpdateOutputConfig(outputMode, toolChoice, useTools)`, `UpsertToolDefinition(definition)`, `DeleteToolDefinition(id)`, `SetToolEnabled(id, enabled)`, `ToolResultDraftChanged(toolCallId, text)`, `SubmitToolResult(toolCallId)`.
  - `loadSelectedConversation`/`selectConversation`: sinkronkan `outputMode/toolChoice/useTools` dari `ConversationItem` terpilih (pola sama dengan sampling/stream saat ini).
  - `init`: koleksi `observeToolDefinitions()` sepanjang VM hidup → `toolDefinitions`.
  - `SubmitToolResult`: ambil draft (fallback `""`) → `controller.submitToolResult(selectedId, activeProfileId, toolCallId, draft)`; Failure → `errorMessage`.
  - `UpdateOutputConfig`: validasi struktural `ChatRequestValidator.validateOutputConfig` terhadap `toolDefinitions.filter{enabled}` **sebelum** repository; Failure → `configErrorMessage` (bukan `errorMessage` generik) agar panel menampilkannya inline.

- [ ] **Step 1: Write failing tests** (`ChatViewModelTest`, pola fake existing)

Kasus: `UpdateOutputConfig` dengan schema JsonSchema nama blank → `configErrorMessage` terisi dan repository tidak dipanggil (fake mencatat panggilan); `UpdateOutputConfig` valid → fake repository menerima nilai dan state terbarui; `SubmitToolResult` meneruskan draft ke fake controller dengan `toolCallId` yang benar; `SetToolEnabled` untuk tool ke-17 → `configErrorMessage` dari repository Failure.

- [ ] **Step 2: Run to verify fail**

Run: `./gradlew :features:testDebugUnitTest --tests "*ChatViewModelTest*"`
Expected: FAIL (kompilasi).

- [ ] **Step 3: Implement** sesuai Interfaces.

- [ ] **Step 4: Run to pass**

Run: `./gradlew :features:testDebugUnitTest`
Expected: PASS semua (termasuk test P4 lama).

- [ ] **Step 5: Commit**

```bash
git add features/src/main/kotlin/id/instrumen/features/presentation/ChatViewModel.kt features/src/test/kotlin/id/instrumen/features/ChatViewModelTest.kt
git commit -m "feat(vm): state/aksi panel output-tools & kirim hasil tool"
```

### Task 7: UI — Panel Output, Panel Tools, kartu tool call + UI test

**Files:**
- Modify: `features/src/main/kotlin/id/instrumen/features/presentation/ChatScreen.kt`
- Test: `app/src/androidTest/kotlin/id/instrumen/android/p4/ChatComposeUiTest.kt` (perluas; pola `ApksimAwareComposeRunner` existing tetap — test ini jalan di AVD, di-ignore terprogram di apksim)

**Interfaces:**
- Consumes: Task 6 state/aksi.
- Produces: UI pengguna akhir Fase 6.

- [ ] **Step 1: Panel Output** (`OutputPanel`, pola `SamplingPanel` existing)

Tiga radio: Text / JSON Object / JSON Schema strict. Mode JsonSchema: field "Nama skema", editor schema multi-baris, tombol "Contoh strict minimal" (mengisi `{"type":"object","properties":{"jawaban":{"type":"string"}},"required":["jawaban"],"additionalProperties":false}`). Toggle stream pada panel Sampling dinonaktifkan + teks penjelasan bila `toolChoice.isToolMode`. Tombol "Simpan" memanggil `UpdateOutputConfig`; `configErrorMessage` tampil merah di dalam panel. Catatan tetap: "Schema >64 KiB ditolak lokal".

- [ ] **Step 2: Panel Tools** (`ToolsPanel`)

Header + keterangan perilaku server (teks persis): *"tool_choice required/function membuat server memancarkan tool_calls (streaming dipaksa aktif). Mode auto/none membalas sebagai chat biasa."* Daftar definisi: nama, deskripsi, switch enabled, tombol Edit/Hapus. Form tambah/edit: nama, deskripsi, checkbox strict, editor parameters JSON. Pemilih `tool_choice`: dropdown/chip Auto/None/Required/"Function: <nama>" (opsi function hanya dari definisi enabled). Toggle "Gunakan tool pada percakapan ini" (`useTools`). Semua simpan lewat aksi Task 6; error tampil inline.

- [ ] **Step 3: Kartu tool call** pada pesan assistant (`ToolCallCard`)

Nama fungsi (tebal), argumen pretty (parse `argumentsJson` → indentasi 2 spasi; gagal parse → teks mentah monospace), chip status berwarna per `ToolCallStatus`. Bila `RECEIVED`: field hasil multi-baris + tombol "Kirim hasil" (disabled bila draft blank). Bila `INVALID`: teks "Argumen tidak valid — tidak dapat dikirim" tanpa field hasil. Bila `EXECUTED`: tampilkan `resultJson` read-only berlabel "Hasil terkirim".

- [ ] **Step 4: Compose UI tests**

Di `ChatComposeUiTest` (pola setup existing):
  1. `strictEditorRejectsLocalViolation` — buka panel Output, pilih JSON Schema, isi schema tanpa `additionalProperties:false`, ketuk Simpan → pesan error tampil, skema tidak tersimpan (state tetap Text setelah panel dibuka ulang / percakapan dipilih ulang).
  2. `toolCardSubmitFlowSucceeds` — MockWebServer `stream_tool_calls.sse` + `tool_choice=required` terkonfigurasi lewat panel (atau seed Room mengikuti pola file existing) → kartu "get_weather" status RECEIVED terlihat → isi hasil `{"temp":30}` → ketuk "Kirim hasil" → pesan hasil tampil dan respons lanjutan diterima. Body-capture sudah dibuktikan Task 5 — test ini membuktikan jalur UI, bukan mengulang asersi body.

- [ ] **Step 5: Run UI tests**

Run: `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=id.instrumen.android.p4.ChatComposeUiTest`
Expected: PASS di AVD API 33. (Di apksim CI test Compose di-ignore terprogram — perilaku existing, bukan regresi.)

- [ ] **Step 6: Commit**

```bash
git add features/src/main/kotlin/id/instrumen/features/presentation/ChatScreen.kt app/src/androidTest/kotlin/id/instrumen/android/p4/ChatComposeUiTest.kt
git commit -m "feat(ui): panel output/tools & kartu tool call + UI test P5"
```

### Task 8: Gerbang penuh + perbarui ROADMAP

**Files:**
- Modify: `ROADMAP.md` (centang tugas Fase 6 + bukti, pola fase sebelumnya)

- [ ] **Step 1: Full local gate**

Run: `scripts/verify.ps1`
Expected: `VERIFY OK` (assemble debug+release, semua unit test, lint, detekt, ktlint, instrumented di AVD bila tidak di-skip).

- [ ] **Step 2: Push + CI**

Branch/PR mengikuti pola fase sebelumnya (`feat/fase6-p5-structured-output-tools`); tunggu job Linux/apksim hijau; merge hanya setelah required check hijau.

- [ ] **Step 3: Update ROADMAP**

Centang keempat tugas + ketiga gerbang Fase 6 dengan bukti (commit, hasil CI, catatan AVD). Ubah header status roadmap: Fase 6 selesai, langkah berikutnya Fase 7 (P6).

- [ ] **Step 4: Commit**

```bash
git add ROADMAP.md
git commit -m "docs: Fase 6 (P5) selesai — structured output & tool calling"
```

---

## Self-review

- **Spec coverage:** D-P5-1 paksa stream → Task 4 Step 1 + Task 7 Step 1. D-P5-2 status alur kartu → Task 4 Step 5 + Task 7 Step 3. D-P5-3 persistensi streaming → Task 4 Step 3. D-P5-4 schema sebagai teks + validasi ulang → Task 2 (`toResponseFormatJson`), Task 4 Step 2. D-P5-5 validator dipakai ulang + celah diperbaiki → Task 1 + Task 3. D-P5-6 `submitToolResult` transaksional → Task 4 Step 5, dibuktikan Task 5. Gerbang roadmap (tools >16/schema >64 KiB lokal; serialisasi; delta multibyte; INVALID tak tereksekusi; body-capture; UI) → Task 1/2/5/7. Kontrak `messages` tanpa `tool_calls` → Task 5 test 4 (Review Focus pertama).
- **Type consistency:** `OutputMode/ToolChoiceMode/ToolDefinitionItem` didefinisikan Task 2 dan dipakai persis di Task 3/4/6/7; `submitToolResult(conversationId, profileId, toolCallId, resultJson)` konsisten Task 3→4→6; `validateOutputConfig(outputMode, toolChoice, enabledTools)` konsisten Task 2→3→4→6.
- **Step scan:** tiap step satu tindakan terperiksa; kode hanya tampil bila signatur/asersi menentukan implementasi (Task 4 Step 5). Tidak ada TDD palsu: Task 4 sengaja tanpa test baru karena Task 5 adalah gerbangnya — dinyatakan eksplisit.
- **Review Focus:** keenam baris terpetakan ke test: body-capture (T5.4), submit ganda (T5.5), celah validator (T1), paksa stream (T4 + T7.1), multibyte (T5.2), referensi function hilang (T2 validasi + T4 Step 2).
- **Proportion:** plan ini sebanding spec; tidak menulis badan fungsi yang sudah ditentukan signatur+test.
