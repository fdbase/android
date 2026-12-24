package com.fdbase.mobile

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Enforces the immutable Android engineering constitution (docs/ANDROID_CONSTITUTION.md):
 * - :core:model remains pure Kotlin JVM with zero android.* / androidx.* imports
 * - :feature:* modules never import or depend on other :feature:* modules
 * - Zero deprecated androidx.security:security-crypto / EncryptedSharedPreferences
 * - Zero Material 3 dynamic color or MaterialTheme.colorScheme in :app or :feature:*
 * - Strict DAG boundaries for :core:tone and :core:toneir
 * - Zero KAPT and zero Gson
 */
class ArchitectureConstitutionTest {
    private val androidRoot: File by lazy { locateAndroidRoot() }

    @Test
    fun `core-model MUST remain pure Kotlin JVM with zero android or androidx imports`() {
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
    fun `feature modules MUST NOT import or depend on other feature modules`() {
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
    fun `project MUST NOT use deprecated EncryptedSharedPreferences, security-crypto, Gson, or KAPT`() {
        val forbiddenTokens = listOf(
            "EncryptedSharedPreferences",
            "androidx.security:security-crypto",
            "security-crypto",
            "com.google.gson",
            "kotlin-kapt",
            "org.jetbrains.kotlin.kapt",
        )
        val scanFiles = buildList {
            add(File(androidRoot, "gradle/libs.versions.toml"))
            addAll(collectFiles(androidRoot) { it.name.endsWith(".kt") || it.name.endsWith(".kts") })
        }.filter { it.isFile && !it.path.contains("/build/") && !it.path.contains("/.gradle/") }

        val violations = mutableListOf<String>()
        for (file in scanFiles) {
            if (file.name == "ArchitectureConstitutionTest.kt") continue
            for ((index, line) in file.readLines().withIndex()) {
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("#") || trimmed.startsWith("*")) continue
                for (token in forbiddenTokens) {
                    if (line.contains(token)) {
                        violations.add("${rel(file)}:${index + 1} contains forbidden '$token'")
                    }
                }
            }
        }

        assertTrue(violations.isEmpty(), "Forbidden legacy libraries detected:\n${violations.joinToString("\n")}")
    }

    @Test
    fun `app and feature modules MUST NOT use Material 3 dynamic color or MaterialTheme colorScheme`() {
        val forbiddenUiTokens = listOf(
            "dynamicLightColorScheme",
            "dynamicDarkColorScheme",
            "MaterialTheme.colorScheme",
            "androidx.compose.material3.MaterialTheme",
        )
        val targets = listOf(File(androidRoot, "app/src/main"), File(androidRoot, "feature"))
        val violations = mutableListOf<String>()

        for (target in targets) {
            for (file in collectKotlinFiles(target)) {
                for ((index, line) in file.readLines().withIndex()) {
                    for (token in forbiddenUiTokens) {
                        if (line.contains(token)) {
                            violations.add("${rel(file)}:${index + 1} contains forbidden Material 3 symbol '$token'")
                        }
                    }
                }
            }
        }

        assertTrue(violations.isEmpty(), "Material 3 bleed detected:\n${violations.joinToString("\n")}")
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
