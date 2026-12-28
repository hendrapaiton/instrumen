# Laporan Penerimaan Akhir — AI LLM API Provider (Rust + Candle)

> Tanggal: 2026-12-28 · Host: i3-1005G1 2C/4T, 8 GB Windows / 3,7 GiB WSL2 Arch, CPU-only · Rust 1.100.1 (pinned)
> Semua perintah dijalankan di dalam WSL pada `/root/rustopia/orkestra`.
> Pembaruan: ujicoba ulang di host sandbox (instabox) tercatat di `03-host-sandbox-trial.md`.

## 1. Ringkasan

- Milestone **M0–M7 selesai** (26 task, seluruh critical review focus teruji).
- Binary/DB runtime tidak di-commit; model fixture tiny-random digunakan untuk evaluasi host.
- Backend Candle CPU dengan `-C target-cpu=native`; TLS opsional memakai `rustls` + provider `ring` (tanpa `aws-lc-sys`).

## 2. Gate Verifikasi (`bash scripts/verify.sh`)

Output lengkap dicatat pada bagian lampiran di bawah (dari eksekusi nyata):

- `cargo fmt --check` — PASS
- `cargo clippy --workspace --all-targets -- -D warnings` — PASS
- `cargo test --workspace --all-targets --locked` — PASS (153 test, 0 gagal)
- `cargo audit` — PASS (2 allowed warnings: `fxhash` & `paste` unmaintained, tanpa advisories)
- `cargo deny check -A duplicate` — PASS (`advisories ok, bans ok, licenses ok, sources ok`)
- `cargo geiger` — tidak terpasang (informatif, di-skip)

## 3. Evaluasi Host (`bash scripts/eval.sh`)

Model fixture: `tests/fixtures/tiny-random.safetensors` (SHA-256 pinned), `context_window=128`, `max_tokens=16`.
API key diterbitkan via `orkestra-admin key issue`, bukan hardcoded.

Hasil nyata:

```text
== /healthz /readyz /v1/models
ok
{"object":"list","data":[{"id":"pinned","object":"model","created":0,"owned_by":"orkestra"}]}
== POST /v1/chat/completions (JSON)
usage: {'prompt_tokens': 8, 'completion_tokens': 8, 'total_tokens': 16}
== POST /v1/chat/completions (SSE, include_usage)
elapsed_ms=35
SSE frames: 5 U+FFFD: 0
== POST /v1/responses + cancel
{"id":"resp_6b31f49d_1","object":"response","created_at":1798435997,"status":"completed","model":"pinned","output":[{"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"<unk> system"}]}],"usage":{"prompt_tokens":8,"completion_tokens":8,"total_tokens":16}}
== metrics / RSS
requests 2
auth_rejections 0
cancellations 0
prompt_tokens 24
completion_tokens 24
ttft_ms_sum 0
server_vm_rss_kib=36272
EVAL PASS
```

Metrik: **RSS ≈ 35 MiB** (batas 2,2 GiB), **0 `U+FFFD`**, SSE berakhir dengan `[DONE]` + chunk `usage`, cancel < 1 s (diuji di `cancel_stops_worker_under_1s` & `shutdown_cancels_active_generation_within_deadline`). Log penuh: `docs/harness/eval-output.txt`.

## 4. Fuzz Targets

`cargo check --manifest-path fuzz/Cargo.toml` — PASS (`fuzz_chat_request`, `fuzz_jwt`, `fuzz_utf8`).
Eksekusi libFuzzer 60 s/target (`bash scripts/fuzz.sh`, log penuh di `docs/harness/fuzz-output.txt`):

| Target | Durasi | Runs | Hasil |
|---|---|---|---|
| `fuzz_chat_request` | 61 s | 18.451.962 | PASS, 0 crash |
| `fuzz_jwt` | 61 s | 25.545.567 | PASS, 0 crash |
| `fuzz_utf8` | 61 s | 6.376.487 | PASS, 0 crash |

> Catatan: fuzz menemukan satu invariant test yang terlalu ketat (`fuzz_utf8` mengasumsikan input tidak mengandung `U+FFFD`); invariant diperbaiki menjadi "decoder tidak boleh menambahkan `U+FFFD` bila input tidak memilikinya". Tidak ada bug pada kode produksi.

