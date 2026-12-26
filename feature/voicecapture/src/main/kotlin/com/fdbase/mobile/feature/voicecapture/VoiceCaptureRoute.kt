package com.fdbase.mobile.feature.voicecapture

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fdbase.mobile.core.model.SpaceSummary
import com.fdbase.mobile.core.tone.ToneTheme

/**
 * Pure-native Tone UI v1.3 Route composable hosting [VoiceCaptureStatusBar],
 * [VoiceCaptureControlPanel], and [MeetingPromotionSheet].
 */
@Composable
fun VoiceCaptureRoute(
    viewModel: VoiceCaptureViewModel,
    availableTargetSpaces: List<SpaceSummary> = emptyList(),
    hasAudioPermission: Boolean = true,
    onRequestAudioPermission: () -> Unit = {},
    isMeetingsPluginInstalled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val spacing = ToneTheme.spacing

    LaunchedEffect(isMeetingsPluginInstalled) {
        viewModel.setMeetingsPluginInstalled(isMeetingsPluginInstalled)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(spacing.space4),
        verticalArrangement = Arrangement.spacedBy(spacing.space3),
    ) {
        VoiceCaptureStatusBar(uiState = uiState)
        VoiceCaptureControlPanel(
            uiState = uiState,
            hasAudioPermission = hasAudioPermission,
            onRequestAudioPermission = onRequestAudioPermission,
            onStartRecording = {
                if (hasAudioPermission) {
                    viewModel.startRecording(hasMicrophonePermission = true)
                } else {
                    onRequestAudioPermission()
                }
            },
            onResumeRecording = viewModel::resumeRecording,
            onFinalizeRecording = { viewModel.finalizeRecording() },
            onFlushOfflineQueue = viewModel::flushOfflineQueue,
            onRetryPermanentFailedUploads = viewModel::retryPermanentFailedUploads,
            onSelectInputDevice = viewModel::selectInputDevice,
            onOpenPromotion = {
                val meetingId = uiState.activeMeetingId
                if (!meetingId.isNullOrBlank()) {
                    viewModel.openPromotionSheet(
                        meetingId = meetingId,
                        targetSpaces = availableTargetSpaces,
                    )
                }
            },
            onDismissError = viewModel::dismissError,
        )
    }

    MeetingPromotionSheet(
        draft = uiState.promotionDraft,
        onSelectTargetSpace = viewModel::selectPromotionTarget,
        onToggleStripRawAudio = viewModel::toggleStripRawAudio,
        onToggleRedactSpeakers = viewModel::toggleRedactSpeakers,
        onToggleIncludeVoiceprintMatches = viewModel::toggleIncludeVoiceprintMatches,
        onNoteChange = viewModel::updatePromotionNote,
        onConfirm = viewModel::confirmExplicitPromotion,
        onDismiss = viewModel::dismissPromotionSheet,
    )
}
