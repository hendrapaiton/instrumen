# ADR-0004 — Parser SSE Manual (D4)

> Status: **Diterima** · Tanggal: 2026-12-30
> Konteks: Fase 2 (P1) roadmap — keputusan D4 (`okhttp-sse` vs parser manual)
> yang dijadwalkan diputuskan berdasarkan hasil uji terhadap kontrak
> `docs/01` §7.

## Keputusan

Streaming SSE diimplementasikan dengan **parser manual internal**
(`SseParser` di `core:network`) di atas `ResponseBody` OkHttp mentah,
bukan library `okhttp-sse`. Dependensi `okhttp-sse` dihapus dari modul
`core:network`.

## Alasan (hasil uji Fase 2)

1. **Kontrol byte-level penuh.** Kontrak §7 menuntut buffer byte mentah
   dan decode UTF-8 hanya setelah baris lengkap. Parser manual menjamin
   karakter multi-byte yang terpecah antar-chunk jaringan tidak pernah
   menghasilkan `U+FFFD` — dibuktikan test *split di setiap batas byte*
   (`SseParserTest`) dan MockWebServer `throttleBody` 1 byte/periode
   (`ContractTest`), termasuk pemecahan di tengah `\r\n`.
2. **Semantik kontrak bersifat khusus, bukan SSE generik:** `event: error`
   setelah HTTP 200 harus menjadi kegagalan, `[DONE]` mengakhiri stream,
   dan EOF tanpa `[DONE]` adalah `incomplete_stream` (cabang error
   Responses). Klasifikasi ini tetap harus ditulis sendiri di kedua opsi;
   dengan parser manual ia teruji sebagai satu kesatuan
   (`OrkestraStreamClient`).
3. **Komentar keep-alive, multi-`data:`, CRLF, dan flush EOF** semuanya
   berada dalam satu state machine kecil yang deterministik dan mudah
   diuji unit tanpa server.
4. Pembatalan terikat langsung ke `Call.cancel()` OkHttp melalui
   `invokeOnCompletion` pada Job coroutine — pola yang sama dipakai
   tombol Stop di Fase P4.

## Konsekuensi

- Parser dipelihara sebagai kode repo sendiri; perubahan kontrak
  `docs/01` §7 wajib disertai fixture + test baru.
- `okhttp-sse` dapat dievaluasi ulang hanya bila ada kebutuhan SSE di
  luar kontrak Orkestra (saat ini tidak ada).
- Watchdog inaktivitas/total 130 detik tetap tanggung jawab lapisan
  coordinator (Fase P4), bukan parser.
