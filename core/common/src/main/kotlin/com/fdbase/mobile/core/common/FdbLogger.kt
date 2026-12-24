package com.fdbase.mobile.core.common

enum class FdbLogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR,
}

fun interface FdbLogSink {
    fun write(level: FdbLogLevel, tag: String, message: String)
}

/**
 * Centralized redacting logger. All business and core modules MUST log through [FdbLogger]
 * instead of raw `android.util.Log` or `println`, ensuring tokens, cookies, pair codes,
 * and private keys can never leak into logs or diagnostic exports.
 */
object FdbLogger {
    @Volatile
    private var sink: FdbLogSink = FdbLogSink { _, _, _ -> }

    private val bearerRegex = Regex(
        pattern = """(?i)(authorization\s*[:=]\s*bearer\s+|bearer\s+)[^\s,;'"}\]]+""",
    )
    private val fdbTokenRegex = Regex(
        pattern = """\bfdb_[A-Za-z0-9._-]{6,}\b""",
    )
    private val jwtRegex = Regex(
        pattern = """\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b""",
    )
    private val cookieHeaderRegex = Regex(
        pattern = """(?i)\b((?:set-)?cookie\s*[:=]\s*)[^\r\n]+""",
    )
    private val sessionCookieRegex = Regex(
        pattern = """(?i)\b(fdbase_session\s*=\s*)[^;\s,'"]+""",
    )
    private val keyValueSecretRegex = Regex(
        pattern = """(?i)(\b(?:password|passwd|secret|token|access_token|refresh_token|desktop_token|api_key|apikey|code_verifier|pair_code|code)\b\s*[:=]\s*["']?)([^\s,&;"'}\]]+)""",
    )
    private val pemKeyRegex = Regex(
        pattern = """-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----""",
    )

    fun installSink(newSink: FdbLogSink) {
        sink = newSink
    }

    fun resetSink() {
        sink = FdbLogSink { _, _, _ -> }
    }

    fun redact(input: String): String {
        if (input.isEmpty()) return input
        var out = pemKeyRegex.replace(input, "[REDACTED_PRIVATE_KEY]")
        out = cookieHeaderRegex.replace(out) { "${it.groupValues[1]}[REDACTED]" }
        out = sessionCookieRegex.replace(out) { "${it.groupValues[1]}[REDACTED]" }
        out = bearerRegex.replace(out) { "${it.groupValues[1]}[REDACTED]" }
        out = fdbTokenRegex.replace(out, "fdb_[REDACTED]")
        out = jwtRegex.replace(out, "[REDACTED_JWT]")
        out = keyValueSecretRegex.replace(out) { "${it.groupValues[1]}[REDACTED]" }
        return out
    }

    fun d(tag: String, message: String) {
        sink.write(FdbLogLevel.DEBUG, tag, redact(message))
    }

    fun i(tag: String, message: String) {
        sink.write(FdbLogLevel.INFO, tag, redact(message))
    }

    fun w(tag: String, message: String, throwable: Throwable? = null) {
        val full = formatWithThrowable(message, throwable)
        sink.write(FdbLogLevel.WARN, tag, redact(full))
    }

    fun e(tag: String, message: String, throwable: Throwable? = null) {
        val full = formatWithThrowable(message, throwable)
        sink.write(FdbLogLevel.ERROR, tag, redact(full))
    }

    private fun formatWithThrowable(message: String, throwable: Throwable?): String {
        if (throwable == null) return message
        val causeName = throwable::class.simpleName ?: "Throwable"
        val detail = throwable.message?.take(240).orEmpty()
        return if (detail.isBlank()) "$message ($causeName)" else "$message ($causeName: $detail)"
    }
}
