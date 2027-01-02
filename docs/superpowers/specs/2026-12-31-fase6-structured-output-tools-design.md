# Desain Fase 6 (P5): Structured Output & Tool Calling

Tanggal: 2026-12-31 · Acuan: `ROADMAP.md` Fase 6, `docs/01` §6.5, `docs/02` §3.4/§3.6/§3.7/§5.4

## Intent

Melengkapi chat yang sudah jadi (Fase 5/P4) dengan dua kemampuan kontrak server yang
tersisa untuk chat: **structured output** (`response_format` text/json_object/json_schema
strict) dan **tool calling streaming** (`tools`, `tool_choice`, delta `tool_calls`,
kirim hasil sebagai pesan `role=tool`). Fondasi P1–P4 sudah menyiapkan hampir semuanya:
DTO + serializer kustom (`core:network`), kolom `conversations.response_format_json/
tool_choice/use_tools`, tabel `tool_definitions`/`tool_calls` + DAO, akumulasi delta
tool per index dan validasi JSON akhir di `GenerationCoordinator`. Fase ini adalah
pendekatan vertikal di atas fondasi itu, tanpa perubahan kontrak/server dan tanpa
perubahan skema Room.

## Goals

- Mode output per percakapan: Text / JSON Object / JSON Schema strict, disimpan di
  `conversations.response_format_json`, divalidasi lokal lengkap sebelum request.
- Panel Tools: CRUD `tool_definitions` (enabled ≤16), `tool_choice`
  (auto/none/required/function), keterangan perilaku aktual server di UI.
- `tools` enabled + `tool_choice` + `response_format` benar-benar terkirim di
  `ChatCompletionRequest`; riwayat yang dikirim ulang tidak memuat field `tool_calls`.
- Kartu tool call (nama, argumen pretty, status); hasil hanya terkirim atas tindakan
  eksplisit pengguna sebagai pesan `role=tool` + `tool_call_id`.
- Gerbang Fase 6 di `ROADMAP.md` hijau: validator, body-capture MockWebServer,
  instrumented coordinator, UI test Compose.

## Non-goals / Anti-goals

- Tidak ada eksekusi tool otomatis dan tidak ada runtime tool lokal sungguhan: pengguna
  mengetik/mengedit teks hasil pada kartu, aplikasi mengirimnya sebagai pesan tool.
- Tidak ada library Markdown/JS/WebView (D3 tetap), tidak ada modul `feature:*` terpisah
  (jatuh tempo P7 per D6), tidak ada perubahan skema Room, tidak ada perubahan server.
- Anti-goal: request yang lolos dengan `tool_calls` di pesan assistant, schema invalid
  yang baru ketahuan dari server, atau tool call `INVALID` yang bisa dieksekusi.

## Constraints (kontrak, `docs/01` §6.5)

- Strict schema: root tanpa `anyOf`/`oneOf`; setiap object
  (`type:"object"` atau punya `properties`) wajib `additionalProperties: false`;
  semua properti di `required`; maks 5.000 node, 5.000 properti, kedalaman 10,
  `enum` ≤1.000 nilai. Pelanggaran → `400 param=response_format` / `event: error`.
- Batas byte: schema `response_format` ≤64 KiB dan `parameters` tool ≤65.536 byte
  (batas server untuk tools) adalah **kebijakan lokal klien** yang lebih ketat —
  server hanya punya batas body global 256 KiB untuk `response_format` (koreksi QA m3).
- Tool calling hanya hidup di streaming dengan `tool_choice` `required`/`function`;
  `auto`/`none` tidak memancarkan `tool_calls`; respons JSON tidak punya field itu.
- `messages` menolak field `tool_calls`/`name` (`deny_unknown_fields`); riwayat tool
  call disimpan di Room terpisah dan dikirim ulang hanya sebagai `role`/`content`/
  `tool_call_id`.
- Argumen tool dipecah per ≤16 byte pada batas UTF-8; gabungkan berdasarkan `index`
  (saat ini selalu 0); validasi JSON akhir di klien sebelum eksekusi/kirim hasil.
- Tanpa auto-retry POST generasi (tetap berlaku dari P4); hasil tool dikirim sebagai
  generasi baru atas tindakan pengguna, bukan retry otomatis.

## Approaches

