package com.fdbase.mobile.sync

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.fdbase.mobile.core.common.AppResult
import com.fdbase.mobile.core.common.FdbLogger
import com.fdbase.mobile.core.common.HumanError
import com.fdbase.mobile.core.database.OfflineCacheStore
import com.fdbase.mobile.core.database.OutboxChatDraftPayload
import com.fdbase.mobile.core.database.OutboxErrorClassifier
import com.fdbase.mobile.core.database.OutboxFailureDisposition
import com.fdbase.mobile.core.database.OutboxMarkReadPayload
import com.fdbase.mobile.core.database.OutboxMutation
import com.fdbase.mobile.core.database.OutboxMutationType
import com.fdbase.mobile.core.model.ChatMessage
import com.fdbase.mobile.core.model.ChatMessageRole
import com.fdbase.mobile.core.network.FdbNetworkJson
import com.fdbase.mobile.core.network.FdbaseApiClient
import com.fdbase.mobile.core.network.SendMessageRequest
import com.fdbase.mobile.core.network.ServerEndpoint
import com.fdbase.mobile.core.network.TriggerConversationRunRequest
import com.fdbase.mobile.di.FdbServerRegistry
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * Background Hilt WorkManager worker that drains Room `outbox_mutations` idempotently per server
 * through [FdbServerRegistry].
 *
 * Retry policy:
 * - 2xx success -> deletes mutation row from Room.
 * - 4xx permanent error (excluding 408 / 429) or orphaned/corrupt payload -> deletes mutation row
 *   to prevent infinite battery-draining retries.
 * - 5xx, 408, 429, or transient network failure -> increments `attempt_count`, records diagnostic,
 *   and returns [Result.retry].
 */
@HiltWorker
class OutboxReplayWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val offlineCacheStore: OfflineCacheStore,
    private val serverRegistry: FdbServerRegistry,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            val replayer = OutboxMutationReplayer(
                offlineCacheStore = offlineCacheStore,
                apiClient = serverRegistry.apiClient,
                hydrateServerPins = { serverId, baseUrl ->
                    serverRegistry.hydrateSpkiPinsForServer(serverId, baseUrl)
                },
            )
            val requestedServerId = inputData
                .getString(WorkManagerOutboxSyncScheduler.KEY_SERVER_ID)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            val outcome = replayer.replayPending(prioritizedServerId = requestedServerId)
            if (outcome.shouldRetry) Result.retry() else Result.success()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            FdbLogger.w(TAG, "Unexpected exception during outbox replay pass", t)
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "OutboxReplayWorker"
    }
}

internal data class OutboxReplayOutcome(
    val succeededCount: Int = 0,
    val droppedPermanentCount: Int = 0,
    val retryableFailureCount: Int = 0,
) {
    val shouldRetry: Boolean
        get() = retryableFailureCount > 0
}