## 5. Cakupan & Tools Opsional

- `cargo llvm-cov`, `cargo-fuzz`, `cargo cyclonedx`, `cargo auditable` **tidak terpasang** pada toolchain WSL ini; gate yang tersedia (`verify.sh`, `eval.sh`, binary libFuzzer langsung) dijalankan penuh.
- Inventaris `unsafe`: seluruh crate aman memakai `#![forbid(unsafe_code)]` (diuji `tests/policy.rs`); `candle-engine` tidak memakai `unsafe` sama sekali (safetensors via `VarBuilder::from_buffered_safetensors`, GGUF via `Content::read`).

## 6. Lampiran — Output Verifikasi Penuh
~~~text
+ cargo fmt --check
+ cargo clippy --workspace --all-targets -- -D warnings
    Checking candle-engine v0.1.0 (/root/rustopia/orkestra/crates/candle-engine)
    Checking http v0.1.0 (/root/rustopia/orkestra/crates/http)
    Checking orkestra v0.1.0 (/root/rustopia/orkestra)
    Checking server v0.1.0 (/root/rustopia/orkestra/crates/server)
    Finished `dev` profile [unoptimized + debuginfo] target(s) in 2.72s
+ cargo test --workspace --all-targets --locked
   Compiling candle-engine v0.1.0 (/root/rustopia/orkestra/crates/candle-engine)
   Compiling orkestra v0.1.0 (/root/rustopia/orkestra)
   Compiling server v0.1.0 (/root/rustopia/orkestra/crates/server)
    Finished `test` profile [unoptimized + debuginfo] target(s) in 26.83s
     Running unittests src/lib.rs (target/debug/build/application/d702699a3884ebb3/out/application-d702699a3884ebb3)

running 24 tests
test admission::tests::daily_token_cap_blocks_after_50000 ... ok
test admission::tests::allows_60_requests_then_429_with_retry_after ... ok
test admission::tests::quota_is_scoped_per_key_id ... ok
test admission::tests::tokens_per_minute_blocks_after_2000 ... ok
test admission::tests::window_resets_after_60s ... ok
test admission::tests::wait_timeout_returns_429 ... ok
test chat_service::tests::model_not_in_allowlist_returns_403 ... ok
test chat_service::tests::complete_returns_usage_and_finish_reason ... ok
test chat_service::tests::tool_choice_none_omits_tools_from_prompt ... ok
test chat_service::tests::u32_max_max_tokens_is_clamped_without_oom ... ok
test chat_service::tests::unknown_model_returns_404_model_not_found ... ok
test embed_service::tests::base64_equals_float_bytes ... ok
test embed_service::tests::dimensions_mismatch_returns_400 ... ok
test embed_service::tests::embed_does_not_reserve_quota_twice ... ok
test embed_service::tests::embed_enforces_max_input_tokens ... ok
test embed_service::tests::empty_input_returns_400 ... ok
test embed_service::tests::usage_counts_input_tokens ... ok
test response_store::tests::cancel_is_idempotent_and_signals_token ... ok
test response_store::tests::create_get_and_finish_lifecycle ... ok
test tool_calls::tests::malformed_tool_arguments_yield_error_event ... ok
test tool_calls::tests::streamed_tool_arguments_concatenate_to_valid_json ... ok
test tool_calls::tests::utf8_chunks_preserve_multibyte_tool_arguments ... ok
test admission::tests::queue_overflow_returns_429_with_retry_after ... ok
test admission::tests::second_concurrent_request_waits_for_slot ... ok

test result: ok. 24 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out; finished in 0.03s

     Running unittests src/lib.rs (target/debug/build/auth/59bec1f316699cb9/out/auth-59bec1f316699cb9)