1. **Panel di layar Chat (dipilih).** Panel Output + Panel Tools sejajar panel Sampling
   yang sudah ada; kartu tool call menempel pada pesan assistant. Konsisten dengan UI
   saat ini, semua konteks (percakapan aktif, model, stream) sudah di tempat. Fondasi
   kode yang sudah ada dipakai apa adanya.
2. **Layar Tools terpisah / tab navigasi baru.** Lebih banyak navigasi & state baru;
   definisi tool bersifat global tetapi pilihan mode adalah per percakapan, jadi pemisahan
   ini memecah konteks tanpa keuntungan. Ditolak.
3. **Minimal: wiring + validasi saja, UI kartu seadanya.** Lebih cepat, tetapi gerbang
   Fase 6 mensyaratkan test UI (editor strict menolak, alur kartu tool → kirim hasil
   berhasil) — pendekatan ini tidak memenuhi gerbang tanpa UI sungguhan. Ditolak.

## Keputusan desain (disetujui pengguna, 2026-12-31)

- **D-P5-1 Paksa streaming.** Bila `tool_choice` = `required` atau `function:<name>`,
  `stream` percakapan dipaksa `true` saat request disusun (dan panel menonaktifkan
  toggle stream + menjelaskan alasannya). Server tidak memancarkan `tool_calls` di
  mode non-streaming, jadi menolak kirim akan membingungkan; memaksa streaming
  menyelesaikan kontrak secara diam-diam tapi terlihat di UI.
- **D-P5-2 Tidak ada "eksekusi" otomatis.** Status alur kartu:
  `STREAMING → RECEIVED/INVALID` (finalisasi coordinator) → pengguna menekan kirim →
  `APPROVED`/`EXECUTED` + `result_json` tersimpan, pesan `role=tool` masuk riwayat.
  Tombol kirim hasil hanya aktif untuk `RECEIVED` (dan `APPROVED`).
- **D-P5-3 Persistensi tool call selama stream.** Baris `tool_calls` dibuat/di-upsert
  saat delta pertama (`STREAMING`, `arguments_valid=false`) sejalan throttle persistensi
  teks 200 ms yang sudah ada; validasi JSON akhir → `RECEIVED`/`INVALID` di finalisasi
  (perilaku `persistTools` saat ini dipertahankan, ditambah tahap streaming).
  `tool_definition_id` diisi bila nama cocok dengan definisi yang ada (`SET NULL` bila tidak).
- **D-P5-4 Schema disimpan sebagai teks JSON apa adanya.** `response_format_json`
  menyimpan JSON `response_format` utuh (`{"type":"json_object"}` atau
  `{"type":"json_schema","json_schema":{...}}`); validator lokal mem-parse teks yang
  sama saat panel diterapkan dan saat request disusun (defense in depth — DB bisa
  berisi nilai lama/rusak).
- **D-P5-5 Validator strict dipakai ulang.** `StrictJsonSchemaValidator` sudah ada di
  `core:network` sejak P1 (root anyOf/oneOf, additionalProperties, required, node/
  properti/kedalaman/enum) — dipakai apa adanya oleh repository (`app/data`) dan
  coordinator; modul `features` tidak bergantung ke `core:network`, jadi validasi
  schema JSON dilakukan repository dan kegagalan ditampilkan panel sebagai error
  simpan. Celah validator saat ini diperbaiki: objek `type:"object"` tanpa `properties`
  juga wajib `additionalProperties:false` (kontrak `01` §6.5). Cek struktural murni
  (jumlah tool, referensi `function:<name>`, nama kosong, batas byte UTF-8) tetap di
  `ChatRequestValidator` (`features/domain`). Aturan sama untuk `response_format` dan
  `parameters` kecuali batas byte: `response_format` ≤64 KiB (kebijakan lokal),
  `parameters` ≤65.536 byte (batas server). *(Catatan builder: bila ini terbukti terlalu
  ketat untuk parameters, longgarkan hanya-level root-anyOf/required di satu tempat.)*
