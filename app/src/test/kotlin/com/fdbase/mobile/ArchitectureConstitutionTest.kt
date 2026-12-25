package com.fdbase.mobile

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Enforces TONE-ANDROID-012 and the immutable Android architecture constitution
 * (docs/ANDROID_CONSTITUTION.md §3):
 * - :core:model remains pure Kotlin JVM with zero android.* / androidx.* imports
 * - :feature:* modules never import or depend on other :feature:* modules
 * - :core:security exclusively owns Tink, Android Keystore, and X509TrustManager APIs
 * - ViewModels NEVER expose public MutableStateFlow or MutableSharedFlow
 * - Strict DAG boundaries for :core:tone and :core:toneir
 * - Manifest & network security baseline invariants
 */
class ArchitectureConstitutionTest {
    private val androidRoot: File by lazy { locateAndroidRoot() }

    @Test
    fun `TONE-ANDROID-012 core-model MUST remain pure Kotlin JVM with zero android or androidx imports`() {
        val modelMainDir = File(androidRoot, "core/model/src/main")
        val ktFiles = collectKotlinFiles(modelMainDir)
        assertTrue(ktFiles.isNotEmpty(), "Expected Kotlin files in :core:model")

        val violations = mutableListOf<String>()
        for (file in ktFiles) {
            for ((index, line) in file.readLines().withIndex()) {
                val trimmed = line.trim()
                if (trimmed.startsWith("import android.") || trimmed.startsWith("import androidx.")) {
                    violations.add("${rel(file)}:${index + 1} -> $trimmed")
                }
            }
        }

        val buildFile = File(androidRoot, "core/model/build.gradle.kts").readText()
        if (!buildFile.contains("fdbase.kotlin.jvm") && !buildFile.contains("kotlin.jvm")) {
            violations.add("core/model/build.gradle.kts must apply pure Kotlin JVM plugin")
        }

        assertTrue(violations.isEmpty(), "Pure JVM violations in :core:model:\n${violations.joinToString("\n")}")
    }

    @Test
    fun `TONE-ANDROID-012 feature modules MUST NOT import or depend on other feature modules`() {
        val featureRoot = File(androidRoot, "feature")
        val featureDirs = featureRoot.listFiles()?.filter { it.isDirectory }.orEmpty()
        assertTrue(featureDirs.isNotEmpty(), "Expected feature modules under android/feature/")

        val violations = mutableListOf<String>()
        val featureDepRegex = Regex("""projects\.feature\.(\w+)|project\(["']:feature:([^"']+)["']\)""")

        for (dir in featureDirs) {
            val ownFeature = dir.name
            for (file in collectKotlinFiles(File(dir, "src"))) {
                for ((index, line) in file.readLines().withIndex()) {
                    val trimmed = line.trim()
                    if (trimmed.startsWith("import com.fdbase.mobile.feature.") &&
                        !trimmed.startsWith("import com.fdbase.mobile.feature.$ownFeature.")
                    ) {
                        violations.add("${rel(file)}:${index + 1} -> $trimmed")
                    }
                }
            }

            val gradleFile = File(dir, "build.gradle.kts")
            if (gradleFile.isFile) {
                for (match in featureDepRegex.findAll(gradleFile.readText())) {
                    val targetFeature = match.groupValues[1].ifEmpty { match.groupValues[2] }
                    if (targetFeature != ownFeature) {
                        violations.add("${rel(gradleFile)} depends on feature '$targetFeature'")
                    }
                }
            }
        }

        assertTrue(violations.isEmpty(), "Cross-feature coupling detected:\n${violations.joinToString("\n")}")
    }

    @Test
    fun `TONE-ANDROID-012 only core-security may touch Keystore, Tink, or X509TrustManager APIs`() {
        val forbiddenSecurityImports = listOf(
            "import com.google.crypto.tink.",
            "import android.security.keystore.",
            "import javax.net.ssl.X509TrustManager",
        )
        val mainFiles = collectAllMainKotlinFiles()
        val violations = mutableListOf<String>()

        for (file in mainFiles) {
            val relative = rel(file)
            if (relative.startsWith("core/security/")) continue
            for ((index, line) in file.readLines().withIndex()) {
                val trimmed = line.trim()
                if (forbiddenSecurityImports.any { trimmed.startsWith(it) }) {
                    violations.add("$relative:${index + 1} -> $trimmed")
                }
            }
        }

        assertTrue(violations.isEmpty(), "Security boundary violation outside :core:security:\n${violations.joinToString("\n")}")
    }