internal class OutboxMutationReplayer(
    private val offlineCacheStore: OfflineCacheStore,
    private val apiClient: FdbaseApiClient,
    private val hydrateServerPins: suspend (serverId: String, baseUrl: String) -> Unit = { _, _ -> },
    private val json: Json = FdbNetworkJson.instance,
) {

    suspend fun replayPending(prioritizedServerId: String? = null): OutboxReplayOutcome {
        val allMutations = offlineCacheStore.listAllPendingOutboxMutations()
        if (allMutations.isEmpty()) {
            return OutboxReplayOutcome()
        }

        val profilesById = offlineCacheStore.listServerProfiles().associateBy { it.id }
        val orderedMutations = if (prioritizedServerId != null) {
            val primary = allMutations.filter { it.serverId == prioritizedServerId }
            val rest = allMutations.filterNot { it.serverId == prioritizedServerId }
            primary + rest
        } else {
            allMutations
        }

        val hydratedServers = HashSet<String>()
        val blockedConversations = HashSet<String>()

        var succeeded = 0
        var dropped = 0
        var retryable = 0

        for (mutation in orderedMutations) {
            val profile = profilesById[mutation.serverId]
            if (profile == null || profile.baseUrl.isBlank()) {
                FdbLogger.w(TAG, "Dropping orphaned outbox mutation ${mutation.idempotencyKey} for missing server")
                offlineCacheStore.removeOutboxMutation(mutation.idempotencyKey)
                dropped++
                continue
            }

            if (hydratedServers.add(profile.id)) {
                hydrateServerPins(profile.id, profile.baseUrl)
            }
            val endpoint = ServerEndpoint(serverId = profile.id, baseUrl = profile.baseUrl)

            when (mutation.mutationType) {
                OutboxMutationType.SEND_CHAT_DRAFT -> {
                    val payload = runCatching {
                        json.decodeFromString(OutboxChatDraftPayload.serializer(), mutation.payloadJson)
                    }.getOrNull()
                    if (payload == null || payload.conversationId.isBlank() || payload.content.isBlank()) {
                        offlineCacheStore.removeOutboxMutation(mutation.idempotencyKey)
                        dropped++
                        continue
                    }

                    val convScopeKey = "${profile.id}/${payload.conversationId}"
                    if (convScopeKey in blockedConversations) {
                        // Preserve strict per-conversation FIFO message order when an earlier draft needs retry
                        retryable++
                        continue
                    }

                    when (val stepOutcome = replayChatDraft(endpoint, mutation, payload)) {
                        StepResult.Succeeded -> succeeded++
                        StepResult.PermanentDrop -> dropped++
                        StepResult.RetryLater -> {
                            blockedConversations.add(convScopeKey)
                            retryable++
                        }
                    }
                }

                OutboxMutationType.MARK_READ -> {
                    val payload = runCatching {
                        json.decodeFromString(OutboxMarkReadPayload.serializer(), mutation.payloadJson)
                    }.getOrNull()
                    if (payload == null || payload.conversationId.isBlank() || payload.lastReadSeq <= 0L) {
                        offlineCacheStore.removeOutboxMutation(mutation.idempotencyKey)
                        dropped++
                        continue
                    }

                    when (replayMarkRead(endpoint, mutation, payload)) {
                        StepResult.Succeeded -> succeeded++
                        StepResult.PermanentDrop -> dropped++
                        StepResult.RetryLater -> retryable++
                    }
                }

                else -> {
                    offlineCacheStore.removeOutboxMutation(mutation.idempotencyKey)
                    dropped++
                }
            }
        }

        return OutboxReplayOutcome(
            succeededCount = succeeded,
            droppedPermanentCount = dropped,
            retryableFailureCount = retryable,
        )
    }

    private suspend fun replayChatDraft(
        endpoint: ServerEndpoint,
        mutation: OutboxMutation,
        payload: OutboxChatDraftPayload,
    ): StepResult {
        val sendReq = SendMessageRequest(
            content = payload.content,
            contentMd = payload.content,
            message = payload.content,
        )
        val sendResult = apiClient.sendMessage(
            endpoint = endpoint,
            conversationId = payload.conversationId,
            request = sendReq,
            idempotencyKey = mutation.idempotencyKey,
        )

        val sent = when (sendResult) {
            is AppResult.Success -> sendResult.value
            is AppResult.Failure -> return handleFailure(mutation, sendResult.error)
        }

        val deliveredMessages = mutableListOf<ChatMessage>()
        sent.userMessage?.let(deliveredMessages::add)

        if (payload.triggerRun && sent.run?.id == null) {
            val triggerResult = apiClient.triggerConversationRun(
                endpoint = endpoint,
                conversationId = payload.conversationId,
                request = TriggerConversationRunRequest(prompt = payload.content),
                idempotencyKey = "${mutation.idempotencyKey}:run",
            )
            when (triggerResult) {
                is AppResult.Success -> {
                    val triggered = triggerResult.value
                    val inlineAssistant = triggered.message?.copy(isStreaming = false)
                        ?: triggered.run
                            ?.takeIf { it.status.equals("completed", ignoreCase = true) && !it.output.isNullOrBlank() }
                            ?.let { run ->
                                ChatMessage(
                                    id = "run_${run.id.ifBlank { UUID.randomUUID().toString() }}",
                                    conversationId = payload.conversationId,
                                    role = ChatMessageRole.ASSISTANT,
                                    content = run.output.orEmpty(),
                                    seq = sent.userMessage?.seq?.takeIf { it > 0L }?.plus(1L) ?: 0L,
                                    runId = run.id,
                                    isStreaming = false,
                                )
                            }
                    inlineAssistant?.let(deliveredMessages::add)
                }

                is AppResult.Failure -> {
                    if (deliveredMessages.isNotEmpty()) {
                        offlineCacheStore.upsertMessages(endpoint.serverId, payload.conversationId, deliveredMessages)
                    }
                    return handleFailure(mutation, triggerResult.error)
                }
            }
        }

        if (deliveredMessages.isNotEmpty()) {
            offlineCacheStore.upsertMessages(endpoint.serverId, payload.conversationId, deliveredMessages)
        }
        offlineCacheStore.removeOutboxMutation(mutation.idempotencyKey)
        return StepResult.Succeeded
    }

    private suspend fun replayMarkRead(
        endpoint: ServerEndpoint,
        mutation: OutboxMutation,
        payload: OutboxMarkReadPayload,
    ): StepResult {
        return when (val res = apiClient.markConversationRead(endpoint, payload.conversationId, payload.lastReadSeq)) {
            is AppResult.Success -> {
                offlineCacheStore.removeOutboxMutation(mutation.idempotencyKey)
                StepResult.Succeeded
            }

            is AppResult.Failure -> handleFailure(mutation, res.error)
        }
    }

    private suspend fun handleFailure(
        mutation: OutboxMutation,
        error: HumanError,
    ): StepResult {
        return when (OutboxErrorClassifier.classifyReplayFailure(error)) {
            OutboxFailureDisposition.PERMANENT_DROP -> {
                FdbLogger.w(
                    TAG,
                    "Dropping non-retryable outbox mutation ${mutation.idempotencyKey} (${mutation.mutationType})",
                )
                offlineCacheStore.removeOutboxMutation(mutation.idempotencyKey)
                StepResult.PermanentDrop
            }

            OutboxFailureDisposition.RETRY -> {
                offlineCacheStore.recordOutboxFailure(
                    idempotencyKey = mutation.idempotencyKey,
                    lastError = error.diagnostic ?: "retryable_error",
                )
                StepResult.RetryLater
            }
        }
    }

    private enum class StepResult {
        Succeeded,
        PermanentDrop,
        RetryLater,
    }

    companion object {
        private const val TAG = "OutboxMutationReplayer"
    }
}
