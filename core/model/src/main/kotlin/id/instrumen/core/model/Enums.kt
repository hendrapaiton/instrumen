package id.instrumen.core.model

/** Mode autentikasi profil (`02` §3.1, `01` §2). */
enum class AuthMode { API_KEY, JWT, BOTH }

/** Jenis kredensial tersimpan (`02` §3.2). */
enum class CredentialKind { API_KEY, JWT_ACCESS, JWT_REFRESH }

/** Status kredensial (`02` §3.2). */
enum class CredentialStatus { ACTIVE, INVALID, EXPIRED, REVOKED, LOGGED_OUT }

/** Kesehatan profil terakhir (`02` §3.1). */
enum class HealthStatus { UNKNOWN, OK, UNREACHABLE, DEGRADED }

/** Role pesan (`02` §3.5). */
enum class MessageRole { SYSTEM, DEVELOPER, USER, ASSISTANT, TOOL }

/** Status pesan (`02` §3.5). */
enum class MessageStatus { COMPLETE, STREAMING, PENDING, ERROR, CANCELLED, INTERRUPTED }

/** Alasan selesai yang disimpan lokal (`02` §3.5/§3.12). */
enum class LocalFinishReason { STOP, LENGTH, TOOL_CALLS, CANCELLED, UNKNOWN }

/** Status tool call (`02` §3.7). */
enum class ToolCallStatus { STREAMING, RECEIVED, INVALID, APPROVED, REJECTED, EXECUTED, FAILED }

/** Jenis request usage (`02` §3.8). */
enum class RequestKind {
    CHAT_JSON,
    CHAT_STREAM,
    COMPLETIONS_JSON,
    COMPLETIONS_STREAM,
    RESPONSES_JSON,
    RESPONSES_STREAM,
    EMBEDDINGS
}

/** Status record Responses lokal (`02` §3.10). */
enum class ResponseRecordStatus { IN_PROGRESS, COMPLETED, CANCELLED, FAILED, EXPIRED }

/** Status completion run lokal (`02` §3.12). */
enum class CompletionRunStatus { COMPLETE, ERROR, CANCELLED, INTERRUPTED }
