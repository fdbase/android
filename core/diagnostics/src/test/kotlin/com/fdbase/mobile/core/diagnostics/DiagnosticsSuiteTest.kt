package com.fdbase.mobile.core.diagnostics

import com.fdbase.mobile.core.common.AppDispatchers
import com.fdbase.mobile.core.common.AppResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class DiagnosticsSuiteTest {

    @Serializable
    private data class GoldenFile(
        @SerialName("schema_version")
        val schemaVersion: String,
        val cases: List<GoldenCase>,
    )

    @Serializable
    private data class GoldenCase(
        val id: String,
        val category: String,
        val input: String,
        val expected: String,
        @SerialName("must_not_contain")
        val mustNotContain: List<String>,
    )

    private class TestDispatchers(private val dispatcher: CoroutineDispatcher) : AppDispatchers {
        override val main: CoroutineDispatcher = dispatcher
        override val mainImmediate: CoroutineDispatcher = dispatcher
        override val io: CoroutineDispatcher = dispatcher
        override val default: CoroutineDispatcher = dispatcher
    }

    @Test
    fun `DiagnosticsRedactor passes 100 percent of shared diagnostics-redaction-golden json vectors`() {
        val goldenFile = locateGoldenFile()
        assertTrue(goldenFile.isFile, "Expected shared/contracts/diagnostics-redaction-golden.json at ${goldenFile.absolutePath}")

        val parsed = Json { ignoreUnknownKeys = true }.decodeFromString<GoldenFile>(goldenFile.readText(Charsets.UTF_8))
        assertEquals("fdbase.diagnostics.redaction.golden/v1", parsed.schemaVersion)
        assertEquals(8, parsed.cases.size)

        for (vector in parsed.cases) {
            val actual = DiagnosticsRedactor.redact(vector.input)
            assertEquals(vector.expected, actual, "Golden redaction case '${vector.id}' mismatch")
            for (secret in vector.mustNotContain) {
                assertFalse(actual.contains(secret), "Golden case '${vector.id}' leaked '$secret'")
            }
        }
    }

    @Test
    fun `DiagnosticsPreferences defaults, install_id reset, and 24h telemetry throttle`(@TempDir tempDir: File) {
        val clock = AtomicLong(1_700_000_000_000L)
        val prefs = DiagnosticsPreferences(baseDir = tempDir, clockEpochMs = { clock.get() })

        val initial = prefs.load()
        assertTrue(initial.crashReportingEnabled)
        assertTrue(initial.telemetryEnabled)
        assertEquals(DiagnosticsPreferencesSnapshot.DEFAULT_INGEST_BASE_URL, initial.ingestBaseUrl)
        assertTrue(initial.installId.isNotBlank())

        // Reset install ID generates a new UUID
        val reset = prefs.resetInstallId()
        assertNotEquals(initial.installId, reset.installId)

        // 24h telemetry throttle
        assertTrue(prefs.shouldSendTelemetryNow())
        prefs.markTelemetrySent()
        assertFalse(prefs.shouldSendTelemetryNow())
        clock.addAndGet(DiagnosticsPreferences.TELEMETRY_THROTTLE_INTERVAL_MS - 1_000L)
        assertFalse(prefs.shouldSendTelemetryNow())
        clock.addAndGet(1_000L)
        assertTrue(prefs.shouldSendTelemetryNow())
    }

    @Test
    fun `FDBCrashHandler atomically writes redacted pending crash, supports discard, and delegates to original handler`(
        @TempDir tempDir: File,
    ) {
        val prefs = DiagnosticsPreferences(baseDir = tempDir)
        val delegated = AtomicBoolean(false)
        val previous = Thread.UncaughtExceptionHandler { _, _ -> delegated.set(true) }

        val handler = FDBCrashHandler(
            preferences = prefs,
            appVersion = "1.0.0",
            osVersion = "Android 15 (API 35)",
            previousHandler = previous,
            idGenerator = { "crash-test-01" },
        )

        val secretKey = "fdb_" + "pat_0123456789abcdef0123"
        handler.uncaughtException(
            Thread.currentThread(),
            IllegalStateException("failed with Bearer supersecretjwt12345 and $secretKey"),
        )

        assertTrue(delegated.get(), "Original UncaughtExceptionHandler must be invoked")
        val pendingFile = File(prefs.crashesDir, "pending-crash-test-01.json")
        assertTrue(pendingFile.isFile, "Expected atomic pending-<id>.json file on disk")

        val listed = prefs.listPendingCrashes()
        assertEquals(1, listed.size)
        assertFalse(listed.first().summary.contains("supersecretjwt12345"))
        assertFalse(listed.first().summary.contains(secretKey))
        assertTrue(listed.first().redactedPayloadJson.contains("[REDACTED]"))
        assertTrue(listed.first().redactedPayloadJson.contains("[REDACTED_KEY]"))

        prefs.removePendingCrash("crash-test-01")
        assertTrue(prefs.listPendingCrashes().isEmpty())
    }

    @Test
    fun `DiagnosticsClient offline circuit-breaker short-circuits without hitting network`(@TempDir tempDir: File) = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val prefs = DiagnosticsPreferences(baseDir = tempDir)
            prefs.setIngestBaseUrl(server.url("/").toString().trimEnd('/'))
            val handler = FDBCrashHandler(preferences = prefs, appVersion = "1.0.0", osVersion = "Android 15")
            val report = handler.captureThrowable("main", RuntimeException("boom"))

            val dispatcher = StandardTestDispatcher(testScheduler)
            val client = DiagnosticsClient(
                preferences = prefs,
                isOnlineProvider = { false },
                dispatchers = TestDispatchers(dispatcher),
                appVersion = "1.0.0",
                osVersion = "Android 15",
            )

            assertFalse(client.sendTelemetryIfDue("1.0.0", "Android 15"))
            val crashResult = client.sendPendingCrash(report.id, "note")
            assertTrue(crashResult is AppResult.Failure)
            val fbResult = client.submitFeedback(FeedbackSubmission(FeedbackCategory.BUG, "offline bug"))
            assertTrue(fbResult is AppResult.Failure)

            assertEquals(0, server.requestCount, "Offline circuit-breaker must emit 0 HTTP requests")
            assertEquals(1, prefs.listPendingCrashes().size)
        } finally {
            server.close()
        }
    }

    @Test
    fun `DiagnosticsClient sends L2 Wire v1 payloads to crashes, feedback, and telemetry endpoints`(
        @TempDir tempDir: File,
    ) = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse(code = 200, body = """{"ok":true}"""))
        server.enqueue(MockResponse(code = 200, body = """{"ticket_code":"FDB-AND-7721","received_at":"2026-12-25T15:00:00Z"}"""))
        server.enqueue(MockResponse(code = 200, body = """{"ok":true}"""))
        server.start()

        try {
            val prefs = DiagnosticsPreferences(baseDir = tempDir)
            prefs.setIngestBaseUrl(server.url("/").toString().trimEnd('/'))
            val handler = FDBCrashHandler(preferences = prefs, appVersion = "1.3.0", osVersion = "Android 16")
            val report = handler.captureThrowable("main", RuntimeException("boom"))

            val dispatcher = StandardTestDispatcher(testScheduler)
            val client = DiagnosticsClient(
                preferences = prefs,
                isOnlineProvider = { true },
                dispatchers = TestDispatchers(dispatcher),
                appVersion = "1.3.0",
                osVersion = "Android 16",
            )

            // 1. POST /v1/crashes
            val crashRes = client.sendPendingCrash(report.id, "note with Bearer tok_secret_987654321")
            assertTrue(crashRes is AppResult.Success)
            assertTrue(prefs.listPendingCrashes().isEmpty())

            // 2. POST /v1/feedback
            val sampleKey = "sk" + "-live9876543210abcdefghijklmnop"
            val fbRes = client.submitFeedback(
                FeedbackSubmission(
                    category = FeedbackCategory.PERFORMANCE,
                    description = "slow screen with $sampleKey",
                    contact = "dev@example.com",
                    includeDiagnostics = true,
                    diagnosticsSummary = "app_version=1.3.0",
                ),
            )
            assertTrue(fbRes is AppResult.Success)
            assertEquals("FDB-AND-7721", (fbRes as AppResult.Success).value.ticketCode)

            // 3. POST /v1/telemetry (first sends, second within 24h throttles)
            assertTrue(client.sendTelemetryIfDue("1.3.0", "Android 16"))
            assertFalse(client.sendTelemetryIfDue("1.3.0", "Android 16"))

            assertEquals(3, server.requestCount)
            val r1 = server.takeRequest()
            assertEquals("/v1/crashes", r1.target)
            assertEquals("v1", r1.headers["X-FDB-Wire-Version"])
            val body1 = r1.body?.utf8().orEmpty()
            assertFalse(body1.contains("tok_secret_987654321"))
            assertTrue(body1.contains("[REDACTED]"))

            val r2 = server.takeRequest()
            assertEquals("/v1/feedback", r2.target)
            val body2 = r2.body?.utf8().orEmpty()
            assertFalse(body2.contains(sampleKey))
            assertTrue(body2.contains("[REDACTED_KEY]"))

            val r3 = server.takeRequest()
            assertEquals("/v1/telemetry", r3.target)
            val body3 = r3.body?.utf8().orEmpty()
            assertTrue(body3.contains(""""platform":"android""""))
            assertTrue(body3.contains(""""app_version":"1.3.0""""))
        } finally {
            server.close()
        }
    }

    private fun locateGoldenFile(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            val candidate = File(dir, "shared/contracts/diagnostics-redaction-golden.json")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("Could not locate shared/contracts/diagnostics-redaction-golden.json from ${System.getProperty("user.dir")}")
    }
}
