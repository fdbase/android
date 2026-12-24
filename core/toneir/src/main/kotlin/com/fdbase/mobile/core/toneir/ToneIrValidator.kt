package com.fdbase.mobile.core.toneir

import com.fdbase.mobile.core.model.ToneIrBlock
import com.fdbase.mobile.core.model.ToneIrBlockKind
import com.fdbase.mobile.core.model.ToneIrChartKind
import com.fdbase.mobile.core.model.ToneIrDocument
import com.fdbase.mobile.core.model.ToneIrValidationIssue
import com.fdbase.mobile.core.model.ToneIrValidationResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement

interface ToneIrValidator {
    fun validate(document: ToneIrDocument): ToneIrValidationResult
}

sealed interface ToneIrParseResult {
    data class Valid(
        val document: ToneIrDocument,
        val validation: ToneIrValidationResult.Valid,
    ) : ToneIrParseResult

    data class Invalid(
        val validation: ToneIrValidationResult.Invalid,
    ) : ToneIrParseResult
}

/**
 * Static security & schema validator for L1 Tone IR (`tone.blocks/v1`), isomorphic with
 * `server/pkg/extsdk/tone_ir.go` and `shared/contracts/tone-ir-golden.json`.
 */
object DefaultToneIrValidator : ToneIrValidator {
    val FIELD_KEY_REGEX: Regex = Regex("^fld_[a-zA-Z0-9_]{1,60}$")
    val ONTOLOGY_URI_REGEX: Regex = Regex("^ontology://[a-z][a-z0-9_]{0,63}/[a-z][a-z0-9_]{0,63}$")
    val ACTION_URI_REGEX: Regex = Regex("^action://[a-z][a-z0-9_]{0,63}/[a-z][a-z0-9_]{0,63}$")
    val ALLOWED_PAPER_SIZES: Set<String> = setOf("A4", "Letter")

    private val SINGLE_FIELD_KEY_NAMES: Set<String> = setOf(
        "field_key",
        "x_field_key",
        "y_field_key",
        "group_by_field_key",
    )
    private val LIST_FIELD_KEY_NAMES: Set<String> = setOf(
        "field_keys",
        "filter_fields",
        "context_fields",
    )

    private val XSS_PATTERNS: List<Regex> = listOf(
        Regex("<\\s*/?\\s*(script|svg|iframe|object|embed|style|math|link|meta)\\b", RegexOption.IGNORE_CASE),
        Regex("(javascript|vbscript)\\s*:", RegexOption.IGNORE_CASE),
        Regex("data\\s*:\\s*(text/html|image/svg\\+xml|application/xhtml\\+xml)", RegexOption.IGNORE_CASE),
        Regex("(^|[\\s\"'`<>/;])on[a-z]{2,20}\\s*=", RegexOption.IGNORE_CASE),
        Regex("\\bsrcdoc\\s*=", RegexOption.IGNORE_CASE),
        Regex("\\bexpression\\s*\\(", RegexOption.IGNORE_CASE),
    )

