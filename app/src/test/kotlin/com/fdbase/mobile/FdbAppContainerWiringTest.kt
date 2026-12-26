package com.fdbase.mobile

import com.fdbase.mobile.core.voicecapture.AndroidPhoneCallStateObserver
import com.fdbase.mobile.core.voicecapture.NoOpPhoneCallStateObserver
import com.fdbase.mobile.core.voicecapture.PhoneCallStateObserver
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Verifies production DI wiring in [FdbAppContainer] so voice capture never silently falls back
 * to [NoOpPhoneCallStateObserver].
 */
class FdbAppContainerWiringTest {

    @Test
    fun `production FdbAppContainer injects AndroidPhoneCallStateObserver into VoiceCaptureEngine`() {
        val repoRoot = locateAndroidRoot()
        val containerFile = File(repoRoot, "app/src/main/kotlin/com/fdbase/mobile/FdbAppContainer.kt")
        assertTrue(containerFile.isFile, "Expected FdbAppContainer.kt at ${containerFile.path}")

        val source = containerFile.readText()
        assertFalse(
            source.contains("NoOpPhoneCallStateObserver"),
            "Production FdbAppContainer must not reference NoOpPhoneCallStateObserver",
        )

        val engineBlock = extractConstructorCallBlock(source, "VoiceCaptureEngine")
        assertTrue(engineBlock != null, "Expected VoiceCaptureEngine(...) construction in FdbAppContainer")
        assertTrue(
            engineBlock!!.contains("phoneCallObserver = AndroidPhoneCallStateObserver(appContext)"),
            "FdbAppContainer must explicitly wire phoneCallObserver = AndroidPhoneCallStateObserver(appContext), got:\n$engineBlock",
        )
    }

    @Test
    fun `AndroidPhoneCallStateObserver is a concrete PhoneCallStateObserver distinct from NoOp`() {
        assertTrue(PhoneCallStateObserver::class.java.isAssignableFrom(AndroidPhoneCallStateObserver::class.java))
        assertFalse(AndroidPhoneCallStateObserver::class.java == NoOpPhoneCallStateObserver::class.java)
    }

    private fun extractConstructorCallBlock(source: String, symbol: String): String? {
        val startIdx = source.indexOf("$symbol(")
        if (startIdx < 0) return null
        val openIdx = source.indexOf('(', startIdx)
        var depth = 0
        for (i in openIdx until source.length) {
            when (source[i]) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) {
                        return source.substring(openIdx + 1, i)
                    }
                }
            }
        }
        return null
    }

    private fun locateAndroidRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile && File(dir, "build-logic").isDirectory) {
                return dir
            }
            dir = dir.parentFile
        }
        error("Could not locate repository root directory from ${System.getProperty("user.dir")}")
    }
}
