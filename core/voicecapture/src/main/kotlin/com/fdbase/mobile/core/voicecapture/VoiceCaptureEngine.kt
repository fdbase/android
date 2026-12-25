package com.fdbase.mobile.core.voicecapture

import com.fdbase.mobile.core.common.AppResult
import com.fdbase.mobile.core.common.ErrorCause
import com.fdbase.mobile.core.common.ErrorLocale
import com.fdbase.mobile.core.common.FdbLogger
import com.fdbase.mobile.core.common.HumanErrorPresenter
import com.fdbase.mobile.core.model.AudioRouteChangeEvent
import com.fdbase.mobile.core.model.CaptureChannelLayout
import com.fdbase.mobile.core.model.CaptureInterruptionReason
import com.fdbase.mobile.core.model.CaptureSessionInfo
import com.fdbase.mobile.core.model.CaptureSessionState
import com.fdbase.mobile.core.model.CaptureSourceType
import com.fdbase.mobile.core.model.HardwareEffectsStatus
import com.fdbase.mobile.core.model.MeetingPromotionOptions
import com.fdbase.mobile.core.model.PromotedMeetingInfo
import com.fdbase.mobile.core.model.VoiceCaptureErrorCode
import com.fdbase.mobile.core.network.CaptureSessionSyncClient
import com.fdbase.mobile.core.network.CreateCaptureSessionRequest
import com.fdbase.mobile.core.network.FinalizeCaptureSessionRequest
import com.fdbase.mobile.core.network.PromoteMeetingRequest
import com.fdbase.mobile.core.network.ServerEndpoint
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

data class VoiceCaptureStartRequest(
    val endpoint: ServerEndpoint? = null,
    val spaceId: String? = null,
    val spaceSlug: String? = null,
    val deviceId: String,
    val title: String? = null,
    val hasMicrophonePermission: Boolean = true,
)

data class VoiceCaptureFinalizeOutcome(
    val localSessionId: String,
    val remoteSessionId: String?,
    val sealedSegments: Int,
    val sessionFingerprint: String,
    val uploadReport: SegmentUploadFlushReport?,
    val serverSession: CaptureSessionInfo?,
)

/**
 * Pure-native 6-layer anti-interference voice capture orchestrator (ADR-0011 Step 2):
 *
 * - **Layer 1**: `CaptureSessionStateMachine` + `FOREGROUND_SERVICE_MICROPHONE` + `AudioFocus`
 * - **Layer 2**: Phone call / `AUDIOFOCUS_LOSS_TRANSIENT` automatic segment seal + seamless resume
 * - **Layer 3**: `AudioRouteMonitor` hot-swap (Bluetooth SCO/BLE/Wired/USB) with route event log
 * - **Layer 4**: Hardware AEC/NS/AGC probe & attach + pure-Kotlin `EnergyVad` + `env32:v1` fingerprint
 * - **Layer 5**: 30s–60s atomic rolling WAV writer (SHA-256 + low-storage guard) + persistent offline queue
 * - **Layer 6**: Step 2 control plane sync (`capture-sessions`, `segments`, `finalize`, explicit `promote`)
 */