- **D-P5-6 Penyimpanan hasil tool = pesan baru, bukan generasi ulang diam-diam.**
  `GenerationController` mendapat operasi baru `submitToolResult(toolCallId, resultJson)`:
  validasi JSON hasil → transaksi insert pesan `role=TOOL` (status COMPLETE,
  `tool_call_id`) + update `tool_calls` (`APPROVED`→`EXECUTED`, `result_json`) → jalankan
  generasi lanjutan (pesan assistant baru) dengan riwayat yang kini memuat pesan tool.
  Refaktor `startGeneration` agar bisa dipakai dengan/s tanpa pesan user baru.
  Coordinator adalah satu-satunya jalur generasi — gerbang "tanpa auto-retry" tetap:
  pengiriman hasil adalah request baru yang disengaja pengguna, dan kegagalan jaringan
  setelah pesan tool tersimpan tidak me-retry diam-diam (pengguna menekan kirim lagi,
  pesan tool tidak terduplikasi karena `tool_calls` sudah `EXECUTED`).

## Rincian implementasi

### Domain (`features`)
- `OutputMode`: `Text` | `JsonObject` | `JsonSchema(name, schemaJson)`; konversi
  ke/dari `response_format_json: String?` (teks JSON utuh, D-P5-4).
- `ToolChoiceMode`: `Auto` | `None` | `Required` | `Function(name)`; konversi ke/dari
  kolom `tool_choice` (`auto`/`none`/`required`/`function:<name>`, null = default server).
- Validasi isi schema memakai `StrictJsonSchemaValidator` yang sudah ada (D-P5-5);
  repository mem-parse `schemaJson`/`parametersJson` menjadi `JsonElement`, menjalankan
  validator, dan memetakan pelanggaran menjadi `AppError` VALIDATION dengan `param`
  yang tepat (`response_format` atau `tools`).
- `ChatRequestValidator` diperluas: `validateOutputConfig(mode, tools, toolChoice)` —
  enabled ≤16, `function:<name>` harus ada di tools enabled, mode tool (`required`/
  function) dengan tools kosong ditolak lokal, batas byte per D-P5-5.
- Repository (`ChatRepository` + impl `AppChatRepository`):
  `updateOutputConfig(conversationId, outputModeJson, toolChoice, useTools)`,
  `observeToolDefinitions(): Flow<List<ToolDefinitionItem>>`,
  `upsertToolDefinition(...)`, `deleteToolDefinition(id)`, `setToolEnabled(id, enabled)`
  (cek ≤16 di use case/VM sebelum upsert), `submitToolResult(...)` didelegasikan ke
  controller.

### Coordinator (`app/data/GenerationCoordinator.kt`)
- `buildChatRequest`: tambah `responseFormat` (parse `response_format_json`),
  `tools` (definisi enabled → `FunctionToolDto` dengan `parameters` dari
  `parameters_json`), `toolChoice` (parse kolom); `stream = conversation.stream ||
  toolChoice.isToolMode` (D-P5-1). Validasi dari `validateOutputConfig` dijalankan di
  `validateAndBuild` sebelum request apa pun (nol request saat invalid).
- Persistensi tool streaming: di blok throttle yang sama dengan teks, upsert
  `tool_calls` status `STREAMING` dari `accumulator.tools` (D-P5-3).
- `submitToolResult`: seperti D-P5-6; `startGeneration` diparameterisasi
  (pesan pembuka opsional). Pesan tool yang sudah `EXECUTED` tidak dapat dikirim ulang.
- `finalizeCancelled`: pertahankan tool yang sudah terpersist (saat ini diteruskan
  `emptyMap()` — diubah agar delta yang sudah diterima tidak hilang; status hasil
  cancel tetap hasil validasi JSON akhir).

### Presentation (`features/presentation`)
- `ChatUiState` + `ChatUiAction`: mode output & teks schema terpilih, daftar definisi
  tool, draft kartu (teks hasil per tool call), panel mana yang terbuka.
- Panel Output: radio Text/JSON Object/JSON Schema; untuk JsonSchema: field nama +
  editor schema multi-baris + tombol "Contoh strict minimal"; error validasi tampil
  inline dan tombol Simpan nonaktif sampai valid.
- Panel Tools: daftar definisi (nama, toggle enabled, edit, hapus), form tambah/edit
  (nama, deskripsi, strict, parameters), pemilih `tool_choice`, catatan perilaku server
  (`auto` tidak mengeluarkan `tool_calls`; tool calling hanya streaming + stream
  dipaksa aktif). Batas 16 enabled dan 64 KiB ditunjukkan sebagai pesan error lokal.