    @Test
    fun `TONE-ANDROID-012 ViewModels MUST NOT expose public MutableStateFlow or MutableSharedFlow`() {
        val mainFiles = collectAllMainKotlinFiles()
        val vmFiles = mainFiles.filter { it.name.endsWith("ViewModel.kt") }
        assertTrue(vmFiles.isNotEmpty(), "Expected ViewModel files in project")

        val mutableFlowPropRegex = Regex(
            """^\s*(?:public\s+|internal\s+)?(?:val|var)\s+\w+\s*(?::\s*Mutable(?:State|Shared)Flow\b|=\s*Mutable(?:State|Shared)Flow\b)""",
        )
        val violations = mutableListOf<String>()

        for (file in vmFiles) {
            for ((index, line) in file.readLines().withIndex()) {
                val trimmed = line.trim()
                if (trimmed.startsWith("private ") || trimmed.startsWith("//")) continue
                if (mutableFlowPropRegex.containsMatchIn(trimmed)) {
                    violations.add("${rel(file)}:${index + 1} exposes non-private mutable flow -> $trimmed")
                }
            }
        }

        assertTrue(violations.isEmpty(), "ViewModel UDF violations:\n${violations.joinToString("\n")}")
    }

    @Test
    fun `core-tone and core-toneir enforce strict DAG dependencies`() {
        val toneGradle = File(androidRoot, "core/tone/build.gradle.kts").readText()
        val forbiddenForTone = listOf(
            "projects.core.common",
            "projects.core.network",
            "projects.core.database",
            "projects.core.security",
            "projects.core.toneir",
            "project(\":core:common\")",
            "project(':core:common')",
            "project(\":core:network\")",
            "project(':core:network')",
            "project(\":core:database\")",
            "project(':core:database')",
            "project(\":core:security\")",
            "project(':core:security')",
            "project(\":core:toneir\")",
            "project(':core:toneir')",
        )
        val violations = mutableListOf<String>()
        for (dep in forbiddenForTone) {
            if (toneGradle.contains(dep)) {
                violations.add(":core:tone must not depend on $dep")
            }
        }

        val toneIrGradle = File(androidRoot, "core/toneir/build.gradle.kts").readText()
        val forbiddenForToneIr = listOf(
            "projects.core.network",
            "projects.core.database",
            "projects.core.security",
            "project(\":core:network\")",
            "project(':core:network')",
            "project(\":core:database\")",
            "project(':core:database')",
            "project(\":core:security\")",
            "project(':core:security')",
        )
        for (dep in forbiddenForToneIr) {
            if (toneIrGradle.contains(dep)) {
                violations.add(":core:toneir must not depend on $dep")
            }
        }

        assertTrue(violations.isEmpty(), "Core DAG violations:\n${violations.joinToString("\n")}")
    }

    @Test
    fun `AndroidManifest and network security config enforce backup, IME, back gesture, and TLS boundaries`() {
        val manifest = File(androidRoot, "app/src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("""android:allowBackup="false""""), "allowBackup must be false")
        assertTrue(manifest.contains("""android:windowSoftInputMode="adjustResize""""), "adjustResize is required for IME")
        assertTrue(manifest.contains("""android:enableOnBackInvokedCallback="true""""), "Predictive Back must be enabled")

        val prodNetSec = File(androidRoot, "app/src/main/res/xml/network_security_config.xml").readText()
        assertTrue(prodNetSec.contains("""cleartextTrafficPermitted="false""""), "Prod network config must forbid cleartext")

        val debugNetSec = File(androidRoot, "app/src/debug/res/xml/network_security_config.xml").readText()
        assertTrue(debugNetSec.contains("127.0.0.1"), "Debug network config must allow 127.0.0.1 for adb reverse E2E")
        assertTrue(debugNetSec.contains("10.0.2.2"), "Debug network config must allow 10.0.2.2 for emulator E2E")
    }

    private fun locateAndroidRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile && File(dir, "build-logic").isDirectory) {
                return dir
            }
            val nested = File(dir, "android")
            if (File(nested, "settings.gradle.kts").isFile && File(nested, "build-logic").isDirectory) {
                return nested
            }
            dir = dir.parentFile
        }
        error("Could not locate android/ root directory from ${System.getProperty("user.dir")}")
    }

    private fun collectAllMainKotlinFiles(): List<File> =
        collectFiles(androidRoot) { file ->
            file.extension == "kt" && file.invariantSeparatorsPath.contains("/src/main/")
        }

    private fun collectKotlinFiles(root: File): List<File> =
        collectFiles(root) { it.extension == "kt" }

    private fun collectFiles(root: File, predicate: (File) -> Boolean): List<File> {
        if (!root.exists()) return emptyList()
        return root.walkTopDown()
            .onEnter { it.name != "build" && it.name != ".gradle" }
            .filter { it.isFile && predicate(it) }
            .toList()
    }

    private fun rel(file: File): String =
        file.relativeTo(androidRoot).invariantSeparatorsPath
}