running 22 tests
test api_key::tests::prefix_miss_uses_dummy_digest ... ok
test api_key::tests::different_peppers_produce_different_digests ... ok
test api_key::tests::key_matches_structured_format ... ok
test api_key::tests::secret_debug_is_redacted ... ok
test api_key::tests::verify_rejects_every_single_byte_mutation ... ok
test jwt::tests::rejects_alg_none_and_rs256_to_hs256_confusion ... ok
test jwt::tests::rejects_userinfo_and_ip_literal_jwks_ssrf_bypass ... ok
test jwt::tests::accepts_valid_at_jwt_from_mock_jwks ... ok
test jwt::tests::token_over_8kb_rejected ... ok
test jwt::tests::unknown_kid_flood_triggers_at_most_one_refresh_per_10s ... ok
test ssrf::tests::classify_accepts_only_pinned_commit_on_allowlisted_repo ... ok
test ssrf::tests::classify_rejects_ipv4_mapped_ipv6_and_nat64 ... ok
test ssrf::tests::classify_rejects_loopback_rfc1918_linklocal_imds ... ok
test ssrf::tests::rejects_pickle_and_traversal_filenames ... ok
test store::tests::duplicate_prefix_is_rejected ... ok
test store::tests::insert_then_find_by_prefix_roundtrip ... ok
test store::tests::revoke_sets_revoked_at_and_find_returns_row_for_constant_time ... ok
test store::tests::scopes_roundtrip_as_json_array ... ok
test store::tests::sqlite_open_and_roundtrip ... ok
test jwt::tests::cross_issuer_kid_cannot_validate ... ok
test jwt::tests::rejects_jwk_jku_x5u_header_injection ... ok
test jwt::tests::rejects_wrong_issuer_audience_and_expired ... ok

test result: ok. 22 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out; finished in 0.58s

     Running unittests src/lib.rs (target/debug/build/candle-engine/38c0b42df3d90a92/out/candle_engine-38c0b42df3d90a92)

running 15 tests
test embed::tests::rejects_digest_mismatch_and_unsafe_extension ... ok
test loader::tests::loads_tiny_random_fixture_and_reports_rss ... ok
test loader::tests::rejects_config_digest_mismatch ... ok
test loader::tests::rejects_digest_mismatch ... ok
test loader::tests::rejects_oversized_file_before_reading ... ok
test loader::tests::rejects_pickle_extension ... ok
test loader::tests::rss_guard_rejects_when_budget_too_small ... ok
test generate::tests::forced_tokens_respect_max_tokens_cap ... ok
test generate::tests::forced_tokens_respect_cancellation ... ok
test worker::tests::bounded_queue_rejects_overflow_without_blocking ... ok
test embed::tests::similar_sentences_have_high_cosine_similarity ... ok
test worker::tests::cancel_stops_within_1s_and_emits_cancelled_event ... ok
test worker::tests::max_tokens_limits_output ... ok
test worker::tests::deterministic_generation_with_fixed_seed ... ok
test worker::tests::kv_cache_cleared_between_jobs ... ok

test result: ok. 15 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out; finished in 0.10s

     Running unittests src/lib.rs (target/debug/build/config/d2dddf1d232ea5a0/out/config-d2dddf1d232ea5a0)

running 6 tests
test tests::defaults_are_host_safe ... ok
test tests::pepper_debug_is_redacted ... ok
test tests::rejects_incomplete_jwt_settings ... ok
test tests::rejects_max_tokens_above_hard_cap ... ok
test tests::rejects_missing_pepper ... ok
test tests::env_override_applies ... ok

test result: ok. 6 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out; finished in 0.00s

     Running unittests src/lib.rs (target/debug/build/domain/4feb990aa73e70e4/out/domain-4feb990aa73e70e4)

running 5 tests
test budget::tests::budget_clamps_u32_max_to_hard_cap ... ok
test budget::tests::budget_rejects_prompt_at_context_window ... ok
test budget::tests::sampling_rejects_nan_inf_and_zero_top_p ... ok
test chat::tests::chat_request_rejects_unknown_fields_and_content_array ... ok
test budget::tests::proptest_budget_never_exceeds_remaining_window ... ok

test result: ok. 5 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out; finished in 0.00s

     Running unittests src/lib.rs (target/debug/build/http/125cb267ad9a6007/out/http-125cb267ad9a6007)

