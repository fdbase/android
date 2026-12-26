package com.fdbase.mobile.feature.chat

import androidx.compose.runtime.Immutable
import com.fdbase.mobile.core.common.HumanError
import com.fdbase.mobile.core.model.ChatMessage
import com.fdbase.mobile.core.model.ChatToolStep
import com.fdbase.mobile.core.model.ChatToolStepStatus
import com.fdbase.mobile.core.model.SseFrame
import com.fdbase.mobile.core.model.ToneIrDocument
import com.fdbase.mobile.core.network.FdbSseClient
import com.fdbase.mobile.core.network.ServerEndpoint
import com.fdbase.mobile.core.toneir.ToneIrActionStatus
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.flow.Flow

fun interface ChatEventStreamSource {
    fun streamConversationEvents(
        endpoint: ServerEndpoint,
        conversationId: String,
        initialAfterSeq: Long?,
        runId: String?,
    ): Flow<SseFrame>

    companion object {
        fun from(sseClient: FdbSseClient): ChatEventStreamSource =
            ChatEventStreamSource { endpoint, conversationId, initialAfterSeq, runId ->
                sseClient.streamConversationEvents(
                    endpoint = endpoint,
                    conversationId = conversationId,
                    initialAfterSeq = initialAfterSeq,
                    runId = runId,
                )
            }
    }
}

@Immutable
data class ChatMessageUiItem(
    val message: ChatMessage,
    val inlineToneIr: ToneIrDocument? = null,
    val isPendingOutbox: Boolean = false,
    val outboxIdempotencyKey: String? = null,
) {
    val l0ToolSummary: String?
        get() = summarizeToolStepsL0(message.toolSteps)
}

fun summarizeToolStepsL0(steps: List<ChatToolStep>): String? {
    if (steps.isEmpty()) return null
    val runningCount = steps.count { it.status == ChatToolStepStatus.RUNNING }
    val failedCount = steps.count { it.status == ChatToolStepStatus.FAILED }
    return when {
        runningCount > 0 -> "正在查阅资料（第 ${steps.size} 项）…"
        failedCount > 0 -> "已查阅 ${steps.size} 项资料，部分步骤未能完成"
        else -> "已查阅 ${steps.size} 项资料"
    }
}

/**
 * Returns `true` only when the conversation contains at least two distinct non-user senders
 * (multi-Agent or group room), preventing redundant label noise in single-Agent 1v1 chats.
 */
fun shouldShowAssistantSenderLabels(messages: List<ChatMessageUiItem>): Boolean {
    val distinctSenders = messages
        .asSequence()
        .map { it.message }
        .filter { it.role != com.fdbase.mobile.core.model.ChatMessageRole.USER }
        .mapNotNull { it.senderName?.trim()?.takeIf { name -> name.isNotEmpty() } }
        .map { it.lowercase() }
        .toSet()
    return distinctSenders.size >= 2
}

fun resolveAssistantSenderLabel(
    message: ChatMessage,
    showSenderLabels: Boolean,
): String? {
    if (!showSenderLabels || message.role == com.fdbase.mobile.core.model.ChatMessageRole.USER) {
        return null
    }
    return message.senderName?.trim()?.takeIf { it.isNotEmpty() }
}

@Immutable
data class ChatUiState(
    val conversationId: String = "",
    val title: String = "对话",
    val messages: ImmutableList<ChatMessageUiItem> = persistentListOf(),
    val composerInput: String = "",
    val isLoading: Boolean = false,
    val isSending: Boolean = false,
    val isStreaming: Boolean = false,
    val activeRunId: String? = null,
    val isOffline: Boolean = false,
    val isChatUnavailable: Boolean = false,
    val sessionRevoked: Boolean = false,
    val actionStatusByMessageId: ImmutableMap<String, ToneIrActionStatus> = persistentMapOf(),
    val error: HumanError? = null,
) {
    val canSend: Boolean
        get() = composerInput.isNotBlank() &&
            !isSending &&
            !sessionRevoked &&
            !isChatUnavailable &&
            (!isOffline || conversationId.isNotBlank())
}

sealed interface ChatEffect {
    data object SessionRevoked : ChatEffect
    data class OpenDeepLink(val uri: String) : ChatEffect
    data class OpenApprovalDetail(val approvalId: String?) : ChatEffect
}