    private val jsonParser: Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
    }

    fun containsXssVector(raw: String): Boolean {
        if (raw.isEmpty()) return false
        return XSS_PATTERNS.any { it.containsMatchIn(raw) }
    }

    override fun validate(document: ToneIrDocument): ToneIrValidationResult {
        val issues = mutableListOf<ToneIrValidationIssue>()

        if (document.schemaVersion != ToneIrDocument.SCHEMA_VERSION) {
            issues.add(
                ToneIrValidationIssue(
                    path = "schema_version",
                    code = "invalid_schema_version",
                    message = "Unsupported schema_version '${document.schemaVersion}'; expected '${ToneIrDocument.SCHEMA_VERSION}'",
                ),
            )
        }

        document.title?.let { checkStringXss("title", it, issues) }
        document.description?.let { checkStringXss("description", it, issues) }

        val topLevel = document.topLevelBlocks()
        if (topLevel.isEmpty()) {
            issues.add(
                ToneIrValidationIssue(
                    path = "root",
                    code = "empty_document",
                    message = "Tone IR document must contain a root block or non-empty blocks list",
                ),
            )
        }

        val state = WalkState()
        document.root?.let { rootBlock ->
            walkBlock(rootBlock, path = "root", depth = 1, state = state, issues = issues)
        }
        document.blocks.forEachIndexed { idx, block ->
            walkBlock(block, path = "blocks[$idx]", depth = 1, state = state, issues = issues)
        }

        return if (issues.isEmpty()) {
            ToneIrValidationResult.Valid(
                blockCount = state.blockCount,
                maxDepth = state.maxDepth,
            )
        } else {
            ToneIrValidationResult.Invalid(issues)
        }
    }

    fun validateRawJson(rawJson: String): ToneIrValidationResult {
        val rawByteSize = rawJson.toByteArray(Charsets.UTF_8).size
        if (rawByteSize > ToneIrDocument.MAX_RAW_BYTES) {
            return ToneIrValidationResult.Invalid(
                listOf(
                    ToneIrValidationIssue(
                        path = "$",
                        code = "max_raw_bytes_exceeded",
                        message = "Tone IR document size ($rawByteSize bytes) exceeds maxRawBytes (${ToneIrDocument.MAX_RAW_BYTES})",
                    ),
                ),
            )
        }
        val element = runCatching { jsonParser.parseToJsonElement(rawJson) }.getOrElse {
            return ToneIrValidationResult.Invalid(
                listOf(
                    ToneIrValidationIssue(
                        path = "$",
                        code = "invalid_json",
                        message = "Malformed JSON payload for Tone IR document",
                    ),
                ),
            )
        }
        return validateJsonElement(element, rawByteSize = rawByteSize)
    }

    fun parseAndValidate(rawJson: String): ToneIrParseResult {
        val validation = validateRawJson(rawJson)
        if (validation is ToneIrValidationResult.Invalid) {
            return ToneIrParseResult.Invalid(validation)
        }
        val document = runCatching { jsonParser.decodeFromString<ToneIrDocument>(rawJson) }.getOrElse {
            return ToneIrParseResult.Invalid(
                ToneIrValidationResult.Invalid(
                    listOf(
                        ToneIrValidationIssue(
                            path = "$",
                            code = "decode_failed",
                            message = "Failed to decode validated Tone IR document",
                        ),
                    ),
                ),
            )
        }
        return ToneIrParseResult.Valid(
            document = document,
            validation = validation as ToneIrValidationResult.Valid,
        )
    }

    fun validateJsonElement(
        element: JsonElement,
        rawByteSize: Int? = null,
    ): ToneIrValidationResult {
        val issues = mutableListOf<ToneIrValidationIssue>()

        val effectiveBytes = rawByteSize ?: element.toString().toByteArray(Charsets.UTF_8).size
        if (effectiveBytes > ToneIrDocument.MAX_RAW_BYTES) {
            issues.add(
                ToneIrValidationIssue(
                    path = "$",
                    code = "max_raw_bytes_exceeded",
                    message = "Tone IR document size ($effectiveBytes bytes) exceeds maxRawBytes (${ToneIrDocument.MAX_RAW_BYTES})",
                ),
            )
            return ToneIrValidationResult.Invalid(issues)
        }

        val rootObj = element as? JsonObject
        if (rootObj == null) {
            issues.add(
                ToneIrValidationIssue(
                    path = "$",
                    code = "invalid_root",
                    message = "Tone IR document root must be a JSON object",
                ),
            )
            return ToneIrValidationResult.Invalid(issues)
        }

        // 1. Walk raw JSON keys/values first so unknown keys (e.g., XSS object keys) cannot bypass validation.
        walkRawJsonElement(rootObj, path = "$", issues = issues)

        val schemaVersionEl = rootObj["schema_version"]
        if (schemaVersionEl != null) {
            val schemaVersion = (schemaVersionEl as? JsonPrimitive)?.contentOrNull
            if (schemaVersion != ToneIrDocument.SCHEMA_VERSION) {
                issues.add(
                    ToneIrValidationIssue(
                        path = "schema_version",
                        code = "invalid_schema_version",
                        message = "Unsupported schema_version '$schemaVersion'; expected '${ToneIrDocument.SCHEMA_VERSION}'",
                    ),
                )
            }
        }

        val state = WalkState()
        val rawRoot = rootObj["root"]
        val rawBlocks = rootObj["blocks"] as? JsonArray
        if (rawRoot == null && (rawBlocks == null || rawBlocks.isEmpty())) {
            issues.add(
                ToneIrValidationIssue(
                    path = "root",
                    code = "empty_document",
                    message = "Tone IR document must contain a root block or non-empty blocks list",
                ),
            )
        }
        if (rawRoot is JsonObject) {
            walkJsonBlock(rawRoot, path = "root", depth = 1, state = state, issues = issues)
        } else if (rawRoot != null) {
            issues.add(
                ToneIrValidationIssue(
                    path = "root",
                    code = "invalid_block",
                    message = "root must be a JSON object",
                ),
            )
        }
        rawBlocks?.forEachIndexed { idx, child ->
            if (child is JsonObject) {
                walkJsonBlock(child, path = "blocks[$idx]", depth = 1, state = state, issues = issues)
            } else {
                issues.add(
                    ToneIrValidationIssue(
                        path = "blocks[$idx]",
                        code = "invalid_block",
                        message = "blocks[$idx] must be a JSON object",
                    ),
                )
            }
        }

        if (issues.isEmpty()) {
            // Also verify typed deserialization succeeds cleanly.
            val decoded = runCatching { jsonParser.decodeFromJsonElement<ToneIrDocument>(rootObj) }.getOrNull()
            if (decoded == null) {
                issues.add(
                    ToneIrValidationIssue(
                        path = "$",
                        code = "decode_failed",
                        message = "Tone IR document failed typed model decoding",
                    ),
                )
            } else {
                val typedResult = validate(decoded)
                if (typedResult is ToneIrValidationResult.Invalid) {
                    issues.addAll(typedResult.issues)
                }
            }
        }

        return if (issues.isEmpty()) {
            ToneIrValidationResult.Valid(
                blockCount = state.blockCount,
                maxDepth = state.maxDepth,
            )
        } else {
            ToneIrValidationResult.Invalid(issues)
        }
    }

    private fun walkJsonBlock(
        obj: JsonObject,
        path: String,
        depth: Int,
        state: WalkState,
        issues: MutableList<ToneIrValidationIssue>,
    ) {
        state.blockCount += 1
        if (depth > state.maxDepth) state.maxDepth = depth

        if (depth > ToneIrDocument.MAX_BLOCK_DEPTH) {
            issues.add(
                ToneIrValidationIssue(
                    path = path,
                    code = "max_depth_exceeded",
                    message = "Block nesting depth ($depth) exceeds maxBlockDepth (${ToneIrDocument.MAX_BLOCK_DEPTH})",
                ),
            )
            return
        }
        if (state.blockCount > ToneIrDocument.MAX_BLOCK_COUNT) {
            if (!state.countExceededReported) {
                state.countExceededReported = true
                issues.add(
                    ToneIrValidationIssue(
                        path = path,
                        code = "max_block_count_exceeded",
                        message = "Total block count exceeds maxBlockCount (${ToneIrDocument.MAX_BLOCK_COUNT})",
                    ),
                )
            }
            return
        }

        val type = (obj["type"] as? JsonPrimitive)?.contentOrNull
        if (type.isNullOrBlank() || ToneIrBlockKind.fromWireName(type) == null) {
            issues.add(
                ToneIrValidationIssue(
                    path = "$path.type",
                    code = "disallowed_block_type",
                    message = "Block type '${type.orEmpty()}' is disallowed in L1 Tone IR",
                ),
            )
        }

        val chartObj = obj["chart"] as? JsonObject
        if (chartObj != null) {
            val chartType = (chartObj["chart_type"] as? JsonPrimitive)?.contentOrNull
            if (chartType.isNullOrBlank() || ToneIrChartKind.fromWireName(chartType) == null) {
                issues.add(
                    ToneIrValidationIssue(
                        path = "$path.chart.chart_type",
                        code = "unsupported_chart_type",
                        message = "Unsupported chart_type '${chartType.orEmpty()}'",
                    ),
                )
            }
        } else if (type == ToneIrBlockKind.ChartBlock.wireName) {
            issues.add(
                ToneIrValidationIssue(
                    path = "$path.chart",
                    code = "missing_chart_spec",
                    message = "ChartBlock requires a valid chart object with allowlisted chart_type",
                ),
            )
        }

        val children = obj["children"] as? JsonArray
        children?.forEachIndexed { idx, child ->
            if (child is JsonObject) {
                walkJsonBlock(child, path = "$path.children[$idx]", depth = depth + 1, state = state, issues = issues)
            } else {
                issues.add(
                    ToneIrValidationIssue(
                        path = "$path.children[$idx]",
                        code = "invalid_child",
                        message = "Child block must be a JSON object",
                    ),
                )
            }
        }
    }

    private fun walkBlock(
        block: ToneIrBlock,
        path: String,
        depth: Int,
        state: WalkState,
        issues: MutableList<ToneIrValidationIssue>,
    ) {
        state.blockCount += 1
        if (depth > state.maxDepth) state.maxDepth = depth

        if (depth > ToneIrDocument.MAX_BLOCK_DEPTH) {
            issues.add(
                ToneIrValidationIssue(
                    path = path,
                    code = "max_depth_exceeded",
                    message = "Block nesting depth ($depth) exceeds maxBlockDepth (${ToneIrDocument.MAX_BLOCK_DEPTH})",
                ),
            )
            return
        }
        if (state.blockCount > ToneIrDocument.MAX_BLOCK_COUNT) {
            if (!state.countExceededReported) {
                state.countExceededReported = true
                issues.add(
                    ToneIrValidationIssue(
                        path = path,
                        code = "max_block_count_exceeded",
                        message = "Total block count exceeds maxBlockCount (${ToneIrDocument.MAX_BLOCK_COUNT})",
                    ),
                )
            }
            return
        }

        if (ToneIrBlockKind.fromWireName(block.type) == null) {
            issues.add(
                ToneIrValidationIssue(
                    path = "$path.type",
                    code = "disallowed_block_type",
                    message = "Block type '${block.type}' is disallowed in L1 Tone IR",
                ),
            )
        }

        block.id?.let { checkStringXss("$path.id", it, issues) }
        block.title?.let { checkStringXss("$path.title", it, issues) }
        block.description?.let { checkStringXss("$path.description", it, issues) }
        block.riskLevel?.let { checkStringXss("$path.riskLevel", it, issues) }
        block.scope.forEachIndexed { i, s -> checkStringXss("$path.scope[$i]", s, issues) }

        block.binding?.let { b ->
            b.ontologyUri?.let { validateOntologyUri("$path.binding.ontology_uri", it, issues) }
            b.source?.let { src ->
                checkStringXss("$path.binding.source", src, issues)
                if (src.startsWith("ontology://")) {
                    validateOntologyUri("$path.binding.source", src, issues)
                }
            }
            b.fieldKeys.forEachIndexed { i, fk -> validateFieldKey("$path.binding.field_keys[$i]", fk, issues) }
            b.xFieldKey?.let { validateFieldKey("$path.binding.x_field_key", it, issues) }
            b.yFieldKey?.let { validateFieldKey("$path.binding.y_field_key", it, issues) }
            b.groupByFieldKey?.let { validateFieldKey("$path.binding.group_by_field_key", it, issues) }
            b.filterFields.forEachIndexed { i, fk -> validateFieldKey("$path.binding.filter_fields[$i]", fk, issues) }
            b.metrics.forEachIndexed { i, m ->
                validateFieldKey("$path.binding.metrics[$i].field_key", m.fieldKey, issues)
                checkStringXss("$path.binding.metrics[$i].label", m.label, issues)
                checkStringXss("$path.binding.metrics[$i].aggregate", m.aggregate, issues)
            }
            b.formFields.forEachIndexed { i, f ->
                validateFieldKey("$path.binding.form_fields[$i].field_key", f.fieldKey, issues)
                checkStringXss("$path.binding.form_fields[$i].label", f.label, issues)
                checkStringXss("$path.binding.form_fields[$i].type", f.type, issues)
                f.placeholder?.let { checkStringXss("$path.binding.form_fields[$i].placeholder", it, issues) }
                f.default?.let { walkRawJsonElement(it, "$path.binding.form_fields[$i].default", issues) }
                f.options.forEachIndexed { oi, opt ->
                    checkStringXss("$path.binding.form_fields[$i].options[$oi].value", opt.value, issues)
                    checkStringXss("$path.binding.form_fields[$i].options[$oi].label", opt.label, issues)
                }
            }
        }

        block.chart?.let { chart ->
            if (ToneIrChartKind.fromWireName(chart.chartType) == null) {
                issues.add(
                    ToneIrValidationIssue(
                        path = "$path.chart.chart_type",
                        code = "unsupported_chart_type",
                        message = "Unsupported chart_type '${chart.chartType}'",
                    ),
                )
            }
            chart.data.forEachIndexed { i, pt ->
                checkStringXss("$path.chart.data[$i].label", pt.label, issues)
                pt.row?.let { checkStringXss("$path.chart.data[$i].row", it, issues) }
                pt.col?.let { checkStringXss("$path.chart.data[$i].col", it, issues) }
            }
        } ?: run {
            if (block.kind == ToneIrBlockKind.ChartBlock) {
                issues.add(
                    ToneIrValidationIssue(
                        path = "$path.chart",
                        code = "missing_chart_spec",
                        message = "ChartBlock requires a valid chart object with allowlisted chart_type",
                    ),
                )
            }
        }

        block.action?.let { act ->
            act.actionUri?.let { validateActionUri("$path.action.action_uri", it, issues) }
            act.target?.let { tgt ->
                checkStringXss("$path.action.target", tgt, issues)
                if (tgt.startsWith("action://")) {
                    validateActionUri("$path.action.target", tgt, issues)
                }
            }
            act.contextFields.forEachIndexed { i, fk -> validateFieldKey("$path.action.context_fields[$i]", fk, issues) }
            act.submitLabel?.let { checkStringXss("$path.action.submit_label", it, issues) }
            act.format?.let { checkStringXss("$path.action.format", it, issues) }
            act.paperSize?.let { validatePaperSize("$path.action.paper_size", it, issues) }
            act.params?.let { walkRawJsonElement(it, "$path.action.params", issues) }
        }

        block.columns.forEachIndexed { i, col ->
            validateFieldKey("$path.columns[$i].field_key", col.fieldKey, issues)
            checkStringXss("$path.columns[$i].label", col.label, issues)
        }
        block.parameters.forEachIndexed { i, param ->
            checkStringXss("$path.parameters[$i].name", param.name, issues)
            checkStringXss("$path.parameters[$i].label", param.label, issues)
            checkStringXss("$path.parameters[$i].value", param.value, issues)
        }
        block.items.forEachIndexed { i, item ->
            walkRawJsonElement(item, "$path.items[$i]", issues)
        }
        block.rows.forEachIndexed { rIdx, row ->
            row.forEachIndexed { cIdx, cell ->
                walkRawJsonElement(cell, "$path.rows[$rIdx][$cIdx]", issues)
            }
        }
        block.props?.let { walkRawJsonElement(it, "$path.props", issues) }

        block.children.forEachIndexed { idx, child ->
            walkBlock(child, path = "$path.children[$idx]", depth = depth + 1, state = state, issues = issues)
        }
    }

    private fun walkRawJsonElement(
        element: JsonElement,
        path: String,
        issues: MutableList<ToneIrValidationIssue>,
    ) {
        when (element) {
            is JsonPrimitive -> {
                if (element.isString) {
                    checkStringXss(path, element.content, issues)
                }
            }

            is JsonArray -> {
                element.forEachIndexed { idx, item ->
                    walkRawJsonElement(item, "$path[$idx]", issues)
                }
            }

            is JsonObject -> {
                for ((key, value) in element) {
                    val childPath = "$path.$key"
                    if (containsXssVector(key)) {
                        issues.add(
                            ToneIrValidationIssue(
                                path = childPath,
                                code = "xss_key",
                                message = "Potential XSS vector detected in object key",
                            ),
                        )
                    }
                    validateKeyedJsonValue(key, value, childPath, issues)
                    walkRawJsonElement(value, childPath, issues)
                }
            }
        }
    }

    private fun validateKeyedJsonValue(
        key: String,
        value: JsonElement,
        path: String,
        issues: MutableList<ToneIrValidationIssue>,
    ) {
        when {
            key in SINGLE_FIELD_KEY_NAMES -> {
                val str = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (str != null) {
                    validateFieldKey(path, str, issues)
                }
            }

            key in LIST_FIELD_KEY_NAMES -> {
                if (value is JsonArray) {
                    value.forEachIndexed { idx, item ->
                        val str = (item as? JsonPrimitive)?.takeIf { it.isString }?.content
                        if (str != null) {
                            validateFieldKey("$path[$idx]", str, issues)
                        }
                    }
                }
            }

            key == "ontology_uri" -> {
                val str = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (str != null) {
                    validateOntologyUri(path, str, issues)
                }
            }

            key == "action_uri" -> {
                val str = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (str != null) {
                    validateActionUri(path, str, issues)
                }
            }

            key == "paper_size" -> {
                val str = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (str != null) {
                    validatePaperSize(path, str, issues)
                }
            }
        }
    }

    private fun validateFieldKey(
        path: String,
        value: String,
        issues: MutableList<ToneIrValidationIssue>,
    ) {
        checkStringXss(path, value, issues)
        if (!FIELD_KEY_REGEX.matches(value)) {
            issues.add(
                ToneIrValidationIssue(
                    path = path,
                    code = "invalid_field_key",
                    message = "Field key '$value' must match fld_* pattern",
                ),
            )
        }
    }

    private fun validateOntologyUri(
        path: String,
        value: String,
        issues: MutableList<ToneIrValidationIssue>,
    ) {
        checkStringXss(path, value, issues)
        if (value.contains("..") || !ONTOLOGY_URI_REGEX.matches(value)) {
            issues.add(
                ToneIrValidationIssue(
                    path = path,
                    code = "invalid_ontology_uri",
                    message = "Invalid ontology:// URI '$value'",
                ),
            )
        }
    }

    private fun validateActionUri(
        path: String,
        value: String,
        issues: MutableList<ToneIrValidationIssue>,
    ) {
        checkStringXss(path, value, issues)
        if (value.contains("..") || !ACTION_URI_REGEX.matches(value)) {
            issues.add(
                ToneIrValidationIssue(
                    path = path,
                    code = "invalid_action_uri",
                    message = "Invalid action:// URI '$value'",
                ),
            )
        }
    }

    private fun validatePaperSize(
        path: String,
        value: String,
        issues: MutableList<ToneIrValidationIssue>,
    ) {
        if (value !in ALLOWED_PAPER_SIZES) {
            issues.add(
                ToneIrValidationIssue(
                    path = path,
                    code = "invalid_paper_size",
                    message = "Unsupported paper_size '$value'; allowed values: A4, Letter",
                ),
            )
        }
    }

    private fun checkStringXss(
        path: String,
        value: String,
        issues: MutableList<ToneIrValidationIssue>,
    ) {
        if (containsXssVector(value)) {
            issues.add(
                ToneIrValidationIssue(
                    path = path,
                    code = "xss_payload",
                    message = "Potential XSS vector detected in Tone IR payload",
                ),
            )
        }
    }

    private class WalkState(
        var blockCount: Int = 0,
        var maxDepth: Int = 0,
        var countExceededReported: Boolean = false,
    )
}