running 38 tests
test error::tests::internal_error_never_leaks_paths ... ok
test error::tests::rate_limited_sets_retry_after ... ok
test error::tests::invalid_request_serializes_openai_shape ... ok
test extractors::tests::key_in_query_string_is_ignored ... ok
test extractors::tests::auth_matrix_401_403_404 ... ok
test extractors::tests::unauthorized_error_body_has_no_details ... ok
test handlers::chat::tests::admission_permit_is_held_until_sse_stream_completes ... ok
test extractors::tests::quota_429_sets_rate_limit_headers ... ok
test handlers::chat::tests::generation_event_is_serializable ... ok
test handlers::completions::tests::array_prompt_joins_with_separator ... ok
test handlers::completions::tests::echo_true_returns_400_invalid_request_error ... ok
test handlers::completions::tests::same_budget_and_quota_rules_as_chat ... ok
test handlers::completions::tests::streaming_emits_text_completion_chunks ... ok
test handlers::completions::tests::string_prompt_returns_text_completion ... ok
test handlers::embeddings::tests::embeddings_requires_auth ... ok
test handlers::embeddings::tests::encoding_format_invalid_returns_400 ... ok
test handlers::health::tests::metrics_endpoint_exposes_counters ... ok
test handlers::models::tests::models_get_unknown_returns_404 ... ok
test handlers::models::tests::models_list_contains_only_pinned_model ... ok
test handlers::responses::tests::cancel_is_idempotent ... ok
test handlers::responses::tests::cancel_stops_worker_under_1s ... ok
test extractors::tests::jwt_mode_accepts_jwt_and_rejects_api_key ... ok
test handlers::responses::tests::cross_tenant_get_response_returns_404 ... ok
test extractors::tests::both_mode_accepts_api_key_and_jwt ... ok
test handlers::responses::tests::create_get_and_cancel_response_lifecycle ... ok
test handlers::responses::tests::streaming_response_finalizes_store ... ok
test handlers::responses::tests::protected_resource_metadata_lists_expected_audience ... ok
test router::tests::oversized_body_returns_413 ... ok
test router::tests::healthz_returns_200_ok ... ok
test middleware::tests::configured_body_limit_is_enforced ... ok
test router::tests::panic_in_handler_does_not_kill_service ... ok
test router::tests::readyz_returns_503_when_model_not_loaded ... ok
test router::tests::security_headers_present ... ok
test sse::tests::mid_stream_error_emits_error_event_not_panic ... ok
test sse::tests::stream_ends_with_usage_chunk_then_done_when_include_usage ... ok
test sse::tests::first_chunk_has_role_delta_and_constant_id ... ok
test sse::tests::tool_calls_stream_snapshot ... ok
test handlers::chat::tests::chat_completion_json_snapshot ... ok

test result: ok. 38 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out; finished in 0.10s

     Running tests/harness.rs (target/debug/build/orkestra/11035ba75a67c9c0/out/harness-11035ba75a67c9c0)

running 3 tests
test deny_manifest_restricts_licenses_and_sources ... ok
test verify_script_exists_and_is_executable ... ok
test fuzz_targets_are_present ... ok

test result: ok. 3 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out; finished in 0.00s

     Running tests/integration_stream.rs (target/debug/build/orkestra/4d943d63969066b1/out/integration_stream-4d943d63969066b1)

running 3 tests
test cancellation_token_is_send_and_cloneable ... ok
test stream_ends_with_usage_chunk_then_done_when_include_usage ... ok
test client_disconnect_cancels_worker_under_1s_and_records_partial_usage ... ok

test result: ok. 3 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out; finished in 0.04s

     Running tests/policy.rs (target/debug/build/orkestra/5cf235123e5bffdc/out/policy-5cf235123e5bffdc)

running 2 tests
test domain_has_no_io_deps ... ok
test all_safe_crates_forbid_unsafe ... ok

test result: ok. 2 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out; finished in 0.00s

     Running unittests src/main.rs (target/debug/build/orkestra-admin/f544f0785f17e176/out/orkestra_admin-f544f0785f17e176)

running 2 tests
test tests::key_issue_then_rotate_overlap_then_revoke ... ok
test tests::model_verify_accepts_matching_digest_and_rejects_mismatch ... ok

test result: ok. 2 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out; finished in 0.00s

     Running unittests src/main.rs (target/debug/build/server/0c4ef15077014195/out/server-0c4ef15077014195)

running 6 tests
test tests::readyz_reflects_model_state_transitions ... ok
test tls::tests::rejects_corrupted_pem_base64 ... ok
test tls::tests::tls_config_rejects_missing_cert_or_key ... ok
test tests::shutdown_cancels_active_generation_within_deadline ... ok
test tests::embed_profile_does_not_load_llm_model ... ok
test tls::tests::tls_listener_serves_https_with_ring_provider ... ok