class VoiceCaptureEngine(
    private val storageRootDir: File,
    private val foregroundController: MicrophoneForegroundController,
    private val audioFocusController: AudioFocusController,
    private val audioRouteMonitor: AudioRouteMonitor,
    private val hardwareEffectsController: HardwareAudioEffectsController,
    private val audioInputSource: AudioInputSource,
    private val syncClient: CaptureSessionSyncClient,
    private val phoneCallObserver: PhoneCallStateObserver = NoOpPhoneCallStateObserver,
    private val storageSpaceProvider: StorageSpaceProvider = SystemStorageSpaceProvider,
    private val writerConfig: SegmentWriterConfig = SegmentWriterConfig(),
    private val vadConfig: VadConfig = VadConfig(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val sessionIdGenerator: () -> String = { "local-${UUID.randomUUID()}" },
) {
    private val stateMachine = CaptureSessionStateMachine(clockMs = clockMs)
    private val vad = EnergyVad(config = vadConfig)
    private val captureIoLock = Any()
    private val captureGeneration = AtomicLong(0L)
    val uploadQueue: PersistentSegmentUploadQueue = PersistentSegmentUploadQueue(
        queueDir = File(storageRootDir, "queue"),
        clockMs = clockMs,
    )

    val snapshot: StateFlow<CaptureSessionSnapshot> = stateMachine.snapshot
    val transitions: List<CaptureTransitionRecord>
        get() = stateMachine.transitions

    @Volatile
    private var activeWriter: RollingSegmentWriter? = null

    @Volatile
    private var activeEndpoint: ServerEndpoint? = null

    @Volatile
    private var activeSpaceId: String? = null

    @Volatile
    private var activeSpaceSlug: String? = null

    @Volatile
    private var activeDeviceId: String = "android-device"

    @Volatile
    private var activeTitle: String? = null

    @Volatile
    private var activeDevice: AudioInputDevice = AndroidAudioRouteMonitor.DEFAULT_BUILTIN_DEVICE

    @Volatile
    private var inPhoneCall: Boolean = false

    suspend fun startCapture(request: VoiceCaptureStartRequest): Boolean {
        if (!request.hasMicrophonePermission) {
            stateMachine.transition(CaptureSessionState.ERROR, "permission_denied") {
                it.copy(errorCode = VoiceCaptureErrorCode.PERMISSION_DENIED)
            }
            return false
        }

        val current = stateMachine.currentState
        if (current != CaptureSessionState.IDLE && current != CaptureSessionState.ERROR) {
            return false
        }

        val localSessionId = sessionIdGenerator()
        val sessionDir = File(storageRootDir, "sessions/$localSessionId")
        val initialDevice = audioRouteMonitor.currentInputDevice()

        val focusGranted = audioFocusController.requestFocus(::onAudioFocusEvent)
        if (!focusGranted) {
            stateMachine.transition(CaptureSessionState.ERROR, "audio_focus_denied") {
                it.copy(errorCode = VoiceCaptureErrorCode.AUDIO_FOCUS_DENIED)
            }
            return false
        }

        val fgStarted = foregroundController.startForegroundCapture(
            ForegroundCaptureNotification(
                title = "Recording active",
                detail = initialDevice.label,
                pendingSegments = uploadQueue.pendingCount(),
            ),
        )
        if (!fgStarted) {
            audioFocusController.abandonFocus()
            stateMachine.transition(CaptureSessionState.ERROR, "foreground_service_failed") {
                it.copy(errorCode = VoiceCaptureErrorCode.RECORDER_INIT_FAILED)
            }
            return false
        }

        val inputStarted = audioInputSource.start(
            sampleRateHz = writerConfig.sampleRateHz,
            preferredDevice = initialDevice,
            onPcmFrame = ::onPcmFrame,
        )
        if (!inputStarted) {
            foregroundController.stopForegroundCapture()
            audioFocusController.abandonFocus()
            stateMachine.transition(CaptureSessionState.ERROR, "audio_input_init_failed") {
                it.copy(errorCode = VoiceCaptureErrorCode.RECORDER_INIT_FAILED)
            }
            return false
        }

        val gen = captureGeneration.incrementAndGet()
        val hwStatus = hardwareEffectsController.attach(audioInputSource.audioSessionId)
        val writer = RollingSegmentWriter(
            segmentsDir = sessionDir,
            sessionId = localSessionId,
            config = writerConfig,
            storageSpaceProvider = storageSpaceProvider,
        )

        synchronized(captureIoLock) {
            if (captureGeneration.get() != gen) {
                audioInputSource.stop()
                hardwareEffectsController.release()
                foregroundController.stopForegroundCapture()
                audioFocusController.abandonFocus()
                return false
            }
            activeWriter = writer
            activeEndpoint = request.endpoint
            activeSpaceId = request.spaceId
            activeSpaceSlug = request.spaceSlug
            activeDeviceId = request.deviceId
            activeTitle = request.title
            activeDevice = initialDevice
            vad.reset()
        }

        audioRouteMonitor.startMonitoring(::onRouteChanged)
        phoneCallObserver.startObserving(::onPhoneCallStateChanged)

        // Best-effort remote session registration (offline-first: capture starts even if offline).
        var remoteId: String? = null
        val endpoint = request.endpoint
        if (endpoint != null) {
            val createReq = CreateCaptureSessionRequest(
                spaceId = request.spaceId,
                spaceSlug = request.spaceSlug,
                deviceId = request.deviceId,
                sourceType = CaptureSourceType.MOBILE_ANDROID,
                channelLayout = CaptureChannelLayout.MONO,
                startedAt = Instant.ofEpochMilli(clockMs()).toString(),
                title = request.title,
            )
            when (val res = syncClient.createCaptureSession(endpoint, createReq)) {
                is AppResult.Success -> remoteId = res.value.id
                is AppResult.Failure -> {
                    FdbLogger.w(TAG, "Offline-first capture start: control plane unavailable, will sync later")
                }
            }
        }

        val startedAt = clockMs()
        val transitioned = synchronized(captureIoLock) {
            if (captureGeneration.get() != gen || activeWriter !== writer) {
                false
            } else {
                stateMachine.transition(CaptureSessionState.RECORDING, "capture_started") {
                    CaptureSessionSnapshot(
                        state = CaptureSessionState.RECORDING,
                        localSessionId = localSessionId,
                        remoteSessionId = remoteId,
                        sourceSpaceSlug = request.spaceSlug,
                        startedAtMs = startedAt,
                        elapsedMs = 0L,
                        currentSeqNo = writer.currentSeqNo,
                        sealedSegmentCount = 0,
                        pendingUploadCount = uploadQueue.pendingCount(),
                        activeRoute = initialDevice.kind,
                        activeDeviceLabel = initialDevice.label,
                        hardwareEffects = hwStatus,
                        errorCode = null,
                    )
                }
            }
        }
        if (!transitioned && captureGeneration.get() != gen) {
            audioInputSource.stop()
            hardwareEffectsController.release()
            audioRouteMonitor.stopMonitoring()
            phoneCallObserver.stopObserving()
            audioFocusController.abandonFocus()
            foregroundController.stopForegroundCapture()
        }
        return transitioned
    }

    /**
     * Feeds a PCM16 LE mono frame into Layer 4 (VAD) and Layer 5 (rolling atomic segment writer).
     * Synchronized against `abortCapture`/`abortAndPurgeStorage` via `captureIoLock` so late or
     * concurrent audio-thread callbacks can never recreate WAV files or queue manifests after purge.
     */
    fun onPcmFrame(pcm16Le: ByteArray): SealedAudioSegment? {
        if (stateMachine.currentState != CaptureSessionState.RECORDING) return null

        var lowStorage = false
        var writeFailed = false
        val sealedResult: SealedAudioSegment? = synchronized(captureIoLock) {
            if (stateMachine.currentState != CaptureSessionState.RECORDING) return null
            val writer = activeWriter ?: return null

            val vadDecision = vad.analyzePcm16Le(pcm16Le)
            val sealed = try {
                writer.appendPcm16Le(pcm16Le, isSpeechFrame = vadDecision.isSpeech)
            } catch (_: LowStorageException) {
                lowStorage = true
                return@synchronized null
            } catch (ex: Exception) {
                FdbLogger.e(TAG, "Segment append failed", ex)
                writeFailed = true
                return@synchronized null
            }

            if (sealed != null) {
                onSegmentSealedLocked(sealed)
            }

            stateMachine.updateSnapshot { snap ->
                snap.copy(
                    elapsedMs = writer.totalElapsedMs,
                    currentSeqNo = writer.currentSeqNo,
                    isSpeechActive = vadDecision.isSpeech,
                    vadLevel = vadDecision.normalizedLevel,
                    pendingUploadCount = uploadQueue.pendingCount(),
                )
            }
            sealed
        }

        if (lowStorage) {
            handleLowStorage()
            return null
        }
        if (writeFailed) {
            handleSegmentWriteError()
            return null
        }
        return sealedResult
    }

    /**
     * Layer 2: Handles Android AudioFocus changes without losing any in-flight segment.
     */
    fun onAudioFocusEvent(event: AudioFocusEvent) {
        when (event) {
            AudioFocusEvent.LOSS_TRANSIENT -> {
                interruptCapture(
                    reason = CaptureInterruptionReason.AUDIOFOCUS_LOSS_TRANSIENT,
                    transitionReason = "audiofocus_loss_transient",
                )
            }
            AudioFocusEvent.LOSS_TRANSIENT_CAN_DUCK -> {
                // Keep recording if desired, or treat transient ducking as non-destructive notice.
                FdbLogger.i(TAG, "AudioFocus transient duck received; maintaining uninterrupted capture")
            }
            AudioFocusEvent.LOSS -> {
                interruptCapture(
                    reason = CaptureInterruptionReason.AUDIOFOCUS_LOSS,
                    transitionReason = "audiofocus_loss",
                )
            }
            AudioFocusEvent.GAIN -> {
                if (!inPhoneCall && stateMachine.currentState == CaptureSessionState.INTERRUPTED) {
                    resumeAfterInterruption("audiofocus_gain")
                }
            }
        }
    }

    /**
     * Layer 2: Handles incoming/outgoing telephony interruptions without losing segments.
     */
    fun onPhoneCallStateChanged(inCall: Boolean) {
        inPhoneCall = inCall
        if (inCall) {
            interruptCapture(
                reason = CaptureInterruptionReason.PHONE_CALL,
                transitionReason = "phone_call_started",
            )
        } else if (stateMachine.currentState == CaptureSessionState.INTERRUPTED) {
            resumeAfterInterruption("phone_call_ended")
        }
    }

    /**
     * Layer 3: Handles Bluetooth SCO/BLE/Wired/USB microphone hot-swap without dropping segments.
     */
    fun onRouteChanged(newDevice: AudioInputDevice): Boolean {
        val currentState = stateMachine.currentState
        if (currentState != CaptureSessionState.RECORDING) {
            activeDevice = newDevice
            stateMachine.updateSnapshot {
                it.copy(activeRoute = newDevice.kind, activeDeviceLabel = newDevice.label)
            }
            return false
        }

        val previous = activeDevice
        if (previous.kind == newDevice.kind && previous.id == newDevice.id) {
            return false
        }

        val seqAtChange = activeWriter?.currentSeqNo ?: stateMachine.snapshot.value.currentSeqNo
        val routeEvent = AudioRouteChangeEvent(
            fromRoute = previous.kind,
            toRoute = newDevice.kind,
            deviceLabel = newDevice.label,
            timestampMs = clockMs(),
            segmentSeqNo = seqAtChange,
        )

        if (!stateMachine.transition(CaptureSessionState.RECONNECTING, "route_hot_swap_begin") { snap ->
                snap.copy(
                    activeRoute = newDevice.kind,
                    activeDeviceLabel = newDevice.label,
                    routeHistory = snap.routeHistory + routeEvent,
                )
            }
        ) {
            return false
        }

        activeDevice = newDevice
        hardwareEffectsController.release()
        val rebound = audioInputSource.rebind(newDevice)
        if (!rebound) {
            sealAndEnqueueSafely()
            stateMachine.transition(CaptureSessionState.INTERRUPTED, "route_rebind_failed") {
                it.copy(interruptionReason = CaptureInterruptionReason.ROUTE_UNAVAILABLE)
            }
            return false
        }

        val hwStatus = hardwareEffectsController.attach(audioInputSource.audioSessionId)
        foregroundController.updateNotification(
            ForegroundCaptureNotification(
                title = "Recording active",
                detail = newDevice.label,
                pendingSegments = uploadQueue.pendingCount(),
            ),
        )
        return stateMachine.transition(CaptureSessionState.RECORDING, "route_hot_swap_complete") {
            it.copy(hardwareEffects = hwStatus, errorCode = null)
        }
    }

    /**
     * Manually resumes an interrupted capture session (e.g., after permanent focus loss).
     */
    fun resumeFromInterruption(): Boolean {
        if (stateMachine.currentState != CaptureSessionState.INTERRUPTED) return false
        return resumeAfterInterruption("manual_resume")
    }

    /**
     * Layer 5 & 6: Flushes due offline segments to the FDBase control plane, lazily creating
     * the remote capture session if recording began offline.
     */
    suspend fun flushPendingUploads(
        endpoint: ServerEndpoint? = activeEndpoint,
        forceAll: Boolean = false,
    ): SegmentUploadFlushReport {
        val target = endpoint ?: return SegmentUploadFlushReport(0, 0, 0, uploadQueue.pendingCount())
        ensureRemoteSessionRegistered(target)
        val report = uploadQueue.flushDue(
            endpoint = target,
            syncClient = syncClient,
            forceAll = forceAll,
        )
        stateMachine.updateSnapshot { it.copy(pendingUploadCount = report.remainingCount) }
        return report
    }

    /**
     * Layer 6: Seals final audio segment, flushes pending segments, computes session `env32:v1`,
     * calls `POST /api/v1/meetings/capture-sessions/{id}/finalize`, and releases audio resources.
     */
    suspend fun finalizeCapture(
        endpoint: ServerEndpoint? = activeEndpoint,
        title: String? = activeTitle,
        consentAck: Boolean = false,
    ): VoiceCaptureFinalizeOutcome {
        val snap = stateMachine.snapshot.value
        val localSessionId = snap.localSessionId ?: "unknown"
        stateMachine.transition(CaptureSessionState.FINALIZING, "finalize_requested")

        audioInputSource.stop()
        hardwareEffectsController.release()
        audioRouteMonitor.stopMonitoring()
        phoneCallObserver.stopObserving()
        audioFocusController.abandonFocus()

        sealAndEnqueueSafely()

        val writer = activeWriter
        val sessionFingerprint = writer?.computeSessionFingerprint() ?: AudioFingerprint.ALL_ZERO_ENV32_V1
        val totalDurationMs = writer?.totalElapsedMs ?: snap.elapsedMs
        val sealedCount = stateMachine.snapshot.value.sealedSegmentCount

        var flushReport: SegmentUploadFlushReport? = null
        var serverSession: CaptureSessionInfo? = null
        var remoteSessionId = stateMachine.snapshot.value.remoteSessionId

        if (endpoint != null) {
            remoteSessionId = ensureRemoteSessionRegistered(endpoint) ?: remoteSessionId
            flushReport = uploadQueue.flushDue(
                endpoint = endpoint,
                syncClient = syncClient,
                forceAll = true,
            )
            if (!remoteSessionId.isNullOrBlank()) {
                val finalizeReq = FinalizeCaptureSessionRequest(
                    endedAt = Instant.ofEpochMilli(clockMs()).toString(),
                    audioFingerprint = sessionFingerprint,
                    totalSegments = sealedCount,
                    totalDurationMs = totalDurationMs,
                    title = title,
                    consentAck = consentAck,
                    autoTranscribe = true,
                )
                when (val res = syncClient.finalizeCaptureSession(endpoint, remoteSessionId, finalizeReq)) {
                    is AppResult.Success -> serverSession = res.value
                    is AppResult.Failure -> {
                        FdbLogger.w(TAG, "Finalize remote call failed; local segments preserved in queue")
                    }
                }
            }
        }

        foregroundController.stopForegroundCapture()
        synchronized(captureIoLock) {
            activeWriter = null
            inPhoneCall = false
        }

        stateMachine.transition(CaptureSessionState.IDLE, "finalize_complete") { current ->
            current.copy(
                meetingId = serverSession?.meetingId ?: current.meetingId,
                pendingUploadCount = uploadQueue.pendingCount(),
                isSpeechActive = false,
                vadLevel = 0f,
                interruptionReason = null,
                lastFingerprint = sessionFingerprint,
            )
        }

        return VoiceCaptureFinalizeOutcome(
            localSessionId = localSessionId,
            remoteSessionId = remoteSessionId,
            sealedSegments = sealedCount,
            sessionFingerprint = sessionFingerprint,
            uploadReport = flushReport,
            serverSession = serverSession,
        )
    }

    /**
     * Layer 6 explicit `personal-*` promotion gate (`POST /api/v1/meetings/{id}/promote`).
     *
     * Enforces that promotion NEVER runs implicitly: requires `userConfirmed == true` and
     * a non-blank target space (`targetSpaceId` or `targetSpaceSlug`).
     */
    suspend fun promoteMeetingExplicitly(
        endpoint: ServerEndpoint,
        meetingId: String,
        options: MeetingPromotionOptions,
        userConfirmed: Boolean,
    ): AppResult<PromotedMeetingInfo> {
        if (!userConfirmed) {
            return AppResult.Failure(
                HumanErrorPresenter.present(
                    ErrorCause.Unexpected(IllegalStateException("Explicit confirmation required")),
                    ErrorLocale.ZH,
                ),
            )
        }
        val hasTarget = !options.targetSpaceId.isNullOrBlank() || !options.targetSpaceSlug.isNullOrBlank()
        if (meetingId.isBlank() || !hasTarget) {
            return AppResult.Failure(
                HumanErrorPresenter.present(
                    ErrorCause.Unexpected(IllegalArgumentException("Target space is required for promotion")),
                    ErrorLocale.ZH,
                ),
            )
        }

        val req = PromoteMeetingRequest(
            targetSpaceId = options.targetSpaceId?.trim()?.takeIf { it.isNotEmpty() },
            targetSpaceSlug = options.targetSpaceSlug?.trim()?.takeIf { it.isNotEmpty() },
            stripRawAudio = options.stripRawAudio,
            redactSpeakers = options.redactSpeakers,
            includeVoiceprintMatches = options.includeVoiceprintMatches,
            note = options.note?.trim()?.takeIf { it.isNotEmpty() },
        )
        val idempotencyKey = "promote-${meetingId}-${options.targetSpaceSlug ?: options.targetSpaceId}"
        return syncClient.promoteMeeting(
            endpoint = endpoint,
            meetingId = meetingId,
            request = req,
            idempotencyKey = idempotencyKey,
        )
    }

    private fun interruptCapture(
        reason: CaptureInterruptionReason,
        transitionReason: String,
    ) {
        val state = stateMachine.currentState
        if (state != CaptureSessionState.RECORDING && state != CaptureSessionState.RECONNECTING) {
            return
        }

        audioInputSource.stop()
        hardwareEffectsController.release()
        // Seal current segment immediately so zero audio is lost across phone call / transient focus loss.
        sealAndEnqueueSafely()

        foregroundController.updateNotification(
            ForegroundCaptureNotification(
                title = "Recording paused",
                detail = "Interrupted — waiting to resume safely",
                isInterrupted = true,
                pendingSegments = uploadQueue.pendingCount(),
            ),
        )

        stateMachine.transition(CaptureSessionState.INTERRUPTED, transitionReason) { snap ->
            snap.copy(
                interruptionCount = snap.interruptionCount + 1,
                interruptionReason = reason,
                isSpeechActive = false,
                vadLevel = 0f,
                pendingUploadCount = uploadQueue.pendingCount(),
                currentSeqNo = activeWriter?.currentSeqNo ?: snap.currentSeqNo,
            )
        }
    }

    private fun resumeAfterInterruption(transitionReason: String): Boolean {
        if (!stateMachine.transition(CaptureSessionState.RECONNECTING, "${transitionReason}_reconnecting")) {
            return false
        }

        val device = audioRouteMonitor.currentInputDevice()
        activeDevice = device
        val restarted = audioInputSource.start(
            sampleRateHz = writerConfig.sampleRateHz,
            preferredDevice = device,
            onPcmFrame = ::onPcmFrame,
        )
        if (!restarted) {
            stateMachine.transition(CaptureSessionState.INTERRUPTED, "${transitionReason}_restart_failed")
            return false
        }

        val hwStatus = hardwareEffectsController.attach(audioInputSource.audioSessionId)
        foregroundController.updateNotification(
            ForegroundCaptureNotification(
                title = "Recording active",
                detail = device.label,
                isInterrupted = false,
                pendingSegments = uploadQueue.pendingCount(),
            ),
        )

        return stateMachine.transition(CaptureSessionState.RECORDING, "${transitionReason}_resumed") { snap ->
            snap.copy(
                activeRoute = device.kind,
                activeDeviceLabel = device.label,
                hardwareEffects = hwStatus,
                interruptionReason = null,
                errorCode = null,
                currentSeqNo = activeWriter?.currentSeqNo ?: snap.currentSeqNo,
            )
        }
    }

    private fun sealAndEnqueueSafely(): SealedAudioSegment? = synchronized(captureIoLock) {
        val state = stateMachine.currentState
        if (state == CaptureSessionState.IDLE) return null
        val writer = activeWriter ?: return null
        val sealed = runCatching { writer.sealCurrentSegment() }.getOrElse { ex ->
            FdbLogger.w(TAG, "Failed to seal buffered audio segment", ex)
            null
        }
        if (sealed != null) {
            onSegmentSealedLocked(sealed)
        }
        sealed
    }

    private fun onSegmentSealedLocked(segment: SealedAudioSegment) {
        val remoteId = stateMachine.snapshot.value.remoteSessionId
        uploadQueue.enqueue(segment, remoteSessionId = remoteId)
        stateMachine.updateSnapshot { snap ->
            snap.copy(
                sealedSegmentCount = snap.sealedSegmentCount + 1,
                currentSeqNo = activeWriter?.currentSeqNo ?: (segment.seqNo + 1),
                pendingUploadCount = uploadQueue.pendingCount(),
                lastFingerprint = segment.audioFingerprint,
            )
        }
    }

    private fun handleLowStorage() {
        audioInputSource.stop()
        hardwareEffectsController.release()
        foregroundController.stopForegroundCapture()
        audioFocusController.abandonFocus()
        stateMachine.transition(CaptureSessionState.ERROR, "low_storage") {
            it.copy(
                errorCode = VoiceCaptureErrorCode.LOW_STORAGE,
                isSpeechActive = false,
                vadLevel = 0f,
            )
        }
    }

    private fun handleSegmentWriteError() {
        audioInputSource.stop()
        hardwareEffectsController.release()
        foregroundController.stopForegroundCapture()
        audioFocusController.abandonFocus()
        stateMachine.transition(CaptureSessionState.ERROR, "segment_write_failed") {
            it.copy(
                errorCode = VoiceCaptureErrorCode.SEGMENT_WRITE_FAILED,
                isSpeechActive = false,
                vadLevel = 0f,
            )
        }
    }

    private suspend fun ensureRemoteSessionRegistered(endpoint: ServerEndpoint): String? {
        val snap = stateMachine.snapshot.value
        val existing = snap.remoteSessionId
        if (!existing.isNullOrBlank()) return existing
        val localId = snap.localSessionId ?: return null

        val createReq = CreateCaptureSessionRequest(
            spaceId = activeSpaceId,
            spaceSlug = activeSpaceSlug,
            deviceId = activeDeviceId,
            sourceType = CaptureSourceType.MOBILE_ANDROID,
            channelLayout = CaptureChannelLayout.MONO,
            startedAt = snap.startedAtMs?.let { Instant.ofEpochMilli(it).toString() },
            title = activeTitle,
        )
        return when (val res = syncClient.createCaptureSession(endpoint, createReq)) {
            is AppResult.Success -> {
                val createdId = res.value.id
                uploadQueue.bindRemoteSessionId(localId, createdId)
                stateMachine.updateSnapshot { it.copy(remoteSessionId = createdId) }
                createdId
            }
            is AppResult.Failure -> null
        }
    }

    /**
     * Immediately aborts any active recording without sealing or uploading tail audio,
     * transitioning cleanly back to `IDLE` BEFORE releasing audio resources and clearing
     * `activeWriter` under `captureIoLock` so concurrent audio callbacks cannot race with teardown.
     */
    fun abortCapture(reason: String = "aborted") {
        captureGeneration.incrementAndGet()
        stateMachine.forceResetToIdle(reason)
        // Stop audio input outside captureIoLock so an in-flight audio thread can finish cleanly without deadlock.
        audioInputSource.stop()
        synchronized(captureIoLock) {
            activeWriter = null
            activeEndpoint = null
            activeSpaceId = null
            activeSpaceSlug = null
            activeTitle = null
            inPhoneCall = false
            vad.reset()
            stateMachine.forceResetToIdle(reason)
        }
        hardwareEffectsController.release()
        audioRouteMonitor.stopMonitoring()
        phoneCallObserver.stopObserving()
        audioFocusController.abandonFocus()
        foregroundController.stopForegroundCapture()
    }

    /**
     * Aborts any active recording first (stopping the mic before touching disk) and then
     * physically wipes the offline upload queue and all local WAV files under `captureIoLock`
     * so even a delayed audio thread (e.g., after `join` timeout) can never recreate files on disk.
     */
    fun abortAndPurgeStorage(reason: String = "logout_purge") {
        abortCapture(reason)
        synchronized(captureIoLock) {
            activeWriter = null
            stateMachine.forceResetToIdle(reason)
            uploadQueue.clearAllAndDeleteFiles()
            runCatching {
                if (storageRootDir.exists()) {
                    storageRootDir.deleteRecursively()
                }
            }
        }
    }

    companion object {
        private const val TAG = "VoiceCaptureEngine"
        private val SAFE_SERVER_ID_CHARS = Regex("[^A-Za-z0-9_-]")

        /**
         * Resolves a physically isolated per-server voice capture root directory under `baseDir`.
         */
        fun serverStorageDir(baseDir: File, serverId: String): File {
            val cleaned = serverId.trim().replace(SAFE_SERVER_ID_CHARS, "_")
            val folder = if (cleaned.isEmpty()) "default" else cleaned
            return File(baseDir, folder)
        }
    }
}