- Kartu tool call di pesan assistant: nama fungsi, argumen pretty JSON, chip status;
  untuk `RECEIVED`: editor hasil + tombol "Kirim hasil"; untuk `INVALID`: pesan
  argumen tidak valid, tombol mati. `ToolCallItem` diperluas dengan `resultJson`
  & `errorMessage` (sudah ada kolomnya di Room).
- ViewModel: validasi lokal sebelum simpan konfigurasi (tolak dengan pesan UI, tanpa
  repository), aksi `ApproveAndSubmitToolResult`, pantau definisi tool via repository.

### DI & wiring
- `AppChatRepository` mendapat `ToolDefinitionDao`; modul Koin chat diperbarui bila
  dependensi coordinator/repository berubah. `GenerationController` diimplementasikan
  `GenerationCoordinator` — tidak ada binding baru selain parameter konstruktor bila perlu.

## Pengujian (gerbang Fase 6)

- Unit `StrictJsonSchemaValidatorTest` (`core:network`, diperluas): tiap aturan (root
  anyOf/oneOf; object tanpa `additionalProperties:false` termasuk `type:"object"` tanpa
  `properties`; properti hilang dari `required`; >5.000 node; kedalaman >10; enum
  >1.000) menghasilkan pelanggaran; schema strict minimal valid lolos tanpa pelanggaran.
  Batas byte & JSON tidak valid diuji pada level repository/validator domain.
- Unit `ChatRequestValidatorTest` tambahan: tools >16 enabled, `function:<name>` tak
  dikenal, mode tool tanpa tools → ditolak sebelum request.
- Serialisasi DTO (sudah ada `DtoSerializationTest`): tambah kasus `tool_choice`
  string/objek dan `response_format` json_schema; body request tidak pernah memuat
  `tool_calls` pada pesan.
- Instrumented `GenerationCoordinatorInstrumentedTest` tambahan (MockWebServer,
  fixture `chat/stream_tool_calls.sse` + varian multibyte/invalid):
  delta terpecah termasuk multibyte & batas ≤16 byte → argumen tergabung valid →
  `RECEIVED`; argumen invalid / `event: error` → `INVALID` dan tidak bisa dikirim;
  **body-capture**: setelah `submitToolResult`, request lanjutan memuat
  `{"role":"tool","tool_call_id":"call_..."}` dan tidak memuat field `tool_calls`
  di pesan mana pun.
- UI test Compose (`ChatComposeUiTest` tambahan, jalan di AVD; di-ignore terprogram
  di apksim per runner yang sudah ada): editor strict menolak pelanggaran lokal
  (pesan tampil, tidak tersimpan); alur kartu tool: stream tool → kartu `RECEIVED` →
  isi hasil → kirim → pesan tool muncul & generasi lanjutan jalan.
- Gerbang penuh: `scripts/verify.ps1` lokal hijau + CI Linux/apksim hijau; `ROADMAP.md`
  Fase 6 dicentang dengan bukti commit/PR seperti fase sebelumnya.

## Risiko & catatan builder

- Fixture tiny server mengubah argumen menjadi `<unk>` pada structured/tool mode
  (deviasi harness #5/#6) — uji E2E server nyata untuk Fase 6 mungkin gagal pada data,
  bukan pada kode klien; bukti utama Fase 6 adalah MockWebServer + AVD Compose test.
  Jangan "perbaiki" dengan melonggarkan validator.
- Batas 5.000 "node" diimplementasikan sebagai jumlah elemen JSON (objek+array+
  primitif) dalam traversals; properti dihitung terpisah. Dokumentasikan di kode.
- Urutan `unique index` nama tool: nama duplikat ditolak di VM dengan pesan lokal
  sebelum menyentuh DB.
- `stop`/sampling/sesi existing tidak berubah; semua perubahan request bersifat
  aditif dan hanya terisi bila pengguna mengaktifkannya (default: Text, tools mati).

## Di luar cakupan fase ini

Sub-fitur P6 (Completions/Responses/Embeddings/Diagnostics), pemecahan modul
`feature:*`, retensi WorkManager, audit keamanan — semua tetap di Fase 7–8 roadmap.