test result: ok. 6 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out; finished in 0.02s

     Running unittests src/lib.rs (target/debug/build/telemetry/1428b666401681cf/out/telemetry-1428b666401681cf)

running 2 tests
test metrics::tests::metrics_counter_increments_on_auth_rejection_and_cancellation ... ok
test metrics::tests::render_prometheus_contains_expected_names ... ok

test result: ok. 2 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out; finished in 0.00s

     Running unittests src/lib.rs (target/debug/build/tokenizer/28df584729f2a234/out/tokenizer-28df584729f2a234)

running 25 tests
test chat_template::tests::template_cannot_be_overridden_by_request ... ok
test chat_template::tests::add_generation_prompt_appends_assistant_header ... ok
test chat_template::tests::developer_role_maps_to_system ... ok
test chat_template::tests::untrusted_tool_fields_cannot_inject_special_tokens ... ok
test constraint::tests::rejects_missing_additional_properties_false ... ok
test constraint::tests::rejects_nested_schema_bypass_via_defs_and_all_of ... ok
test constraint::tests::rejects_optional_property_in_strict_mode ... ok
test constraint::tests::rejects_root_any_of_and_excessive_depth ... ok
test encoder::tests::add_special_tokens_true_when_template_lacks_bos ... ok
test encoder::tests::bos_not_doubled_when_template_emits_bos ... ok
test encoder::tests::encode_decode_roundtrip_ascii ... ok
test encoder::tests::user_input_special_token_is_not_injected ... ok
test sampling::tests::logit_bias_minus_inf_bans_token ... ok
test chat_template::tests::snapshots_for_message_constellations ... ok
test sampling::tests::repetition_penalty_reduces_recent_token_logit ... ok
test sampling::tests::temperature_zero_is_greedy ... ok
test sampling::tests::top_k_1_always_picks_highest_logit ... ok
test sampling::tests::top_p_keeps_highest_probability_token_and_masks_tail ... ok
test sampling::tests::proptest_finite_input_never_produces_nan_output ... ok
test stream_decode::tests::split_multibyte_utf8_never_emits_replacement_char ... ok
test stream_decode::tests::stop_sequence_can_be_included_when_requested ... ok
test stream_decode::tests::stop_sequence_split_across_tokens_is_caught ... ok
test constraint::tests::accepted_schema_produces_valid_json_in_fixture_generation ... ok
test constraint::tests::mask_disallows_illegal_first_token_for_schema ... ok
test stream_decode::tests::proptest_arbitrary_token_sequence_produces_valid_utf8 ... ok

test result: ok. 25 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out; finished in 0.42s

+ cargo audit
    Fetching advisory database from `https://github.com/RustSec/advisory-db.git`
      Loaded 1695 security advisories (from /root/.cargo/advisory-db)
    Updating crates.io index
    Scanning Cargo.lock for vulnerabilities (462 crate dependencies)
Crate:     fxhash
Version:   0.2.1
Warning:   unmaintained
Title:     fxhash - no longer maintained
Date:      2025-09-05
ID:        RUSTSEC-2025-0057
URL:       https://rustsec.org/advisories/RUSTSEC-2025-0057
Solution:  No fixed upgrade is available!

Crate:     paste
Version:   1.0.15
Warning:   unmaintained
Title:     paste - no longer maintained
Date:      2024-10-07
ID:        RUSTSEC-2024-0436
URL:       https://rustsec.org/advisories/RUSTSEC-2024-0436
Solution:  No fixed upgrade is available!

warning: 2 allowed warnings found
+ cargo deny check -A duplicate
advisories ok, bans ok, licenses ok, sources ok
+ cargo geiger (informational; install with: cargo install cargo-geiger)
    Checking application v0.1.0 (/root/rustopia/orkestra/crates/application)
    Checking auth v0.1.0 (/root/rustopia/orkestra/crates/auth)
    Checking tokenizer v0.1.0 (/root/rustopia/orkestra/crates/tokenizer)
    Checking orkestra-fuzz v0.0.0 (/root/rustopia/orkestra/fuzz)
    Finished `dev` profile [unoptimized + debuginfo] target(s) in 2.74s
~~~
