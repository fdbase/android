package com.fdbase.mobile.core.diagnostics

/**
 * Cross-platform deterministic redactor passing all 8 golden vectors in
 * `shared/contracts/diagnostics-redaction-golden.json` (ADR-0009).
 */
object DiagnosticsRedactor {
    private data class Rule(
        val regex: Regex,
        val replacement: String,
    )

    private val rules: List<Rule> = listOf(
        // 1. PEM private keys (multiline)
        Rule(
            regex = Regex(
                """-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----""",
            ),
            replacement = "[REDACTED_PRIVATE_KEY]",
        ),
        // 2. PostgreSQL DSN userinfo credentials
        Rule(
            regex = Regex(
                """(postgres(?:ql)?://)([^:@/\s]+):([^/\s]+)@""",
                setOf(RegexOption.IGNORE_CASE),
            ),
            replacement = "$1[REDACTED]@",
        ),
        // 3. HTTP / HTTPS URL userinfo credentials
        Rule(
            regex = Regex(
                """(https?://)([^:@/\s]+):([^/\s]+)@""",
                setOf(RegexOption.IGNORE_CASE),
            ),
            replacement = "$1[REDACTED]@",
        ),
        // 4a. Authorization Bearer token
        Rule(
            regex = Regex(
                """(Bearer\s+)[A-Za-z0-9._~+/=-]{8,}""",
                setOf(RegexOption.IGNORE_CASE),
            ),
            replacement = "$1[REDACTED]",
        ),
        // 4b. Standalone JWT
        Rule(
            regex = Regex(
                """\beyJ[A-Za-z0-9_-]{4,}\.[A-Za-z0-9_-]{4,}\.[A-Za-z0-9_-]{4,}\b""",
            ),
            replacement = "[REDACTED_JWT]",
        ),
        // 5. API keys (sk-, fdb_, ghp_, github_pat_, gho_, AKIA)
        Rule(
            regex = Regex(
                """\b(?:sk-[A-Za-z0-9_-]{12,}|fdb_[A-Za-z0-9_-]{12,}|ghp_[A-Za-z0-9]{16,}|github_pat_[A-Za-z0-9_]{16,}|gho_[A-Za-z0-9]{16,}|AKIA[0-9A-Z]{16})\b""",
            ),
            replacement = "[REDACTED_KEY]",
        ),
        // 6. Vault enc:v1: ciphertext
        Rule(
            regex = Regex("""enc:v1:[A-Za-z0-9+/=._:-]+"""),
            replacement = "enc:v1:[REDACTED]",
        ),
        // 7. JSON secret fields
        Rule(
            regex = Regex(
                """("(?:password|passwd|secret|token|access_token|refresh_token|api_key|apikey|authorization|cookie|private_key|client_secret)"\s*:\s*")([^"\\]*(?:\\.[^"\\]*)*)(")""",
                setOf(RegexOption.IGNORE_CASE),
            ),
            replacement = "$1[REDACTED]$3",
        ),
        // 8a. macOS / Unix home paths
        Rule(
            regex = Regex("""/Users/[^/\s"'`]+/"""),
            replacement = "/Users/[REDACTED]/",
        ),
        // 8b. Windows home paths
        Rule(
            regex = Regex("""([A-Za-z]:\\Users\\)[^\\\s"'`]+(\\)"""),
            replacement = "$1[REDACTED]$2",
        ),
    )

    fun redact(input: String): String {
        if (input.isEmpty()) return input
        var output = input
        for (rule in rules) {
            output = rule.regex.replace(output, rule.replacement)
        }
        return output
    }
}
