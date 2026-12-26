package com.fdbase.mobile.core.database

import com.fdbase.mobile.core.common.ErrorRecoveryAction
import com.fdbase.mobile.core.common.HumanError
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Abstraction for scheduling background replay of queued [OutboxMutation] items once network
 * connectivity is available. Backed by Jetpack `WorkManager` in `:app`.
 */
interface OutboxSyncScheduler {
    fun scheduleReplay(serverId: String? = null)

    object NoOp : OutboxSyncScheduler {
        override fun scheduleReplay(serverId: String?) = Unit
    }
}

@Serializable
data class OutboxChatDraftPayload(
    @SerialName("conversation_id")
    val conversationId: String,
    val content: String,
    @SerialName("trigger_run")
    val triggerRun: Boolean = true,
    @SerialName("delivered_user_message_id")
    val deliveredUserMessageId: String? = null,
    @SerialName("delivered_seq")
    val deliveredSeq: Long? = null,
    @SerialName("optimistic_id")
    val optimisticId: String? = null,
)

@Serializable
data class OutboxMarkReadPayload(
    @SerialName("conversation_id")
    val conversationId: String,
    @SerialName("last_read_seq")
    val lastReadSeq: Long,
)

enum class OutboxFailureDisposition {
    RETRY,
    PERMANENT_DROP,
}

/**
 * Classifies [HumanError] outcomes during outbox replay or offline fallback:
 * - 4xx (excluding 408 Request Timeout and 429 Too Many Requests) -> [OutboxFailureDisposition.PERMANENT_DROP]
 *   so rejected payloads never spin WorkManager in an infinite battery-draining loop.
 * - 408, 429, 5xx, and transient network/timeout errors -> [OutboxFailureDisposition.RETRY].
 */
object OutboxErrorClassifier {
    private val HTTP_STATUS_DIAG_REGEX = Regex("""\bstatus[_=](\d{3})\b""", RegexOption.IGNORE_CASE)

    fun extractHttpStatus(error: HumanError): Int? =
        error.diagnostic?.let { diag ->
            HTTP_STATUS_DIAG_REGEX.find(diag)?.groupValues?.getOrNull(1)?.toIntOrNull()
        }

    fun classifyReplayFailure(error: HumanError): OutboxFailureDisposition {
        val status = extractHttpStatus(error)
        if (status != null) {
            return when {
                status == 408 || status == 429 -> OutboxFailureDisposition.RETRY
                status in 400..499 -> OutboxFailureDisposition.PERMANENT_DROP
                status >= 500 -> OutboxFailureDisposition.RETRY
                else -> OutboxFailureDisposition.RETRY
            }
        }
        return when (error.recoveryAction) {
            ErrorRecoveryAction.FIX_INPUT,
            ErrorRecoveryAction.UPGRADE_APP -> OutboxFailureDisposition.PERMANENT_DROP
            else -> OutboxFailureDisposition.RETRY
        }
    }

    fun isOfflineFallbackCandidate(error: HumanError): Boolean {
        val status = extractHttpStatus(error)
        if (status != null) {
            return status == 408
        }
        val diag = error.diagnostic?.lowercase().orEmpty()
        return error.recoveryAction == ErrorRecoveryAction.CHECK_NETWORK ||
            diag.startsWith("network_unavailable") ||
            diag.startsWith("timeout")
    }
}
