package com.fdbase.mobile.feature.chat

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fdbase.mobile.core.common.AppResult
import com.fdbase.mobile.core.common.ErrorCause
import com.fdbase.mobile.core.common.ErrorRecoveryAction
import com.fdbase.mobile.core.common.FdbLogger
import com.fdbase.mobile.core.common.HumanError
import com.fdbase.mobile.core.common.HumanErrorPresenter
import com.fdbase.mobile.core.database.OfflineCacheStore
import com.fdbase.mobile.core.database.OutboxChatDraftPayload
import com.fdbase.mobile.core.database.OutboxErrorClassifier
import com.fdbase.mobile.core.database.OutboxFailureDisposition
import com.fdbase.mobile.core.database.OutboxMarkReadPayload
import com.fdbase.mobile.core.database.OutboxMutation
import com.fdbase.mobile.core.database.OutboxMutationType
import com.fdbase.mobile.core.database.OutboxSyncScheduler
import com.fdbase.mobile.core.model.ChatMessage
import com.fdbase.mobile.core.model.ChatMessageRole
import com.fdbase.mobile.core.model.ChatToolStep
import com.fdbase.mobile.core.model.ChatToolStepStatus
import com.fdbase.mobile.core.model.SseFrame
import com.fdbase.mobile.core.model.ToneIrDocument
import com.fdbase.mobile.core.network.ActiveServerSessionProvider
import com.fdbase.mobile.core.network.CreateConversationRequest
import com.fdbase.mobile.core.network.FdbNetworkJson
import com.fdbase.mobile.core.network.FdbSseClient
import com.fdbase.mobile.core.network.FdbSseClientProvider
import com.fdbase.mobile.core.network.FdbaseApiClient
import com.fdbase.mobile.core.network.SendMessageRequest
import com.fdbase.mobile.core.network.ServerEndpoint
import com.fdbase.mobile.core.network.ToneIrActionExecutor
import com.fdbase.mobile.core.network.ToneIrActionOutcome
import com.fdbase.mobile.core.network.TriggerConversationRunRequest
import com.fdbase.mobile.core.toneir.DefaultToneIrValidator
import com.fdbase.mobile.core.toneir.ToneIrActionStatus
import com.fdbase.mobile.core.toneir.ToneIrParseResult
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
class ChatViewModel internal constructor(
    private val savedStateHandle: SavedStateHandle,
    private val endpoint: ServerEndpoint,
    initialConversationId: String,
    private val apiClient: FdbaseApiClient,
    private val eventStreamSource: ChatEventStreamSource,
    private val offlineCacheStore: OfflineCacheStore,
    private val outboxSyncScheduler: OutboxSyncScheduler,
    private val initialTitle: String,
    private val json: Json,
    private val actionExecutor: ToneIrActionExecutor,
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {

    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        activeServerProvider: ActiveServerSessionProvider,
        apiClient: FdbaseApiClient,
        sseClientProvider: FdbSseClientProvider,
        offlineCacheStore: OfflineCacheStore,
        outboxSyncScheduler: OutboxSyncScheduler,
    ) : this(
        savedStateHandle = savedStateHandle,
        endpoint = resolveEndpoint(savedStateHandle, activeServerProvider),
        initialConversationId = savedStateHandle.get<String>(KEY_CONVERSATION_ID).orEmpty(),
        apiClient = apiClient,
        eventStreamSource = ChatEventStreamSource.from(
            sseClientProvider.sseClientFor(resolveEndpoint(savedStateHandle, activeServerProvider).baseUrl),
        ),
        offlineCacheStore = offlineCacheStore,
        outboxSyncScheduler = outboxSyncScheduler,
        initialTitle = "对话",
        json = FdbNetworkJson.instance,
        actionExecutor = ToneIrActionExecutor(apiClient, FdbNetworkJson.instance),
    )

    constructor(
        endpoint: ServerEndpoint,
        conversationId: String,
        apiClient: FdbaseApiClient,
        eventStreamSource: ChatEventStreamSource,
        offlineCacheStore: OfflineCacheStore,
        initialTitle: String = "对话",
        json: Json = FdbNetworkJson.instance,
        actionExecutor: ToneIrActionExecutor = ToneIrActionExecutor(apiClient, json),
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
        outboxSyncScheduler: OutboxSyncScheduler = OutboxSyncScheduler.NoOp,
        clockEpochMs: () -> Long = { System.currentTimeMillis() },
    ) : this(
        savedStateHandle = savedStateHandle,
        endpoint = endpoint,
        initialConversationId = conversationId,
        apiClient = apiClient,
        eventStreamSource = eventStreamSource,
        offlineCacheStore = offlineCacheStore,
        outboxSyncScheduler = outboxSyncScheduler,
        initialTitle = initialTitle,
        json = json,
        actionExecutor = actionExecutor,
        clockEpochMs = clockEpochMs,
    )

    private var conversationId: String = initialConversationId

    private val _uiState = MutableStateFlow(
        ChatUiState(
            conversationId = initialConversationId,
            title = initialTitle,
        ),
    )
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private val _effects = Channel<ChatEffect>(Channel.BUFFERED)
    val effects: Flow<ChatEffect> = _effects.receiveAsFlow()

    private var sseJob: Job? = null
    private var cacheObserveJob: Job? = null
    private var observedConversationId: String? = null
    private var lastSeq: Long? = null
    private var lastMarkedReadSeq: Long = 0L

    init {
        if (initialConversationId.isNotBlank()) {
            startObservingConversationCache(initialConversationId)
        }
    }

    fun bindConversation(targetConversationId: String) {
        val clean = targetConversationId.trim()
        if (clean.isEmpty()) {
            loadMessages()
            return
        }
        val changed = clean != conversationId
        if (changed) {
            disconnectStream()
            conversationId = clean
            savedStateHandle[KEY_CONVERSATION_ID] = clean
            lastSeq = null
            lastMarkedReadSeq = 0L
            _uiState.update {
                ChatUiState(
                    conversationId = clean,
                    title = initialTitle,
                )
            }
        }
        startObservingConversationCache(clean)
        loadMessages()
    }

    fun loadMessages() {
        viewModelScope.launch {
            if (conversationId.isBlank()) {
                val resolved = resolveOrCreateConversation()
                if (resolved == null) return@launch
                conversationId = resolved.id
                savedStateHandle[KEY_CONVERSATION_ID] = resolved.id
                _uiState.update {
                    it.copy(
                        conversationId = resolved.id,
                        title = resolved.title.ifBlank { it.title },
                    )
                }
            }
            startObservingConversationCache(conversationId)
            val cachedTitle = if (_uiState.value.title == "对话") {
                offlineCacheStore.readConversations(endpoint.serverId)
                    .firstOrNull { it.id == conversationId }
                    ?.title
                    ?.takeIf { it.isNotBlank() }
            } else {
                null
            }
            _uiState.update {
                it.copy(
                    conversationId = conversationId,
                    title = cachedTitle ?: it.title,
                    isLoading = true,
                    error = null,
                )
            }
            when (val result = apiClient.listMessages(endpoint, conversationId)) {
                is AppResult.Success -> {
                    val messages = result.value
                    lastSeq = messages.mapNotNull { it.seq }.maxOrNull() ?: lastSeq
                    offlineCacheStore.cacheMessages(endpoint.serverId, conversationId, messages)
                    val pendingDrafts = readPendingDraftItemsForConversation(conversationId)
                    val combinedItems = mergeMessagesWithPendingDrafts(messages, pendingDrafts)
                    _uiState.update {
                        it.copy(
                            messages = combinedItems.toImmutableList(),
                            isLoading = false,
                            isOffline = false,
                            isChatUnavailable = false,
                            error = null,
                        )
                    }
                    if (pendingDrafts.isNotEmpty()) {
                        outboxSyncScheduler.scheduleReplay(endpoint.serverId)
                    }
                    markLatestReadIfNeeded(lastSeq)
                }

                is AppResult.Failure -> {
                    val err = result.error
                    if (err.recoveryAction == ErrorRecoveryAction.SIGN_IN_AGAIN) {
                        _uiState.update { it.copy(isLoading = false, sessionRevoked = true, error = err) }
                        _effects.send(ChatEffect.SessionRevoked)
                        return@launch
                    }
                    if (isPluginUnavailableError(err)) {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isOffline = false,
                                isChatUnavailable = true,
                                error = null,
                            )
                        }
                        return@launch
                    }
                    val cached = offlineCacheStore.readMessages(endpoint.serverId, conversationId)
                    val pendingDrafts = readPendingDraftItemsForConversation(conversationId)
                    val combinedItems = mergeMessagesWithPendingDrafts(cached, pendingDrafts)
                    _uiState.update {
                        it.copy(
                            messages = combinedItems.toImmutableList(),
                            isLoading = false,
                            isOffline = true,
                            error = if (combinedItems.isNotEmpty()) null else err,
                        )
                    }
                }
            }
        }
    }

    fun onComposerInputChanged(value: String) {
        _uiState.update { it.copy(composerInput = value, error = null) }
    }

    fun sendMessage() {
        val currentState = _uiState.value
        val trimmed = currentState.composerInput.trim()
        if (trimmed.isEmpty() || currentState.isSending || currentState.sessionRevoked || currentState.isChatUnavailable) {
            return
        }
        if (currentState.isOffline && conversationId.isBlank()) {
            return
        }

        val idempotencyKey = "chat_draft_${UUID.randomUUID()}"
        val optimisticId = "outbox_$idempotencyKey"
        val optimisticMessage = ChatMessage(
            id = optimisticId,
            conversationId = conversationId,
            role = ChatMessageRole.USER,
            content = trimmed,
        )

        viewModelScope.launch {
            _uiState.update { state ->
                state.copy(
                    composerInput = "",
                    isSending = true,
                    error = null,
                    messages = (state.messages + ChatMessageUiItem(optimisticMessage)).toImmutableList(),
                )
            }

            val request = SendMessageRequest(content = trimmed, contentMd = trimmed, message = trimmed)
            when (val result = apiClient.sendMessage(endpoint, conversationId, request, idempotencyKey = idempotencyKey)) {
                is AppResult.Success -> {
                    val response = result.value
                    val serverUserMsg = response.userMessage
                    val inlineRunId = response.run?.id
                    val updatedTitle = response.conversation?.title?.takeIf { it.isNotBlank() }
                    val seqAfterSend = response.lastSeq ?: serverUserMsg?.seq
                    if (seqAfterSend != null && (lastSeq == null || seqAfterSend > (lastSeq ?: Long.MIN_VALUE))) {
                        lastSeq = seqAfterSend
                    }

                    _uiState.update { state ->
                        val replaced = if (serverUserMsg != null) {
                            state.messages.map { item ->
                                if (item.message.id == optimisticId) {
                                    item.copy(
                                        message = serverUserMsg,
                                        isPendingOutbox = false,
                                        outboxIdempotencyKey = null,
                                    )
                                } else {
                                    item
                                }
                            }
                        } else {
                            state.messages
                        }
                        state.copy(
                            title = updatedTitle ?: state.title,
                            messages = replaced.toImmutableList(),
                            isSending = false,
                            isOffline = false,
                            isStreaming = inlineRunId != null,
                            activeRunId = inlineRunId,
                        )
                    }

                    if (serverUserMsg != null && conversationId.isNotBlank() && endpoint.serverId.isNotBlank()) {
                        offlineCacheStore.upsertMessages(endpoint.serverId, conversationId, listOf(serverUserMsg))
                    }

                    if (inlineRunId != null) {
                        startSseStream(runId = inlineRunId)
                    } else {
                        triggerRunAfterMessage(prompt = trimmed, idempotencyKey = "$idempotencyKey:run")
                    }
                }

                is AppResult.Failure -> {
                    val err = result.error
                    if (err.recoveryAction == ErrorRecoveryAction.SIGN_IN_AGAIN) {
                        _uiState.update { it.copy(isSending = false, sessionRevoked = true, error = err) }
                        _effects.send(ChatEffect.SessionRevoked)
                    } else if (isPluginUnavailableError(err)) {
                        _uiState.update { state ->
                            state.copy(
                                isSending = false,
                                isChatUnavailable = true,
                                composerInput = trimmed,
                                messages = state.messages.filterNot { it.message.id == optimisticId }.toImmutableList(),
                                error = null,
                            )
                        }
                    } else if (conversationId.isNotBlank() && OutboxErrorClassifier.isOfflineFallbackCandidate(err)) {
                        enqueueOfflineChatDraft(
                            idempotencyKey = idempotencyKey,
                            optimisticMessage = optimisticMessage,
                            content = trimmed,
                            alreadyAppended = true,
                        )
                    } else {
                        _uiState.update { state ->
                            state.copy(
                                isSending = false,
                                composerInput = trimmed,
                                messages = state.messages.filterNot { it.message.id == optimisticId }.toImmutableList(),
                                error = err,
                            )
                        }
                    }
                }
            }
        }
    }

    private suspend fun enqueueOfflineChatDraft(
        idempotencyKey: String,
        optimisticMessage: ChatMessage,
        content: String,
        alreadyAppended: Boolean,
    ) {
        val payloadJson = json.encodeToString(
            OutboxChatDraftPayload.serializer(),
            OutboxChatDraftPayload(
                conversationId = conversationId,
                content = content,
                triggerRun = true,
            ),
        )
        offlineCacheStore.enqueueOutboxMutation(
            OutboxMutation(
                idempotencyKey = idempotencyKey,
                serverId = endpoint.serverId,
                mutationType = OutboxMutationType.SEND_CHAT_DRAFT,
                payloadJson = payloadJson,
                createdAtEpochMs = clockEpochMs(),
            ),
        )
        val pendingItem = ChatMessageUiItem(
            message = optimisticMessage,
            isPendingOutbox = true,
            outboxIdempotencyKey = idempotencyKey,
        )
        _uiState.update { state ->
            val nextMessages = if (alreadyAppended) {
                state.messages.map { item ->
                    if (item.message.id == optimisticMessage.id) pendingItem else item
                }
            } else {
                state.messages + pendingItem
            }
            state.copy(
                composerInput = "",
                isSending = false,
                isOffline = true,
                error = null,
                messages = nextMessages.toImmutableList(),
            )
        }
        outboxSyncScheduler.scheduleReplay(endpoint.serverId)
    }

    private data class PendingDraftEntry(
        val uiItem: ChatMessageUiItem,
        val deliveredUserMessageId: String?,
    )

    private fun startObservingConversationCache(targetConversationId: String) {
        if (endpoint.serverId.isBlank() || targetConversationId.isBlank()) return
        if (observedConversationId == targetConversationId && cacheObserveJob?.isActive == true) return
        cacheObserveJob?.cancel()
        observedConversationId = targetConversationId
        var hasReceivedInitialSnapshot = false
        var hadPendingDrafts = false
        var lastCachedIds: Set<String> = emptySet()
        cacheObserveJob = viewModelScope.launch {
            combine(
                offlineCacheStore.observeMessages(endpoint.serverId, targetConversationId),
                offlineCacheStore.observePendingOutboxMutations(endpoint.serverId),
            ) { cachedMessages, pendingMutations ->
                cachedMessages to extractPendingDrafts(targetConversationId, pendingMutations)
            }.collect { (cachedMessages, pendingDrafts) ->
                if (targetConversationId != conversationId) return@collect
                val cachedMaxSeq = cachedMessages.mapNotNull { it.seq }.maxOrNull()
                if (cachedMaxSeq != null && (lastSeq == null || cachedMaxSeq > (lastSeq ?: Long.MIN_VALUE))) {
                    lastSeq = cachedMaxSeq
                }
                val cachedIds = cachedMessages.mapTo(HashSet()) { it.id }
                val hasNewCachedMessages = hasReceivedInitialSnapshot &&
                    cachedIds.isNotEmpty() &&
                    cachedIds != lastCachedIds
                val outboxDrained = hadPendingDrafts && pendingDrafts.isEmpty()
                hasReceivedInitialSnapshot = true
                hadPendingDrafts = pendingDrafts.isNotEmpty()
                lastCachedIds = cachedIds

                _uiState.update { state ->
                    if (state.conversationId != targetConversationId) return@update state
                    val existingInlineToneIrById = state.messages
                        .mapNotNull { item -> item.inlineToneIr?.let { item.message.id to it } }
                        .toMap()
                    val mergedFromCache = mergeMessagesWithPendingDrafts(cachedMessages, pendingDrafts)
                        .map { item ->
                            val preservedIr = existingInlineToneIrById[item.message.id]
                            if (preservedIr != null && item.inlineToneIr == null) {
                                item.copy(inlineToneIr = preservedIr)
                            } else {
                                item
                            }
                        }
                    val mergedIds = mergedFromCache.mapTo(HashSet()) { it.message.id }
                    val preservedEphemeral = if (state.isStreaming || state.isSending) {
                        state.messages.filter { item ->
                            item.message.id !in mergedIds && (
                                item.message.isStreaming ||
                                    (state.isSending && !item.isPendingOutbox && item.message.id.startsWith("outbox_"))
                                )
                        }
                    } else {
                        emptyList()
                    }

                    val nextMessages = if (
                        mergedFromCache.isEmpty() &&
                        pendingDrafts.isEmpty() &&
                        !hasNewCachedMessages &&
                        !outboxDrained &&
                        state.messages.isNotEmpty()
                    ) {
                        state.messages
                    } else {
                        mergedFromCache + preservedEphemeral
                    }

                    val clearStaleOfflineBanner =
                        state.isOffline && pendingDrafts.isEmpty() && (outboxDrained || hasNewCachedMessages)
                    state.copy(
                        messages = nextMessages.toImmutableList(),
                        isOffline = if (clearStaleOfflineBanner) false else state.isOffline,
                        error = if (clearStaleOfflineBanner) null else state.error,
                    )
                }
            }
        }
    }

    private suspend fun readPendingDraftItemsForConversation(convId: String): List<PendingDraftEntry> {
        if (endpoint.serverId.isBlank() || convId.isBlank()) return emptyList()
        return extractPendingDrafts(convId, offlineCacheStore.listPendingOutboxMutations(endpoint.serverId))
    }

    private fun extractPendingDrafts(
        convId: String,
        mutations: List<OutboxMutation>,
    ): List<PendingDraftEntry> = mutations
        .filter { it.mutationType == OutboxMutationType.SEND_CHAT_DRAFT }
        .mapNotNull { mutation ->
            val payload = runCatching {
                json.decodeFromString(OutboxChatDraftPayload.serializer(), mutation.payloadJson)
            }.getOrNull() ?: return@mapNotNull null
            if (payload.conversationId != convId || payload.content.isBlank()) {
                return@mapNotNull null
            }
            PendingDraftEntry(
                uiItem = ChatMessageUiItem(
                    message = ChatMessage(
                        id = "outbox_${mutation.idempotencyKey}",
                        conversationId = convId,
                        role = ChatMessageRole.USER,
                        content = payload.content,
                    ),
                    isPendingOutbox = true,
                    outboxIdempotencyKey = mutation.idempotencyKey,
                ),
                deliveredUserMessageId = payload.deliveredUserMessageId?.takeIf { it.isNotBlank() },
            )
        }

    private fun mergeMessagesWithPendingDrafts(
        baseMessages: List<ChatMessage>,
        pendingDrafts: List<PendingDraftEntry>,
    ): List<ChatMessageUiItem> {
        val baseItems = baseMessages.map { msg -> ChatMessageUiItem(message = msg) }
        if (pendingDrafts.isEmpty()) return baseItems
        val existingIds = baseItems.mapTo(HashSet()) { it.message.id }
        val nonDuplicateDrafts = pendingDrafts
            .filterNot { draft ->
                draft.uiItem.message.id in existingIds ||
                    (draft.deliveredUserMessageId != null && draft.deliveredUserMessageId in existingIds)
            }
            .map { it.uiItem }
        return baseItems + nonDuplicateDrafts
    }

    private suspend fun triggerRunAfterMessage(
        prompt: String,
        idempotencyKey: String? = null,
    ) {
        when (
            val triggerRes = apiClient.triggerConversationRun(
                endpoint = endpoint,
                conversationId = conversationId,
                request = TriggerConversationRunRequest(prompt = prompt),
                idempotencyKey = idempotencyKey,
            )
        ) {
            is AppResult.Success -> {
                val triggered = triggerRes.value
                val runId = triggered.run?.id
                val assistantMsg = triggered.message
                val isCompleted = triggered.run?.status?.equals("completed", ignoreCase = true) == true ||
                    (assistantMsg != null && !assistantMsg.isStreaming && assistantMsg.content.isNotBlank())

                if (isCompleted) {
                    val fallbackSeq = lastSeq?.takeIf { it > 0L }?.plus(1L) ?: 0L
                    val resolvedAssistant = assistantMsg?.copy(isStreaming = false)
                        ?: triggered.run?.output?.takeIf { it.isNotBlank() }?.let { out ->
                            ChatMessage(
                                id = "run_${runId ?: UUID.randomUUID()}",
                                conversationId = conversationId,
                                role = ChatMessageRole.ASSISTANT,
                                content = out,
                                seq = fallbackSeq,
                                runId = runId,
                                isStreaming = false,
                            )
                        }
                    if (resolvedAssistant != null) {
                        val resolvedSeq = resolvedAssistant.seq
                        if (resolvedSeq != null && resolvedSeq > 0L && (lastSeq == null || resolvedSeq > (lastSeq ?: Long.MIN_VALUE))) {
                            lastSeq = resolvedSeq
                        }
                        _uiState.update { state ->
                            state.copy(
                                messages = (state.messages + ChatMessageUiItem(resolvedAssistant)).toImmutableList(),
                                isStreaming = false,
                                activeRunId = null,
                            )
                        }
                        offlineCacheStore.cacheMessages(
                            endpoint.serverId,
                            conversationId,
                            _uiState.value.messages.filterNot { it.isPendingOutbox }.map { it.message },
                        )
                    }
                } else {
                    startSseStream(runId = runId)
                }
            }

            is AppResult.Failure -> {
                val err = triggerRes.error
                when {
                    err.recoveryAction == ErrorRecoveryAction.SIGN_IN_AGAIN -> {
                        _uiState.update { it.copy(isStreaming = false, sessionRevoked = true, error = err) }
                        _effects.send(ChatEffect.SessionRevoked)
                    }

                    isPluginUnavailableError(err) -> {
                        _uiState.update { it.copy(isStreaming = false, isChatUnavailable = true, error = null) }
                    }

                    else -> {
                        _uiState.update { it.copy(isStreaming = false, activeRunId = null, error = err) }
                    }
                }
            }
        }
    }

    fun startSseStream(runId: String? = _uiState.value.activeRunId) {
        sseJob?.cancel()
        sseJob = viewModelScope.launch {
            _uiState.update { it.copy(isStreaming = true, activeRunId = runId ?: it.activeRunId) }
            try {
                eventStreamSource.streamConversationEvents(
                    endpoint = endpoint,
                    conversationId = conversationId,
                    initialAfterSeq = lastSeq,
                    runId = runId,
                ).collect { frame ->
                    handleSseFrame(frame)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                FdbLogger.w(TAG, "Chat SSE collector terminated unexpectedly", t)
                _uiState.update {
                    it.copy(
                        isStreaming = false,
                        error = HumanErrorPresenter.present(ErrorCause.NetworkUnavailable("sse_error")),
                    )
                }
            }
        }
    }

    fun stopRun() {
        val currentStreaming = _uiState.value.isStreaming
        val runIdToCancel = _uiState.value.activeRunId
        sseJob?.cancel()
        sseJob = null
        viewModelScope.launch {
            if (currentStreaming) {
                apiClient.stopConversation(endpoint, conversationId)
                if (!runIdToCancel.isNullOrBlank()) {
                    apiClient.cancelAgentRun(endpoint, runIdToCancel, reason = "user_canceled")
                }
            }
            finalizeStreamingAssistantMessage()
        }
    }

    fun onOpenDeepLink(uri: String) {
        viewModelScope.launch {
            _effects.send(ChatEffect.OpenDeepLink(uri))
        }
    }

    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    fun disconnectStream() {
        sseJob?.cancel()
        sseJob = null
    }

    override fun onCleared() {
        cacheObserveJob?.cancel()
        cacheObserveJob = null
        disconnectStream()
        super.onCleared()
    }

    private suspend fun handleSseFrame(frame: SseFrame) {
        frame.seq?.let { seq ->
            if (lastSeq == null || seq > (lastSeq ?: Long.MIN_VALUE)) {
                lastSeq = seq
            }
        }
        val event = frame.event.trim().lowercase()
        val payloadObj = parseJsonObject(frame.data)
        // Real fdbased wraps SSE payloads in {"seq":N,"type":"...","data":{...,"payload":{...}}}
        val dataObj = (payloadObj?.get("data") as? JsonObject) ?: payloadObj
        val nestedPayload = dataObj?.get("payload") as? JsonObject

        // Ignore replayed frames from older runs when tracking a specific active run
        val activeRunId = _uiState.value.activeRunId
        val frameRunId = extractString(dataObj, "run_id") ?: extractString(payloadObj, "run_id")
        if (activeRunId != null && frameRunId != null && frameRunId != activeRunId &&
            event !in FdbSseClient.TERMINAL_EVENTS
        ) {
            return
        }

        when (event) {
            FdbSseClient.EVENT_PLUGIN_UNAVAILABLE -> {
                sseJob?.cancel()
                sseJob = null
                finalizeStreamingAssistantMessage()
                _uiState.update {
                    it.copy(
                        isChatUnavailable = true,
                        isStreaming = false,
                        activeRunId = null,
                        error = null,
                    )
                }
            }

            FdbSseClient.EVENT_AUTH_REVOKED,
            FdbSseClient.EVENT_SESSION_REVOKED,
            FdbSseClient.EVENT_KILL_SWITCH -> {
                sseJob?.cancel()
                sseJob = null
                finalizeStreamingAssistantMessage()
                _uiState.update {
                    it.copy(
                        sessionRevoked = true,
                        isStreaming = false,
                        activeRunId = null,
                        error = HumanError(
                            title = "登录状态已失效",
                            message = "为保障数据安全，实时连接已停止，请重新登录。",
                            recoveryAction = ErrorRecoveryAction.SIGN_IN_AGAIN,
                        ),
                    )
                }
                _effects.send(ChatEffect.SessionRevoked)
            }

            "text_delta", "content_delta", "delta", "message_delta", "message" -> {
                val delta = extractString(dataObj, "delta", "text", "content")
                    ?: extractString(payloadObj, "delta", "text", "content")
                    ?: frame.data.takeIf { !it.trim().startsWith("{") && it.isNotEmpty() }
                    ?: return
                val runId = extractString(dataObj, "run_id") ?: extractString(payloadObj, "run_id")
                val senderName = extractSenderName(dataObj, payloadObj)
                updateOrCreateStreamingAssistant(runId) { item ->
                    item.copy(
                        message = item.message.copy(
                            content = item.message.content + delta,
                            senderName = senderName ?: item.message.senderName,
                            isStreaming = true,
                        ),
                    )
                }
            }

            "message.created" -> {
                val msgObj = dataObj ?: return
                val senderType = (extractString(msgObj, "role", "sender_type") ?: "").lowercase()
                val content = extractString(msgObj, "content", "content_md") ?: return
                if (senderType == "assistant" || senderType == "agent") {
                    val runId = extractString(msgObj, "run_id")
                    val serverMsgId = extractString(msgObj, "id")
                    val senderName = extractSenderName(msgObj, payloadObj)
                    val msgStatus = extractString(msgObj, "status")?.lowercase()
                    val isComplete = msgStatus == "complete" || msgStatus == "completed"
                    updateOrCreateStreamingAssistant(runId) { item ->
                        item.copy(
                            message = item.message.copy(
                                id = serverMsgId ?: item.message.id,
                                content = if (item.message.content.isBlank() || isComplete) content else item.message.content,
                                senderName = senderName ?: item.message.senderName,
                                isStreaming = !isComplete,
                            ),
                        )
                    }
                    if (isComplete) {
                        finalizeStreamingAssistantMessage()
                        sseJob?.cancel()
                        sseJob = null
                        offlineCacheStore.cacheMessages(
                            endpoint.serverId,
                            conversationId,
                            _uiState.value.messages.filterNot { it.isPendingOutbox }.map { it.message },
                        )
                        markLatestReadIfNeeded(lastSeq)
                    }
                }
            }

            "thinking_delta", "reasoning_delta" -> {
                val delta = extractString(dataObj, "delta", "thinking", "text")
                    ?: extractString(payloadObj, "delta", "thinking", "text")
                    ?: return
                val runId = extractString(dataObj, "run_id") ?: extractString(payloadObj, "run_id")
                updateOrCreateStreamingAssistant(runId) { item ->
                    item.copy(
                        message = item.message.copy(
                            thinking = (item.message.thinking.orEmpty()) + delta,
                            isStreaming = true,
                        ),
                    )
                }
            }

            "tool_start", "tool_call" -> {
                val stepId = extractString(dataObj, "step_id", "tool_call_id", "id")
                    ?: extractString(payloadObj, "step_id", "tool_call_id", "id")
                    ?: "tool_${UUID.randomUUID()}"
                val toolName = extractString(dataObj, "tool_name", "name")
                    ?: extractString(payloadObj, "tool_name", "name")
                    ?: "tool"
                val humanSummary = extractString(nestedPayload, "human_summary", "summary")
                    ?: extractString(dataObj, "human_summary", "summary")
                    ?: humanizeToolName(toolName)
                val inputPreview = extractString(dataObj, "input_preview", "arguments")
                val runId = extractString(dataObj, "run_id") ?: extractString(payloadObj, "run_id")
                val newStep = ChatToolStep(
                    id = stepId,
                    toolName = toolName,
                    humanSummary = humanSummary,
                    status = ChatToolStepStatus.RUNNING,
                    inputPreview = inputPreview,
                )
                updateOrCreateStreamingAssistant(runId) { item ->
                    val existing = item.message.toolSteps
                    val nextSteps = if (existing.any { it.id == stepId }) {
                        existing.map { if (it.id == stepId) newStep else it }
                    } else {
                        existing + newStep
                    }
                    item.copy(
                        message = item.message.copy(
                            toolSteps = nextSteps,
                            isStreaming = true,
                        ),
                    )
                }
            }

            "tool_end", "tool_result" -> {
                val stepId = extractString(dataObj, "step_id", "tool_call_id", "id")
                    ?: extractString(payloadObj, "step_id", "tool_call_id", "id")
                val toolName = extractString(dataObj, "tool_name", "name")
                    ?: extractString(payloadObj, "tool_name", "name")
                    ?: "tool"
                val isError = (nestedPayload?.get("is_error") as? JsonPrimitive)?.booleanOrNull == true
                val statusStr = (extractString(nestedPayload, "status") ?: extractString(dataObj, "status"))?.lowercase()
                val status = if (isError || statusStr == "failed" || statusStr == "error") {
                    ChatToolStepStatus.FAILED
                } else {
                    ChatToolStepStatus.COMPLETED
                }
                val durationMs = extractLong(nestedPayload, "duration_ms") ?: extractLong(dataObj, "duration_ms")
                val outputPreview = extractString(nestedPayload, "output_preview", "result")
                    ?: extractString(dataObj, "output_preview", "result")
                val humanSummary = extractString(nestedPayload, "human_summary", "summary")
                    ?: extractString(dataObj, "human_summary", "summary")
                val runId = extractString(dataObj, "run_id") ?: extractString(payloadObj, "run_id")

                updateOrCreateStreamingAssistant(runId) { item ->
                    val existing = item.message.toolSteps
                    val targetIdx = existing.indexOfLast { s ->
                        (stepId != null && s.id == stepId) || (stepId == null && s.toolName == toolName && s.status == ChatToolStepStatus.RUNNING)
                    }
                    val nextSteps = if (targetIdx >= 0) {
                        existing.mapIndexed { idx, step ->
                            if (idx == targetIdx) {
                                step.copy(
                                    status = status,
                                    durationMs = durationMs ?: step.durationMs,
                                    outputPreview = outputPreview ?: step.outputPreview,
                                    humanSummary = humanSummary ?: step.humanSummary,
                                )
                            } else {
                                step
                            }
                        }
                    } else {
                        existing + ChatToolStep(
                            id = stepId ?: "tool_${UUID.randomUUID()}",
                            toolName = toolName,
                            humanSummary = humanSummary ?: humanizeToolName(toolName),
                            status = status,
                            durationMs = durationMs,
                            outputPreview = outputPreview,
                        )
                    }
                    item.copy(
                        message = item.message.copy(
                            toolSteps = nextSteps,
                            isStreaming = true,
                        ),
                    )
                }
            }

            "tone_ir", "ui_block" -> {
                val docElement = dataObj?.get("document") ?: dataObj?.get("tone_ir") ?: payloadObj?.get("document") ?: payloadObj?.get("tone_ir") ?: dataObj
                val doc = docElement?.let { el ->
                    runCatching { json.decodeFromJsonElement(ToneIrDocument.serializer(), el) }.getOrNull()
                } ?: return
                val runId = extractString(dataObj, "run_id") ?: extractString(payloadObj, "run_id")
                updateOrCreateStreamingAssistant(runId) { item ->
                    item.copy(inlineToneIr = doc)
                }
            }

            "agent.run.started", "run.started" -> {
                val runId = extractString(dataObj, "run_id", "id") ?: extractString(payloadObj, "run_id", "id")
                _uiState.update { it.copy(isStreaming = true, activeRunId = runId ?: it.activeRunId) }
            }

            "done",
            "run_completed",
            "run.completed",
            "agent.run.completed",
            "room.turn.completed",
            "message_end",
            "completed" -> {
                val finalContent = extractString(dataObj, "content_md", "content", "output")
                val senderName = extractSenderName(dataObj, payloadObj)
                val runId = extractString(dataObj, "run_id") ?: extractString(payloadObj, "run_id")
                val serverMsgId = extractString(dataObj, "id")
                if (!finalContent.isNullOrBlank()) {
                    updateOrCreateStreamingAssistant(runId) { item ->
                        item.copy(
                            message = item.message.copy(
                                id = serverMsgId ?: item.message.id,
                                content = finalContent,
                                senderName = senderName ?: item.message.senderName,
                                isStreaming = false,
                            ),
                        )
                    }
                } else if (senderName != null) {
                    updateOrCreateStreamingAssistant(runId) { item ->
                        item.copy(
                            message = item.message.copy(
                                id = serverMsgId ?: item.message.id,
                                senderName = senderName,
                                isStreaming = false,
                            ),
                        )
                    }
                }
                finalizeStreamingAssistantMessage()
                sseJob?.cancel()
                sseJob = null
                offlineCacheStore.cacheMessages(
                    endpoint.serverId,
                    conversationId,
                    _uiState.value.messages.filterNot { it.isPendingOutbox }.map { it.message },
                )
                markLatestReadIfNeeded(lastSeq)
            }

            "room.stopped" -> {
                finalizeStreamingAssistantMessage()
                sseJob?.cancel()
                sseJob = null
            }

            "error",
            "run_failed",
            "run.failed",
            "run.aborted",
            "agent.run.failed" -> {
                finalizeStreamingAssistantMessage()
                sseJob?.cancel()
                sseJob = null
                val code = extractString(dataObj, "code") ?: extractString(payloadObj, "code")
                _uiState.update {
                    it.copy(
                        isStreaming = false,
                        activeRunId = null,
                        error = HumanError(
                            title = "本次回复未能完成",
                            message = "智能助手处理过程中遇到问题，请稍后重试。",
                            recoveryAction = ErrorRecoveryAction.RETRY,
                            diagnostic = code ?: "sse_run_error",
                        ),
                    )
                }
            }
        }
    }

    private fun humanizeToolName(toolName: String): String = when (toolName.lowercase()) {
        "kb_search", "search" -> "检索空间知识库"
        "table_list", "table_query" -> "查阅空间数据表"
        "file_read", "read_file" -> "查阅工作区文档"
        else -> "查阅工作区资料"
    }

    private fun updateOrCreateStreamingAssistant(
        runId: String?,
        transform: (ChatMessageUiItem) -> ChatMessageUiItem,
    ) {
        _uiState.update { state ->
            val list = state.messages.toMutableList()
            val lastIdx = list.indexOfLast {
                it.message.role == ChatMessageRole.ASSISTANT && it.message.isStreaming
            }
            if (lastIdx >= 0) {
                list[lastIdx] = transform(list[lastIdx])
            } else {
                val fresh = ChatMessageUiItem(
                    message = ChatMessage(
                        id = "stream_${runId ?: UUID.randomUUID()}",
                        conversationId = conversationId,
                        role = ChatMessageRole.ASSISTANT,
                        content = "",
                        runId = runId ?: state.activeRunId,
                        isStreaming = true,
                    ),
                )
                list.add(transform(fresh))
            }
            state.copy(
                messages = list.toImmutableList(),
                isStreaming = true,
                activeRunId = runId ?: state.activeRunId,
            )
        }
    }

    private fun finalizeStreamingAssistantMessage() {
        _uiState.update { state ->
            val updated = state.messages.map { item ->
                if (item.message.isStreaming) {
                    item.copy(message = item.message.copy(isStreaming = false))
                } else {
                    item
                }
            }
            state.copy(
                messages = updated.toImmutableList(),
                isStreaming = false,
                activeRunId = null,
            )
        }
    }

    fun executeInlineToneAction(
        messageId: String,
        actionUri: String,
        params: Map<String, String> = emptyMap(),
    ) {
        viewModelScope.launch {
            setInlineActionStatus(messageId, ToneIrActionStatus.Running)
            val outcome = actionExecutor.executeAction(
                endpoint = endpoint,
                actionUri = actionUri,
                params = params,
                spaceSlug = resolveConversationSpaceSlug(),
            )
            handleInlineActionOutcome(messageId, outcome)
        }
    }

    fun submitInlineToneForm(
        messageId: String,
        actionUri: String?,
        values: Map<String, String>,
    ) {
        viewModelScope.launch {
            setInlineActionStatus(messageId, ToneIrActionStatus.Running)
            val outcome = actionExecutor.submitForm(
                endpoint = endpoint,
                actionUri = actionUri,
                values = values,
                spaceSlug = resolveConversationSpaceSlug(),
            )
            handleInlineActionOutcome(messageId, outcome)
        }
    }

    fun decideInlineToneApproval(
        messageId: String,
        blockId: String,
        actionUri: String?,
        approve: Boolean,
        note: String? = null,
    ) {
        viewModelScope.launch {
            setInlineActionStatus(messageId, ToneIrActionStatus.Running)
            val outcome = actionExecutor.decideApprovalCard(
                endpoint = endpoint,
                blockId = blockId,
                actionUri = actionUri,
                approve = approve,
                note = note,
                spaceSlug = resolveConversationSpaceSlug(),
            )
            handleInlineActionOutcome(messageId, outcome)
        }
    }

    fun dismissInlineActionStatus(messageId: String) {
        _uiState.update { state ->
            val updated = state.actionStatusByMessageId.toMutableMap().apply { remove(messageId) }
            state.copy(actionStatusByMessageId = updated.toImmutableMap())
        }
    }

    fun onOpenApprovalFromBanner(approvalId: String?) {
        viewModelScope.launch {
            _effects.send(ChatEffect.OpenApprovalDetail(approvalId))
        }
    }

    private suspend fun resolveConversationSpaceSlug(): String? {
        val convSpace = offlineCacheStore.readConversations(endpoint.serverId)
            .firstOrNull { it.id == conversationId }
            ?.spaceSlug
            ?.takeIf { it.isNotBlank() }
        if (convSpace != null) return convSpace
        return offlineCacheStore.readSpaces(endpoint.serverId)
            .firstOrNull()
            ?.slug
            ?.takeIf { it.isNotBlank() }
    }

    private suspend fun handleInlineActionOutcome(messageId: String, outcome: ToneIrActionOutcome) {
        when (outcome) {
            is ToneIrActionOutcome.OpenDeepLink -> {
                setInlineActionStatus(messageId, ToneIrActionStatus.Idle)
                _effects.send(ChatEffect.OpenDeepLink(outcome.uri))
            }

            is ToneIrActionOutcome.Succeeded -> {
                val updatedJson = outcome.updatedToneIrJson
                if (updatedJson != null) {
                    when (val parsed = DefaultToneIrValidator.parseAndValidate(updatedJson)) {
                        is ToneIrParseResult.Valid -> {
                            _uiState.update { state ->
                                state.copy(
                                    messages = state.messages.map { item ->
                                        if (item.message.id == messageId) {
                                            item.copy(inlineToneIr = parsed.document)
                                        } else {
                                            item
                                        }
                                    }.toImmutableList(),
                                )
                            }
                            setInlineActionStatus(messageId, ToneIrActionStatus.Succeeded(outcome.message))
                        }

                        is ToneIrParseResult.Invalid -> {
                            setInlineActionStatus(
                                messageId,
                                ToneIrActionStatus.Failed(
                                    HumanError(
                                        title = "此视图暂时无法展示",
                                        message = "扩展返回的新视图未通过安全校验，已自动保护拦截。",
                                        recoveryAction = ErrorRecoveryAction.DISMISS,
                                        diagnostic = parsed.validation.issues.firstOrNull()?.let { "${it.code} @ ${it.path}" },
                                    ),
                                ),
                            )
                        }
                    }
                    return
                }
                setInlineActionStatus(messageId, ToneIrActionStatus.Succeeded(outcome.message))
            }

            is ToneIrActionOutcome.PendingApproval -> {
                setInlineActionStatus(
                    messageId,
                    ToneIrActionStatus.PendingApproval(
                        message = outcome.message,
                        approvalId = outcome.approvalId,
                    ),
                )
            }

            is ToneIrActionOutcome.Failed -> {
                setInlineActionStatus(messageId, ToneIrActionStatus.Failed(outcome.error))
                if (outcome.error.recoveryAction == ErrorRecoveryAction.SIGN_IN_AGAIN) {
                    _effects.send(ChatEffect.SessionRevoked)
                }
            }
        }
    }

    private fun setInlineActionStatus(messageId: String, status: ToneIrActionStatus) {
        _uiState.update { state ->
            val updated = state.actionStatusByMessageId.toMutableMap()
            if (status == ToneIrActionStatus.Idle) {
                updated.remove(messageId)
            } else {
                updated[messageId] = status
            }
            state.copy(actionStatusByMessageId = updated.toImmutableMap())
        }
    }

    private fun isPluginUnavailableError(error: HumanError): Boolean {
        val diag = error.diagnostic?.lowercase().orEmpty()
        return diag.contains("status_404") ||
            diag.contains("status=404") ||
            diag.contains("status_501") ||
            diag.contains("status=501") ||
            diag.contains("plugin_offline")
    }

    private fun parseJsonObject(raw: String): JsonObject? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching { json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
    }

    private fun extractSenderName(primary: JsonObject?, fallback: JsonObject? = null): String? {
        fun fromObject(obj: JsonObject?): String? {
            if (obj == null) return null
            val direct = extractString(obj, "sender_name", "senderName", "agent_name", "agentName")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            if (direct != null) return direct
            val nestedSender = (obj["sender"] as? JsonObject)?.let { senderObj ->
                extractString(senderObj, "display_name", "displayName", "name")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            }
            if (nestedSender != null) return nestedSender
            return (obj["agent"] as? JsonObject)?.let { agentObj ->
                extractString(agentObj, "display_name", "displayName", "name")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            }
        }
        return fromObject(primary) ?: fromObject(fallback)
    }

    private fun extractString(obj: JsonObject?, vararg keys: String): String? {
        if (obj == null) return null
        for (key in keys) {
            val v = (obj[key] as? JsonPrimitive)?.contentOrNull
            if (!v.isNullOrEmpty()) return v
        }
        return null
    }

    private fun extractLong(obj: JsonObject?, vararg keys: String): Long? {
        if (obj == null) return null
        for (key in keys) {
            val v = (obj[key] as? JsonPrimitive)?.longOrNull
            if (v != null) return v
        }
        return null
    }

    private suspend fun resolveOrCreateConversation(): com.fdbase.mobile.core.model.ConversationSummary? {
        _uiState.update { it.copy(isLoading = true, error = null) }
        when (val listRes = apiClient.listConversations(endpoint, limit = 1)) {
            is AppResult.Success -> {
                val existing = listRes.value.firstOrNull()
                if (existing != null) return existing
            }
            is AppResult.Failure -> {
                val err = listRes.error
                if (err.recoveryAction == ErrorRecoveryAction.SIGN_IN_AGAIN) {
                    _uiState.update { it.copy(isLoading = false, sessionRevoked = true, error = err) }
                    _effects.send(ChatEffect.SessionRevoked)
                    return null
                }
                if (isPluginUnavailableError(err)) {
                    _uiState.update { it.copy(isLoading = false, isChatUnavailable = true, error = null) }
                    return null
                }
                val cachedConv = offlineCacheStore.readConversations(endpoint.serverId).firstOrNull()
                if (cachedConv != null) {
                    return cachedConv
                }
                _uiState.update { it.copy(isLoading = false, isOffline = true, error = err) }
                return null
            }
        }
        return when (val createRes = apiClient.createConversation(endpoint, CreateConversationRequest(title = "新对话"))) {
            is AppResult.Success -> createRes.value
            is AppResult.Failure -> {
                val err = createRes.error
                if (err.recoveryAction == ErrorRecoveryAction.SIGN_IN_AGAIN) {
                    _uiState.update { it.copy(isLoading = false, sessionRevoked = true, error = err) }
                    _effects.send(ChatEffect.SessionRevoked)
                } else if (isPluginUnavailableError(err)) {
                    _uiState.update { it.copy(isLoading = false, isChatUnavailable = true, error = null) }
                } else {
                    _uiState.update { it.copy(isLoading = false, error = err) }
                }
                null
            }
        }
    }

    private suspend fun markLatestReadIfNeeded(seq: Long?) {
        val target = seq ?: return
        if (conversationId.isBlank() || target <= 0L || target <= lastMarkedReadSeq) return
        when (val res = apiClient.markConversationRead(endpoint, conversationId, target)) {
            is AppResult.Success -> lastMarkedReadSeq = target
            is AppResult.Failure -> {
                val err = res.error
                val shouldQueue = !isPluginUnavailableError(err) &&
                    err.recoveryAction != ErrorRecoveryAction.SIGN_IN_AGAIN &&
                    OutboxErrorClassifier.classifyReplayFailure(err) == OutboxFailureDisposition.RETRY
                if (shouldQueue && endpoint.serverId.isNotBlank()) {
                    val payloadJson = json.encodeToString(
                        OutboxMarkReadPayload.serializer(),
                        OutboxMarkReadPayload(
                            conversationId = conversationId,
                            lastReadSeq = target,
                        ),
                    )
                    offlineCacheStore.enqueueOutboxMutation(
                        OutboxMutation(
                            idempotencyKey = "mark_read:${endpoint.serverId}:$conversationId",
                            serverId = endpoint.serverId,
                            mutationType = OutboxMutationType.MARK_READ,
                            payloadJson = payloadJson,
                            createdAtEpochMs = clockEpochMs(),
                        ),
                    )
                    lastMarkedReadSeq = target
                    outboxSyncScheduler.scheduleReplay(endpoint.serverId)
                }
            }
        }
    }

    companion object {
        private const val TAG = "ChatViewModel"
        private const val KEY_SERVER_ID = "chat_server_id"
        private const val KEY_BASE_URL = "chat_base_url"
        private const val KEY_CONVERSATION_ID = "chat_conversation_id"

        private fun resolveEndpoint(
            savedStateHandle: SavedStateHandle,
            activeServerProvider: ActiveServerSessionProvider,
        ): ServerEndpoint {
            val active = activeServerProvider.activeEndpoint
            if (active != null) {
                savedStateHandle[KEY_SERVER_ID] = active.serverId
                savedStateHandle[KEY_BASE_URL] = active.baseUrl
                return active
            }
            val savedId = savedStateHandle.get<String>(KEY_SERVER_ID).orEmpty()
            val savedUrl = savedStateHandle.get<String>(KEY_BASE_URL).orEmpty()
            return ServerEndpoint(serverId = savedId, baseUrl = savedUrl)
        }
    }
}
