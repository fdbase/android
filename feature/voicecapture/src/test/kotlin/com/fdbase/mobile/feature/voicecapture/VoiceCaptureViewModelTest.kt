package com.fdbase.mobile.feature.voicecapture

import com.fdbase.mobile.core.common.AppResult
import com.fdbase.mobile.core.model.CaptureAudioSegmentInfo
import com.fdbase.mobile.core.model.CaptureSessionInfo
import com.fdbase.mobile.core.model.CaptureSessionState
import com.fdbase.mobile.core.model.HardwareEffectsStatus
import com.fdbase.mobile.core.model.PromotedMeetingInfo
import com.fdbase.mobile.core.model.SpaceSummary
import com.fdbase.mobile.core.network.CaptureSessionSyncClient
import com.fdbase.mobile.core.network.CreateCaptureSessionRequest
import com.fdbase.mobile.core.network.FinalizeCaptureSessionRequest
import com.fdbase.mobile.core.network.PromoteMeetingRequest
import com.fdbase.mobile.core.network.ServerEndpoint
import com.fdbase.mobile.core.network.UploadCaptureSegmentRequest
import com.fdbase.mobile.core.voicecapture.AndroidAudioRouteMonitor
import com.fdbase.mobile.core.voicecapture.AudioFocusController
import com.fdbase.mobile.core.voicecapture.AudioFocusEvent
import com.fdbase.mobile.core.voicecapture.AudioInputDevice
import com.fdbase.mobile.core.voicecapture.AudioInputSource
import com.fdbase.mobile.core.voicecapture.AudioRouteMonitor
import com.fdbase.mobile.core.voicecapture.ForegroundCaptureNotification
import com.fdbase.mobile.core.voicecapture.HardwareAudioEffectsController
import com.fdbase.mobile.core.voicecapture.MicrophoneForegroundController
import com.fdbase.mobile.core.voicecapture.StorageSpaceProvider
import com.fdbase.mobile.core.voicecapture.VoiceCaptureEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceCaptureViewModelTest {

    private class FakeSyncClient : CaptureSessionSyncClient {
        var lastFinalizeRequest: FinalizeCaptureSessionRequest? = null
        var lastPromoteRequest: PromoteMeetingRequest? = null

        override suspend fun createCaptureSession(
            endpoint: ServerEndpoint,
            request: CreateCaptureSessionRequest,
        ): AppResult<CaptureSessionInfo> = AppResult.Success(CaptureSessionInfo(id = "cs_vm_1"))

        override suspend fun uploadCaptureSegment(
            endpoint: ServerEndpoint,
            sessionId: String,
            request: UploadCaptureSegmentRequest,
            idempotencyKey: String?,
        ): AppResult<CaptureAudioSegmentInfo> = AppResult.Success(
            CaptureAudioSegmentInfo(
                id = "seg_1",
                sessionId = sessionId,
                seqNo = request.seqNo,
                startMs = request.startMs,
                endMs = request.endMs,
                sha256 = request.sha256,
            ),
        )

        override suspend fun finalizeCaptureSession(
            endpoint: ServerEndpoint,
            sessionId: String,
            request: FinalizeCaptureSessionRequest,
        ): AppResult<CaptureSessionInfo> {
            lastFinalizeRequest = request
            return AppResult.Success(
                CaptureSessionInfo(
                    id = sessionId,
                    status = "finalized",
                    meetingId = "mtg_personal_1",
                ),
            )
        }

        override suspend fun fetchCaptureSession(
            endpoint: ServerEndpoint,
            sessionId: String,
        ): AppResult<CaptureSessionInfo> = AppResult.Success(CaptureSessionInfo(id = sessionId))

        override suspend fun promoteMeeting(
            endpoint: ServerEndpoint,
            meetingId: String,
            request: PromoteMeetingRequest,
            idempotencyKey: String?,
        ): AppResult<PromotedMeetingInfo> {
            lastPromoteRequest = request
            return AppResult.Success(
                PromotedMeetingInfo(
                    id = "mtg_team_2",
                    spaceSlug = request.targetSpaceSlug,
                    promotedFromMeetingId = meetingId,
                ),
            )
        }
    }

    private fun buildEngine(tempDir: File, syncClient: CaptureSessionSyncClient): VoiceCaptureEngine =
        VoiceCaptureEngine(
            storageRootDir = tempDir,
            foregroundController = object : MicrophoneForegroundController {
                override var isRunning: Boolean = false
                override fun startForegroundCapture(notification: ForegroundCaptureNotification): Boolean {
                    isRunning = true
                    return true
                }
                override fun updateNotification(notification: ForegroundCaptureNotification) = Unit
                override fun stopForegroundCapture() {
                    isRunning = false
                }
            },
            audioFocusController = object : AudioFocusController {
                override fun requestFocus(listener: (AudioFocusEvent) -> Unit): Boolean = true
                override fun abandonFocus() = Unit
            },
            audioRouteMonitor = object : AudioRouteMonitor {
                override fun currentInputDevice(): AudioInputDevice = AndroidAudioRouteMonitor.DEFAULT_BUILTIN_DEVICE
                override fun startMonitoring(onRouteChanged: (AudioInputDevice) -> Unit) = Unit
                override fun stopMonitoring() = Unit
            },
            hardwareEffectsController = object : HardwareAudioEffectsController {
                override fun attach(audioSessionId: Int): HardwareEffectsStatus = HardwareEffectsStatus()
                override fun release() = Unit
            },
            audioInputSource = object : AudioInputSource {
                override val audioSessionId: Int = 11
                override var isCapturing: Boolean = false
                override fun start(sampleRateHz: Int, preferredDevice: AudioInputDevice?, onPcmFrame: (ByteArray) -> Unit): Boolean {
                    isCapturing = true
                    return true
                }
                override fun rebind(preferredDevice: AudioInputDevice): Boolean = true
                override fun stop() {
                    isCapturing = false
                }
            },
            syncClient = syncClient,
            storageSpaceProvider = object : StorageSpaceProvider {
                override fun usableBytes(directory: File): Long = 200L * 1024L * 1024L
            },
        )

    @Test
    fun `personal space capture enables explicit promotion gate and submits privacy flags on confirm`(@TempDir tempDir: File) =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val vmScope = TestScope(dispatcher)
            val sync = FakeSyncClient()
            val engine = buildEngine(tempDir, sync)
            val vm = VoiceCaptureViewModel(
                endpoint = ServerEndpoint("srv-1", "https://box.example.com"),
                engine = engine,
                deviceId = "android-vm-test",
                sourceSpaceSlug = "personal-u1",
                scope = vmScope,
            )

            vm.startRecording(title = "1:1 Sync")
            vmScope.advanceUntilIdle()
            assertEquals(CaptureSessionState.RECORDING, vm.uiState.value.captureState)
            assertFalse(vm.uiState.value.canOpenPersonalPromotion)

            vm.finalizeRecording(title = "1:1 Sync")
            vmScope.advanceUntilIdle()
            assertEquals(CaptureSessionState.IDLE, vm.uiState.value.captureState)
            assertEquals(false, sync.lastFinalizeRequest?.consentAck)
            assertEquals("mtg_personal_1", vm.uiState.value.activeMeetingId)
            assertTrue(vm.uiState.value.canOpenPersonalPromotion)

            // Open explicit promotion sheet: current personal space is filtered out
            vm.openPromotionSheet(
                meetingId = "mtg_personal_1",
                targetSpaces = listOf(
                    SpaceSummary(id = "sp-p", slug = "personal-u1", name = "My Space"),
                    SpaceSummary(id = "sp-t", slug = "team-core", name = "Core Team"),
                ),
            )
            assertTrue(vm.uiState.value.promotionDraft.visible)
            assertEquals(listOf("team-core"), vm.uiState.value.promotionDraft.availableTargetSpaces.map { it.slug })
            assertEquals("team-core", vm.uiState.value.promotionDraft.selectedTargetSpaceSlug)

            vm.toggleStripRawAudio()
            vm.toggleRedactSpeakers()
            vm.updatePromotionNote("Weekly recap")
            vm.confirmExplicitPromotion()
            vmScope.advanceUntilIdle()

            assertNotNull(vm.uiState.value.promotionDraft.promotedResult)
            assertEquals("mtg_team_2", vm.uiState.value.promotionDraft.promotedResult?.id)
            assertEquals(true, sync.lastPromoteRequest?.stripRawAudio)
            assertEquals(true, sync.lastPromoteRequest?.redactSpeakers)
            assertEquals(false, sync.lastPromoteRequest?.includeVoiceprintMatches)
            assertEquals("Weekly recap", sync.lastPromoteRequest?.note)

            vm.close()
        }

    @Test
    fun `finalizeRecording sends consentAck=true only when explicitly confirmed`(@TempDir tempDir: File) =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val vmScope = TestScope(dispatcher)
            val sync = FakeSyncClient()
            val engine = buildEngine(tempDir, sync)
            val vm = VoiceCaptureViewModel(
                endpoint = ServerEndpoint("srv-1", "https://box.example.com"),
                engine = engine,
                deviceId = "android-vm-test",
                sourceSpaceSlug = "personal-u1",
                scope = vmScope,
            )

            vm.startRecording(title = "Consent Check")
            vmScope.advanceUntilIdle()
            vm.finalizeRecording(title = "Consent Check", consentAck = true)
            vmScope.advanceUntilIdle()

            assertEquals(true, sync.lastFinalizeRequest?.consentAck)
            vm.close()
        }

    @Test
    fun `formatElapsedDuration formats mm ss and hh mm ss deterministically`() {
        assertEquals("00:00", formatElapsedDuration(0L))
        assertEquals("01:05", formatElapsedDuration(65_000L))
        assertEquals("01:02:03", formatElapsedDuration(3_723_000L))
    }
}
