package com.fdbase.mobile.feature.voicecapture

import com.fdbase.mobile.core.common.AppResult
import com.fdbase.mobile.core.model.MeetingPromotionOptions
import com.fdbase.mobile.core.model.SpaceSummary
import com.fdbase.mobile.core.network.ServerEndpoint
import com.fdbase.mobile.core.voicecapture.VoiceCaptureEngine
import com.fdbase.mobile.core.voicecapture.VoiceCaptureStartRequest
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Strict-UDF ViewModel coordinating pure-native 6-layer voice capture, offline segment flushing,
 * and explicit `personal-*` promotion confirmation (enforcing `ArchitectureConstitutionTest`).
 */
class VoiceCaptureViewModel(
    private val endpoint: ServerEndpoint,
    private val engine: VoiceCaptureEngine,
    private val deviceId: String,
    private val sourceSpaceSlug: String? = null,
    private val sourceSpaceId: String? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    private val _uiState = MutableStateFlow(
        VoiceCaptureUiState(sourceSpaceSlug = sourceSpaceSlug),
    )
    val uiState: StateFlow<VoiceCaptureUiState> = _uiState.asStateFlow()

    init {
        scope.launch {
            engine.snapshot.collect { snap ->
                _uiState.update { current ->
                    current.copy(
                        captureState = snap.state,
                        sourceSpaceSlug = snap.sourceSpaceSlug ?: current.sourceSpaceSlug,
                        activeMeetingId = snap.meetingId ?: current.activeMeetingId,
                        elapsedMs = snap.elapsedMs,
                        currentSeqNo = snap.currentSeqNo,
                        sealedSegmentCount = snap.sealedSegmentCount,
                        pendingUploadCount = snap.pendingUploadCount,
                        activeRoute = snap.activeRoute,
                        activeDeviceLabel = snap.activeDeviceLabel,
                        routeHistory = snap.routeHistory.toImmutableList(),
                        hardwareEffects = snap.hardwareEffects,
                        interruptionCount = snap.interruptionCount,
                        interruptionReason = snap.interruptionReason,
                        isSpeechActive = snap.isSpeechActive,
                        vadLevel = snap.vadLevel,
                        lastFingerprint = snap.lastFingerprint,
                        captureErrorCode = snap.errorCode,
                    )
                }
            }
        }
    }

    fun startRecording(
        title: String? = null,
        hasMicrophonePermission: Boolean = true,
    ) {
        scope.launch {
            _uiState.update { it.copy(networkError = null, captureErrorCode = null) }
            engine.startCapture(
                VoiceCaptureStartRequest(
                    endpoint = endpoint,
                    spaceId = sourceSpaceId,
                    spaceSlug = sourceSpaceSlug,
                    deviceId = deviceId,
                    title = title,
                    hasMicrophonePermission = hasMicrophonePermission,
                ),
            )
        }
    }

    fun resumeRecording() {
        engine.resumeFromInterruption()
    }

    fun finalizeRecording(
        title: String? = null,
        consentAck: Boolean = false,
    ) {
        scope.launch {
            val outcome = engine.finalizeCapture(
                endpoint = endpoint,
                title = title,
                consentAck = consentAck,
            )
            _uiState.update { current ->
                current.copy(
                    activeMeetingId = outcome.serverSession?.meetingId ?: current.activeMeetingId,
                    pendingUploadCount = outcome.uploadReport?.remainingCount ?: engine.uploadQueue.pendingCount(),
                    lastFingerprint = outcome.sessionFingerprint,
                )
            }
        }
    }

    fun flushOfflineQueue() {
        scope.launch {
            _uiState.update { it.copy(isSyncingQueue = true, networkError = null) }
            val report = engine.flushPendingUploads(endpoint = endpoint, forceAll = true)
            _uiState.update {
                it.copy(
                    isSyncingQueue = false,
                    pendingUploadCount = report.remainingCount,
                )
            }
        }
    }

    fun openPromotionSheet(
        meetingId: String,
        targetSpaces: List<SpaceSummary>,
    ) {
        val currentSourceSlug = _uiState.value.sourceSpaceSlug
        val eligibleTargets = targetSpaces.filter { it.slug != currentSourceSlug }
        _uiState.update { current ->
            current.copy(
                networkError = null,
                promotionDraft = PromotionDraftState(
                    visible = true,
                    meetingId = meetingId,
                    sourceSpaceSlug = currentSourceSlug,
                    availableTargetSpaces = eligibleTargets.toImmutableList(),
                    selectedTargetSpaceSlug = eligibleTargets.firstOrNull()?.slug,
                    stripRawAudio = false,
                    redactSpeakers = false,
                    includeVoiceprintMatches = false,
                    note = "",
                    isSubmitting = false,
                    promotedResult = null,
                ),
            )
        }
    }

    fun dismissPromotionSheet() {
        _uiState.update { current ->
            current.copy(promotionDraft = PromotionDraftState())
        }
    }

    fun selectPromotionTarget(spaceSlug: String) {
        _uiState.update { current ->
            current.copy(
                promotionDraft = current.promotionDraft.copy(selectedTargetSpaceSlug = spaceSlug),
            )
        }
    }

    fun toggleStripRawAudio() {
        _uiState.update { current ->
            current.copy(
                promotionDraft = current.promotionDraft.copy(
                    stripRawAudio = !current.promotionDraft.stripRawAudio,
                ),
            )
        }
    }

    fun toggleRedactSpeakers() {
        _uiState.update { current ->
            current.copy(
                promotionDraft = current.promotionDraft.copy(
                    redactSpeakers = !current.promotionDraft.redactSpeakers,
                ),
            )
        }
    }

    fun toggleIncludeVoiceprintMatches() {
        _uiState.update { current ->
            current.copy(
                promotionDraft = current.promotionDraft.copy(
                    includeVoiceprintMatches = !current.promotionDraft.includeVoiceprintMatches,
                ),
            )
        }
    }

    fun updatePromotionNote(note: String) {
        _uiState.update { current ->
            current.copy(
                promotionDraft = current.promotionDraft.copy(note = note),
            )
        }
    }

    /**
     * Explicit confirmation action for `personal-*` -> Team Space promotion.
     */
    fun confirmExplicitPromotion() {
        val draft = _uiState.value.promotionDraft
        val meetingId = draft.meetingId ?: return
        val targetSlug = draft.selectedTargetSpaceSlug ?: return
        if (!draft.canConfirmPromotion) return

        val targetSpaceId = draft.availableTargetSpaces
            .firstOrNull { it.slug == targetSlug }
            ?.id

        scope.launch {
            _uiState.update { current ->
                current.copy(
                    networkError = null,
                    promotionDraft = current.promotionDraft.copy(isSubmitting = true),
                )
            }
            val result = engine.promoteMeetingExplicitly(
                endpoint = endpoint,
                meetingId = meetingId,
                options = MeetingPromotionOptions(
                    targetSpaceId = targetSpaceId,
                    targetSpaceSlug = targetSlug,
                    stripRawAudio = draft.stripRawAudio,
                    redactSpeakers = draft.redactSpeakers,
                    includeVoiceprintMatches = draft.includeVoiceprintMatches,
                    note = draft.note.trim().takeIf { it.isNotEmpty() },
                ),
                userConfirmed = true,
            )
            when (result) {
                is AppResult.Success -> {
                    _uiState.update { current ->
                        current.copy(
                            promotionDraft = current.promotionDraft.copy(
                                isSubmitting = false,
                                promotedResult = result.value,
                            ),
                        )
                    }
                }
                is AppResult.Failure -> {
                    _uiState.update { current ->
                        current.copy(
                            networkError = result.error,
                            promotionDraft = current.promotionDraft.copy(isSubmitting = false),
                        )
                    }
                }
            }
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(networkError = null, captureErrorCode = null) }
    }

    fun close() {
        scope.cancel()
    }
}
