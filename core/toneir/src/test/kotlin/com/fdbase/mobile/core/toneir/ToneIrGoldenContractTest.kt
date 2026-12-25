package com.fdbase.mobile.core.toneir

import com.fdbase.mobile.core.common.ErrorLocale
import com.fdbase.mobile.core.common.ErrorRecoveryAction
import com.fdbase.mobile.core.common.HumanError
import com.fdbase.mobile.core.model.MobileFallbackMode
import com.fdbase.mobile.core.model.MobileFallbackPolicy
import com.fdbase.mobile.core.model.ToneIrBlock
import com.fdbase.mobile.core.model.ToneIrBlockKind
import com.fdbase.mobile.core.model.ToneIrChartKind
import com.fdbase.mobile.core.model.ToneIrDocument
import com.fdbase.mobile.core.model.ToneIrValidationResult
import com.fdbase.mobile.core.model.UiManifestSlot
import com.fdbase.mobile.core.model.UiManifestSlotMeta
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class ToneIrGoldenContractTest {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private val goldenRoot: JsonObject by lazy {
        val goldenFile = locateGoldenContractFile()
        assertTrue(goldenFile.isFile, "Expected golden contract at ${goldenFile.absolutePath}")
        json.parseToJsonElement(goldenFile.readText(Charsets.UTF_8)).jsonObject
    }

    @Test
    fun `all positive golden documents pass validation and cover all 14 blocks and 9 charts`() {
        val docs = goldenRoot.getValue("golden_documents").jsonArray
        assertTrue(docs.size >= 2, "Expected at least 2 positive golden documents")

        val observedBlocks = mutableSetOf<ToneIrBlockKind>()
        val observedCharts = mutableSetOf<ToneIrChartKind>()

        for (entry in docs) {
            val obj = entry.jsonObject
            val name = obj.getValue("name").jsonPrimitive.content
            val expectedValid = obj.getValue("expectedValid").jsonPrimitive.boolean
            val docEl = obj.getValue("doc")

            assertTrue(expectedValid, "Golden document $name should expect valid")

            val rawValidation = DefaultToneIrValidator.validateJsonElement(docEl)
            assertTrue(
                rawValidation is ToneIrValidationResult.Valid,
                "Expected golden doc '$name' to pass raw JSON validation, got: $rawValidation",
            )

            val parsed = DefaultToneIrValidator.parseAndValidate(docEl.toString())
            assertTrue(
                parsed is ToneIrParseResult.Valid,
                "Expected golden doc '$name' to parse & validate cleanly, got: $parsed",
            )
            val document = (parsed as ToneIrParseResult.Valid).document
            val typedValidation = DefaultToneIrValidator.validate(document)
            assertTrue(
                typedValidation is ToneIrValidationResult.Valid,
                "Expected typed validation to pass for '$name', got: $typedValidation",
            )

            collectBlockAndChartKinds(document, observedBlocks, observedCharts)
        }

        assertEquals(
            ToneIrBlockKind.entries.toSet(),
            observedBlocks,
            "Golden documents must cover all 14 canonical L1 Tone IR blocks",
        )
        assertEquals(
            ToneIrChartKind.entries.toSet(),
            observedCharts,
            "Golden documents must cover all 9 canonical L1 Tone IR chart kinds",
        )
    }

    @Test
    fun `all 9 negative security vectors fail validation with expected reason`() {
        val cases = goldenRoot.getValue("negative_validation_cases").jsonArray
        assertEquals(9, cases.size, "Expected all 9 negative validation cases from golden contract")

        for (entry in cases) {
            val obj = entry.jsonObject
            val name = obj.getValue("name").jsonPrimitive.content
            val expectedValid = obj.getValue("expectedValid").jsonPrimitive.boolean
            val expectedReason = obj.getValue("expectedErrorContains").jsonPrimitive.content
            val docEl = obj.getValue("doc")

            assertTrue(!expectedValid, "Negative case '$name' should have expectedValid=false")

            val result = DefaultToneIrValidator.validateJsonElement(docEl)
            assertTrue(
                result is ToneIrValidationResult.Invalid,
                "Expected negative case '$name' to FAIL validation, but got: $result",
            )
            val invalid = result as ToneIrValidationResult.Invalid
            val combinedMessages = invalid.issues.joinToString(" | ") { "${it.code}: ${it.message}" }
            assertTrue(
                combinedMessages.contains(expectedReason, ignoreCase = true),
                "Case '$name': expected error containing '$expectedReason', got: $combinedMessages",
            )
        }
    }

    @Test
    fun `all ui-manifest mobile degradation golden cases resolve accurately`() {
        val cases = goldenRoot.getValue("ui_manifest_mobile_degradation_cases").jsonArray
        assertTrue(cases.size >= 4, "Expected at least 4 ui-manifest mobile degradation cases")

        for (entry in cases) {
            val obj = entry.jsonObject
            val name = obj.getValue("name").jsonPrimitive.content
            val expectedBehavior = obj.getValue("expectedMobileBehavior").jsonPrimitive.content
            val slot = json.decodeFromJsonElement<UiManifestSlot>(obj.getValue("slotContribution"))

            val decision = UiManifestMobileResolver.resolve(
                slot = slot,
                allowedEntryOrigins = listOf("https://office.fdbase.example"),
            )

            when (expectedBehavior) {
                "render_native_l1" -> {
                    assertTrue(
                        decision is UiManifestSlotDecision.RenderNativeL1,
                        "Case '$name' expected RenderNativeL1, got $decision",
                    )
                    assertNotNull((decision as UiManifestSlotDecision.RenderNativeL1).document)
                }

                "render_summary_card" -> {
                    assertTrue(
                        decision is UiManifestSlotDecision.RenderSummaryCard,
                        "Case '$name' expected RenderSummaryCard, got $decision",
                    )
                    val card = decision as UiManifestSlotDecision.RenderSummaryCard
                    assertEquals(MobileFallbackMode.SUMMARY_CARD, card.fallback.mode)
                    assertEquals(slot.entryUrl, card.safeEntryUrl)
                }

                "hide_slot" -> {
                    assertTrue(
                        decision is UiManifestSlotDecision.HideSlot,
                        "Case '$name' expected HideSlot, got $decision",
                    )
                }

                else -> error("Unexpected expectedMobileBehavior '$expectedBehavior'")
            }
        }
    }

    @Test
    fun `pm milestones timeline L1 Tone IR golden contract parses 100 percent natively with zero issues`() {
        val docs = goldenRoot.getValue("golden_documents").jsonArray
        val pmEntry = docs
            .map { it.jsonObject }
            .firstOrNull { it.getValue("name").jsonPrimitive.content == "pm.milestones.timeline" }
        assertNotNull(pmEntry, "Expected pm.milestones.timeline in golden_documents")

        val docEl = requireNotNull(pmEntry).getValue("doc")
        val parsed = DefaultToneIrValidator.parseAndValidate(docEl.toString())
        assertTrue(parsed is ToneIrParseResult.Valid, "Expected pm.milestones.timeline to parse cleanly, got $parsed")
        val valid = parsed as ToneIrParseResult.Valid
        assertEquals(6, valid.validation.blockCount)
        assertEquals(2, valid.validation.maxDepth)

        val observedBlocks = mutableSetOf<ToneIrBlockKind>()
        val observedCharts = mutableSetOf<ToneIrChartKind>()
        val observedOntologyUris = mutableSetOf<String>()
        val observedActionUris = mutableSetOf<String>()

        fun inspect(block: ToneIrBlock) {
            val kind = block.kind
            assertNotNull(kind, "Unexpected unknown Tone IR block type '${block.type}'")
            observedBlocks.add(requireNotNull(kind))
            block.chart?.let { spec ->
                val chartKind = spec.kind
                assertNotNull(chartKind, "Unexpected unknown Tone IR chart type '${spec.chartType}'")
                observedCharts.add(requireNotNull(chartKind))
            }
            block.binding?.ontologyUri?.let(observedOntologyUris::add)
            block.action?.actionUri?.let(observedActionUris::add)
            block.children.forEach(::inspect)
        }
        valid.document.topLevelBlocks().forEach(::inspect)

        assertEquals(
            setOf(
                ToneIrBlockKind.AppPage,
                ToneIrBlockKind.MetricStrip,
                ToneIrBlockKind.ChartBlock,
                ToneIrBlockKind.DataGridBlock,
                ToneIrBlockKind.DiffReviewBlock,
                ToneIrBlockKind.ApprovalActionCard,
            ),
            observedBlocks,
        )
        assertEquals(setOf(ToneIrChartKind.BreakdownBar), observedCharts)
        assertEquals(setOf("ontology://pm/pm_milestone"), observedOntologyUris)
        assertEquals(setOf("action://pm/reschedule_work_item_cycle"), observedActionUris)

        val nativeSlot = UiManifestSlot(
            id = "pm.milestones.timeline",
            slot = "view.route",
            extension = "ext-pm",
            title = "Project Milestones",
            titleZh = "项目里程碑与排期风险",
            renderTier = "l1_block",
            meta = UiManifestSlotMeta(
                platforms = listOf("web", "desktop", "mobile"),
                toneIr = valid.document,
            ),
        )
        val decision = UiManifestMobileResolver.resolve(nativeSlot)
        assertTrue(decision is UiManifestSlotDecision.RenderNativeL1)
        assertEquals(valid.document, (decision as UiManifestSlotDecision.RenderNativeL1).document)
    }

    @Test
    fun `ext-pm heavy Gantt L2 iframe slot degrades to native summary card for both shorthand and object fallback`() {
        val shorthandJson = """
            {
              "id": "ext-pm-gantt-timeline",
              "slot": "view.route",
              "extension": "ext-pm",
              "title": "Project Gantt Timeline",
              "title_zh": "项目甘特时间线",
              "path": "/ext/pm/timeline",
              "order": 30,
              "render_tier": "l2_iframe",
              "entry_url": "/apps/ext-pm/index.html",
              "meta": {
                "platforms": ["web", "desktop"],
                "mobile_fallback": "summary_card"
              }
            }
        """.trimIndent()

        val slot = json.decodeFromString<UiManifestSlot>(shorthandJson)
        val decision = UiManifestMobileResolver.resolve(slot)
        assertTrue(
            decision is UiManifestSlotDecision.RenderSummaryCard,
            "Expected ext-pm heavy Gantt L2 iframe to degrade to RenderSummaryCard, got $decision",
        )
        val card = decision as UiManifestSlotDecision.RenderSummaryCard
        assertEquals("ext-pm", card.slot.extension)
        assertEquals(MobileFallbackMode.SUMMARY_CARD, card.fallback.mode)
        assertEquals("/apps/ext-pm/index.html", card.safeEntryUrl)

        val proxyUrlCheck = UiManifestMobileResolver.validateUiEntryUrl("/api/v1/ext/routes/ext-pm/boards/b-1/timeline")
        assertTrue(proxyUrlCheck is UiEntryUrlValidationResult.Valid)
    }

    @Test
    fun `validateUiEntryUrl blocks unsafe schemes, traversal, and disallowed origins`() {
        val allowedOrigins = listOf("https://apps.fdbase.example", "https://office.fdbase.example:8443")

        val safeUrls = listOf(
            "/api/v1/ext/plugin-wopi-office/ui/editor.html",
            "/apps/wire-inspector/index.html",
            "https://apps.fdbase.example/viewer/index.html",
            "https://office.fdbase.example:8443/wopi/edit",
        )
        for (url in safeUrls) {
            val res = UiManifestMobileResolver.validateUiEntryUrl(url, allowedOrigins)
            assertTrue(res is UiEntryUrlValidationResult.Valid, "Expected safe URL '$url', got $res")
        }

        val unsafeUrls = listOf(
            "",
            "http://apps.fdbase.example/insecure.html",
            "javascript:alert(1)",
            "data:text/html,<script>alert(1)</script>",
            "vbscript:msgbox(1)",
            "/api/v1/ext/../../etc/passwd",
            "/api/v1/ext/%2e%2e/secret",
            "//evil.example/phish.html",
            "https://evil.example/editor.html",
            "https://apps.fdbase.example/ok\\..\\bad",
        )
        for (url in unsafeUrls) {
            val res = UiManifestMobileResolver.validateUiEntryUrl(url, allowedOrigins)
            assertTrue(res is UiEntryUrlValidationResult.Invalid, "Expected unsafe URL '$url' rejected, got $res")
        }

        val unsafeSlot = UiManifestSlot(
            id = "bad-wopi",
            slot = "space.previewTab",
            extension = "plugin-bad",
            title = "Bad Slot",
            renderTier = "l2_iframe",
            entryUrl = "javascript:alert(1)",
            meta = UiManifestSlotMeta(
                platforms = listOf("web"),
                mobileFallback = MobileFallbackPolicy(mode = MobileFallbackMode.SUMMARY_CARD),
            ),
        )
        val slotDecision = UiManifestMobileResolver.resolve(unsafeSlot, allowedOrigins)
        assertTrue(slotDecision is UiManifestSlotDecision.Rejected)

        val nonStandardSlot = unsafeSlot.copy(slot = "custom.unknownSlot", entryUrl = "/safe/path.html")
        assertTrue(UiManifestMobileResolver.resolve(nonStandardSlot, allowedOrigins) is UiManifestSlotDecision.Rejected)
    }

    @Test
    fun `edge limits enforce maxBlockDepth 16, maxBlockCount 200, maxRawBytes 512 KiB, and schema version`() {
        // Depth == 16 passes, depth == 17 fails
        val depth16Doc = ToneIrDocument(root = buildNestedBlocks(depth = 16))
        assertTrue(DefaultToneIrValidator.validate(depth16Doc) is ToneIrValidationResult.Valid)

        val depth17Doc = ToneIrDocument(root = buildNestedBlocks(depth = 17))
        val depth17Res = DefaultToneIrValidator.validate(depth17Doc)
        assertTrue(depth17Res is ToneIrValidationResult.Invalid)
        assertTrue((depth17Res as ToneIrValidationResult.Invalid).issues.any { it.code == "max_depth_exceeded" })

        // Count == 200 passes, count == 201 fails
        val count200Doc = ToneIrDocument(
            blocks = List(200) { i -> ToneIrBlock(id = "m_$i", type = "MetricStrip", title = "KPI $i") },
        )
        assertTrue(DefaultToneIrValidator.validate(count200Doc) is ToneIrValidationResult.Valid)

        val count201Doc = ToneIrDocument(
            blocks = List(201) { i -> ToneIrBlock(id = "m_$i", type = "MetricStrip", title = "KPI $i") },
        )
        val count201Res = DefaultToneIrValidator.validate(count201Doc)
        assertTrue(count201Res is ToneIrValidationResult.Invalid)
        assertTrue((count201Res as ToneIrValidationResult.Invalid).issues.any { it.code == "max_block_count_exceeded" })

        // Raw bytes > 512 KiB fails
        val oversizedPayload = buildString {
            append("""{"schema_version":"tone.blocks/v1","blocks":[{"type":"MetricStrip","title":"""")
            append("a".repeat(ToneIrDocument.MAX_RAW_BYTES + 64))
            append(""""}]}""")
        }
        val bytesRes = DefaultToneIrValidator.validateRawJson(oversizedPayload)
        assertTrue(bytesRes is ToneIrValidationResult.Invalid)
        assertTrue((bytesRes as ToneIrValidationResult.Invalid).issues.any { it.code == "max_raw_bytes_exceeded" })

        // Schema version mismatch fails
        val badSchemaDoc = ToneIrDocument(
            schemaVersion = "tone.blocks/v2",
            blocks = listOf(ToneIrBlock(id = "m_0", type = "MetricStrip", title = "KPI")),
        )
        val schemaRes = DefaultToneIrValidator.validate(badSchemaDoc)
        assertTrue(schemaRes is ToneIrValidationResult.Invalid)
        assertTrue((schemaRes as ToneIrValidationResult.Invalid).issues.any { it.code == "invalid_schema_version" })
    }

    @Test
    fun `HumanError maps cleanly to calm L0 ToneErrorUiModel keeping diagnostic isolated`() {
        val error = HumanError(
            title = "此视图暂时无法展示",
            message = "视图内容未通过安全校验。",
            recoveryAction = ErrorRecoveryAction.RETRY,
            diagnostic = "xss_payload @ blocks[0].title",
        )
        val uiModel = error.toToneErrorUiModel(ErrorLocale.ZH)
        assertEquals("此视图暂时无法展示", uiModel.title)
        assertEquals("视图内容未通过安全校验。", uiModel.message)
        assertEquals("重新加载", uiModel.actionLabel)
        assertEquals("xss_payload @ blocks[0].title", uiModel.diagnostic)
    }

    private fun buildNestedBlocks(depth: Int): ToneIrBlock {
        var current = ToneIrBlock(id = "leaf", type = "MetricStrip", title = "Leaf")
        for (d in (depth - 1) downTo 1) {
            current = ToneIrBlock(
                id = "node_$d",
                type = "AppPage",
                title = "Level $d",
                children = listOf(current),
            )
        }
        return current
    }

    private fun collectBlockAndChartKinds(
        document: ToneIrDocument,
        blocks: MutableSet<ToneIrBlockKind>,
        charts: MutableSet<ToneIrChartKind>,
    ) {
        fun visit(block: ToneIrBlock) {
            block.kind?.let(blocks::add)
            block.chart?.kind?.let(charts::add)
            block.children.forEach(::visit)
        }
        document.topLevelBlocks().forEach(::visit)
    }

    private fun locateGoldenContractFile(): File {
        val direct = File("../../../shared/contracts/tone-ir-golden.json")
        if (direct.isFile) return direct
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "shared/contracts/tone-ir-golden.json")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        return direct
    }
}
