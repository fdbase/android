package com.fdbase.mobile.core.tone

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.fdbase.mobile.core.tone.tokens.ToneColorPalette
import kotlinx.coroutines.delay

@Immutable
sealed interface ToneMarkdownBlock {
    @Immutable
    data class Heading(
        val level: Int,
        val inlines: List<ToneMarkdownInline>,
    ) : ToneMarkdownBlock

    @Immutable
    data class Paragraph(
        val inlines: List<ToneMarkdownInline>,
    ) : ToneMarkdownBlock

    @Immutable
    data class CodeBlock(
        val language: String?,
        val code: String,
        val isUnclosed: Boolean = false,
    ) : ToneMarkdownBlock

    @Immutable
    data class UnorderedList(
        val items: List<List<ToneMarkdownInline>>,
    ) : ToneMarkdownBlock

    @Immutable
    data class OrderedList(
        val items: List<OrderedListItem>,
    ) : ToneMarkdownBlock

    @Immutable
    data class BlockQuote(
        val paragraphs: List<List<ToneMarkdownInline>>,
    ) : ToneMarkdownBlock

    @Immutable
    data object HorizontalRule : ToneMarkdownBlock
}

@Immutable
data class OrderedListItem(
    val number: Int,
    val inlines: List<ToneMarkdownInline>,
)

@Immutable
sealed interface ToneMarkdownInline {
    @Immutable
    data class Text(val value: String) : ToneMarkdownInline

    @Immutable
    data class Bold(val children: List<ToneMarkdownInline>) : ToneMarkdownInline

    @Immutable
    data class Italic(val children: List<ToneMarkdownInline>) : ToneMarkdownInline

    @Immutable
    data class InlineCode(val code: String) : ToneMarkdownInline

    @Immutable
    data class Link(val label: String, val url: String) : ToneMarkdownInline
}

/**
 * Pure Kotlin, zero-dependency, streaming-safe Markdown parser for Tone UI.
 *
 * Uses linear-time scanning with bounded nesting depth so malformed, unclosed,
 * or very large streaming inputs degrade gracefully without backtracking or crashes.
 */
object ToneMarkdownParser {
    private const val MAX_INLINE_DEPTH = 4
    private const val MAX_INPUT_CHARS = 200_000

    fun parse(markdown: String): List<ToneMarkdownBlock> {
        if (markdown.isBlank()) return emptyList()
        val normalized = markdown
            .let { if (it.length > MAX_INPUT_CHARS) it.substring(0, MAX_INPUT_CHARS) else it }
            .replace("\r\n", "\n")
            .replace('\r', '\n')
        val lines = normalized.split('\n')
        val blocks = mutableListOf<ToneMarkdownBlock>()
        var i = 0

        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()

            if (trimmed.isEmpty()) {
                i += 1
                continue
            }

            // 1. Fenced code block (```lang ... ```)
            val fence = parseFenceOpen(trimmed)
            if (fence != null) {
                val (fenceChar, fenceLen, language) = fence
                val codeLines = mutableListOf<String>()
                var closed = false
                i += 1
                while (i < lines.size) {
                    val candidate = lines[i].trim()
                    if (isFenceClose(candidate, fenceChar, fenceLen)) {
                        closed = true
                        i += 1
                        break
                    }
                    codeLines.add(lines[i])
                    i += 1
                }
                blocks.add(
                    ToneMarkdownBlock.CodeBlock(
                        language = language,
                        code = codeLines.joinToString("\n"),
                        isUnclosed = !closed,
                    ),
                )
                continue
            }

            // 2. Horizontal rule (---, ***, ___)
            if (isHorizontalRule(trimmed)) {
                blocks.add(ToneMarkdownBlock.HorizontalRule)
                i += 1
                continue
            }

            // 3. Heading (#, ##, ###)
            val heading = parseHeading(trimmed)
            if (heading != null) {
                blocks.add(heading)
                i += 1
                continue
            }

            // 4. Blockquote (>)
            if (isBlockQuoteLine(line)) {
                val quoteLines = mutableListOf<List<ToneMarkdownInline>>()
                while (i < lines.size && isBlockQuoteLine(lines[i])) {
                    val content = stripBlockQuotePrefix(lines[i]).trim()
                    if (content.isNotEmpty()) {
                        quoteLines.add(parseInlines(content))
                    }
                    i += 1
                }
                if (quoteLines.isNotEmpty()) {
                    blocks.add(ToneMarkdownBlock.BlockQuote(quoteLines))
                }
                continue
            }

            // 5. Unordered list (-, *, +)
            if (parseUnorderedListItem(line) != null) {
                val items = mutableListOf<List<ToneMarkdownInline>>()
                while (i < lines.size) {
                    val itemText = parseUnorderedListItem(lines[i]) ?: break
                    items.add(parseInlines(itemText))
                    i += 1
                }
                blocks.add(ToneMarkdownBlock.UnorderedList(items))
                continue
            }

            // 6. Ordered list (1. item)
            if (parseOrderedListItem(line) != null) {
                val items = mutableListOf<OrderedListItem>()
                while (i < lines.size) {
                    val item = parseOrderedListItem(lines[i]) ?: break
                    items.add(OrderedListItem(item.first, parseInlines(item.second)))
                    i += 1
                }
                blocks.add(ToneMarkdownBlock.OrderedList(items))
                continue
            }

            // 7. Paragraph (collect until blank line or next block start)
            val paraLines = mutableListOf<String>()
            while (i < lines.size) {
                val current = lines[i]
                val currentTrimmed = current.trim()
                if (currentTrimmed.isEmpty()) break
                if (paraLines.isNotEmpty() && isBlockStarter(current, currentTrimmed)) break
                paraLines.add(current)
                i += 1
            }
            if (paraLines.isNotEmpty()) {
                blocks.add(ToneMarkdownBlock.Paragraph(parseInlines(paraLines.joinToString("\n"))))
            }
        }

        return blocks
    }

    internal fun parseInlines(input: String, depth: Int = 0): List<ToneMarkdownInline> {
        if (input.isEmpty()) return emptyList()
        if (depth >= MAX_INLINE_DEPTH) return listOf(ToneMarkdownInline.Text(input))

        val result = mutableListOf<ToneMarkdownInline>()
        val textBuffer = StringBuilder()
        var i = 0
        val n = input.length

        fun flushText() {
            if (textBuffer.isNotEmpty()) {
                result.add(ToneMarkdownInline.Text(textBuffer.toString()))
                textBuffer.clear()
            }
        }

        while (i < n) {
            val ch = input[i]

            // Backslash escape for markdown punctuation
            if (ch == '\\' && i + 1 < n && input[i + 1] in "\\`*_[]()") {
                textBuffer.append(input[i + 1])
                i += 2
                continue
            }

            // Inline code: `code`
            if (ch == '`') {
                val closeIdx = input.indexOf('`', startIndex = i + 1)
                if (closeIdx > i + 1) {
                    flushText()
                    result.add(ToneMarkdownInline.InlineCode(input.substring(i + 1, closeIdx)))
                    i = closeIdx + 1
                    continue
                }
                textBuffer.append(ch)
                i += 1
                continue
            }

            // Link: [label](url)
            if (ch == '[') {
                val parsedLink = tryParseLink(input, i)
                if (parsedLink != null) {
                    flushText()
                    result.add(ToneMarkdownInline.Link(parsedLink.label, parsedLink.url))
                    i = parsedLink.nextIndex
                    continue
                }
                textBuffer.append(ch)
                i += 1
                continue
            }

            // Bold: **text**
            if (ch == '*' && i + 1 < n && input[i + 1] == '*') {
                val closeIdx = findClosingDoubleStar(input, i + 2)
                if (closeIdx > i + 2) {
                    flushText()
                    val inner = input.substring(i + 2, closeIdx)
                    result.add(ToneMarkdownInline.Bold(parseInlines(inner, depth + 1)))
                    i = closeIdx + 2
                    continue
                }
                textBuffer.append("**")
                i += 2
                continue
            }

            // Italic: *text*
            if (ch == '*') {
                val closeIdx = findClosingSingleStar(input, i + 1)
                if (closeIdx > i + 1) {
                    flushText()
                    val inner = input.substring(i + 1, closeIdx)
                    result.add(ToneMarkdownInline.Italic(parseInlines(inner, depth + 1)))
                    i = closeIdx + 1
                    continue
                }
                textBuffer.append(ch)
                i += 1
                continue
            }

            textBuffer.append(ch)
            i += 1
        }

        flushText()
        return result
    }

    private data class ParsedFence(
        val char: Char,
        val length: Int,
        val language: String?,
    )

    private fun parseFenceOpen(trimmed: String): ParsedFence? {
        if (trimmed.length < 3) return null
        val first = trimmed[0]
        if (first != '`' && first != '~') return null
        var count = 0
        while (count < trimmed.length && trimmed[count] == first) {
            count += 1
        }
        if (count < 3) return null
        val rest = trimmed.substring(count).trim()
        // For backtick fences, info string cannot contain backticks
        if (first == '`' && rest.contains('`')) return null
        val lang = rest.substringBefore(' ').takeIf { it.isNotEmpty() }
        return ParsedFence(first, count, lang)
    }

    private fun isFenceClose(trimmed: String, fenceChar: Char, minLen: Int): Boolean {
        if (trimmed.length < minLen) return false
        return trimmed.all { it == fenceChar }
    }

    private fun isHorizontalRule(trimmed: String): Boolean {
        val compact = trimmed.replace(" ", "").replace("\t", "")
        if (compact.length < 3) return false
        val first = compact[0]
        if (first != '-' && first != '*' && first != '_') return false
        return compact.all { it == first }
    }

    private fun parseHeading(trimmed: String): ToneMarkdownBlock.Heading? {
        if (!trimmed.startsWith("#")) return null
        var level = 0
        while (level < trimmed.length && trimmed[level] == '#' && level < 6) {
            level += 1
        }
        if (level == 0 || level >= trimmed.length || trimmed[level] != ' ') return null
        val text = trimmed.substring(level + 1).trim()
        if (text.isEmpty()) return null
        return ToneMarkdownBlock.Heading(
            level = level.coerceAtMost(3),
            inlines = parseInlines(text),
        )
    }

    private fun isBlockQuoteLine(line: String): Boolean {
        val trimmedStart = line.trimStart()
        return trimmedStart.startsWith(">")
    }

    private fun stripBlockQuotePrefix(line: String): String {
        val trimmedStart = line.trimStart()
        return if (trimmedStart.startsWith("> ")) {
            trimmedStart.substring(2)
        } else if (trimmedStart.startsWith(">")) {
            trimmedStart.substring(1)
        } else {
            line
        }
    }

    private fun parseUnorderedListItem(line: String): String? {
        var idx = 0
        while (idx < line.length && idx < 2 && line[idx] == ' ') {
            idx += 1
        }
        if (idx + 1 >= line.length) return null
        val marker = line[idx]
        if ((marker == '-' || marker == '*' || marker == '+') && line[idx + 1] == ' ') {
            return line.substring(idx + 2).trim()
        }
        return null
    }

    private fun parseOrderedListItem(line: String): Pair<Int, String>? {
        var idx = 0
        while (idx < line.length && idx < 2 && line[idx] == ' ') {
            idx += 1
        }
        val start = idx
        while (idx < line.length && line[idx].isDigit() && idx - start < 6) {
            idx += 1
        }
        if (idx == start || idx + 1 >= line.length) return null
        if (line[idx] != '.' || line[idx + 1] != ' ') return null
        val number = line.substring(start, idx).toIntOrNull() ?: return null
        return number to line.substring(idx + 2).trim()
    }

    private fun isBlockStarter(rawLine: String, trimmed: String): Boolean {
        return parseFenceOpen(trimmed) != null ||
            isHorizontalRule(trimmed) ||
            parseHeading(trimmed) != null ||
            isBlockQuoteLine(rawLine) ||
            parseUnorderedListItem(rawLine) != null ||
            parseOrderedListItem(rawLine) != null
    }

    private data class ParsedLink(
        val label: String,
        val url: String,
        val nextIndex: Int,
    )

    private fun tryParseLink(input: String, start: Int): ParsedLink? {
        val closeBracket = input.indexOf(']', startIndex = start + 1)
        if (closeBracket <= start + 1) return null
        if (closeBracket + 1 >= input.length || input[closeBracket + 1] != '(') return null
        val closeParen = input.indexOf(')', startIndex = closeBracket + 2)
        if (closeParen <= closeBracket + 2) return null
        val label = input.substring(start + 1, closeBracket)
        val url = input.substring(closeBracket + 2, closeParen).trim()
        if (label.contains('\n') || url.contains('\n') || url.isEmpty()) return null
        return ParsedLink(label = label, url = url, nextIndex = closeParen + 1)
    }

    private fun findClosingDoubleStar(input: String, fromIndex: Int): Int {
        var idx = fromIndex
        val limit = input.length - 1
        while (idx < limit) {
            if (input[idx] == '\\') {
                idx += 2
                continue
            }
            if (input[idx] == '*' && input[idx + 1] == '*') {
                return idx
            }
            idx += 1
        }
        return -1
    }

    private fun findClosingSingleStar(input: String, fromIndex: Int): Int {
        var idx = fromIndex
        val n = input.length
        while (idx < n) {
            if (input[idx] == '\\') {
                idx += 2
                continue
            }
            if (input[idx] == '*') {
                val isDouble = (idx + 1 < n && input[idx + 1] == '*')
                if (!isDouble) {
                    return idx
                }
                idx += 2
                continue
            }
            idx += 1
        }
        return -1
    }
}

/**
 * Pure Foundation Compose Markdown renderer aligned with Tone UI tokens.
 *
 * Wraps output in [SelectionContainer] so users can long-press to select and copy text,
 * renders fenced code blocks in dedicated [ToneSurface] cards with language badge and
 * one-click copy action, and degrades gracefully on unclosed streaming Markdown.
 */
@Composable
fun ToneMarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    baseStyle: TextStyle = ToneTheme.typography.base,
    onLinkClick: ((String) -> Unit)? = null,
    onCopyCode: ((String) -> Unit)? = null,
) {
    val blocks = remember(markdown) { ToneMarkdownParser.parse(markdown) }
    if (blocks.isEmpty()) return

    val colors = ToneTheme.colors
    val typography = ToneTheme.typography
    val spacing = ToneTheme.spacing
    val resolvedColor = if (color != Color.Unspecified) color else LocalToneContentColor.current
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current

    val handleLink: (String) -> Unit = remember(onLinkClick, uriHandler) {
        { url ->
            if (onLinkClick != null) {
                onLinkClick(url)
            } else if (isSafeExternalLink(url)) {
                runCatching { uriHandler.openUri(url) }
            }
        }
    }

    val handleCopyCode: (String) -> Unit = remember(onCopyCode, context) {
        { code ->
            if (onCopyCode != null) {
                onCopyCode(code)
            } else {
                copyCodeToClipboard(context, code)
            }
        }
    }

    SelectionContainer(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(spacing.space2),
        ) {
            blocks.forEach { block ->
                when (block) {
                    is ToneMarkdownBlock.Heading -> {
                        val headingStyle = when (block.level) {
                            1 -> typography.xlPlus
                            2 -> typography.xl
                            else -> typography.lg
                        }
                        MarkdownInlineText(
                            inlines = block.inlines,
                            style = headingStyle.copy(color = resolvedColor),
                            colors = colors,
                            onLinkClick = handleLink,
                        )
                    }

                    is ToneMarkdownBlock.Paragraph -> {
                        MarkdownInlineText(
                            inlines = block.inlines,
                            style = baseStyle.copy(color = resolvedColor),
                            colors = colors,
                            onLinkClick = handleLink,
                        )
                    }

                    is ToneMarkdownBlock.CodeBlock -> {
                        MarkdownCodeBlockCard(
                            block = block,
                            onCopy = { handleCopyCode(block.code) },
                        )
                    }

                    is ToneMarkdownBlock.UnorderedList -> {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(spacing.space1),
                        ) {
                            block.items.forEach { itemInlines ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(spacing.space2),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    BasicText(
                                        text = "•",
                                        style = baseStyle.copy(color = colors.inkMuted),
                                    )
                                    MarkdownInlineText(
                                        inlines = itemInlines,
                                        style = baseStyle.copy(color = resolvedColor),
                                        colors = colors,
                                        onLinkClick = handleLink,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }

                    is ToneMarkdownBlock.OrderedList -> {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(spacing.space1),
                        ) {
                            block.items.forEach { item ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(spacing.space2),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    BasicText(
                                        text = "${item.number}.",
                                        style = baseStyle.tabularNums().copy(color = colors.inkMuted),
                                    )
                                    MarkdownInlineText(
                                        inlines = item.inlines,
                                        style = baseStyle.copy(color = resolvedColor),
                                        colors = colors,
                                        onLinkClick = handleLink,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }

                    is ToneMarkdownBlock.BlockQuote -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min)
                                .clip(ToneTheme.shapes.sm)
                                .background(colors.bgSubtle)
                                .padding(vertical = spacing.space2, horizontal = spacing.space3),
                            horizontalArrangement = Arrangement.spacedBy(spacing.space3),
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(spacing.space0_5)
                                    .fillMaxHeight()
                                    .background(colors.borderStrong),
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(spacing.space1),
                            ) {
                                block.paragraphs.forEach { paraInlines ->
                                    MarkdownInlineText(
                                        inlines = paraInlines,
                                        style = baseStyle.copy(color = colors.inkSecondary),
                                        colors = colors,
                                        onLinkClick = handleLink,
                                    )
                                }
                            }
                        }
                    }

                    ToneMarkdownBlock.HorizontalRule -> {
                        ToneDivider(
                            modifier = Modifier.padding(vertical = spacing.space1),
                            subtle = false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownCodeBlockCard(
    block: ToneMarkdownBlock.CodeBlock,
    onCopy: () -> Unit,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    val typography = ToneTheme.typography
    var copied by remember(block.code) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_800L)
            copied = false
        }
    }

    ToneSurface(
        color = colors.bgSubtle,
        contentColor = colors.ink,
        shape = ToneTheme.shapes.md,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            DisableSelection {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.bgRecessed)
                        .padding(start = spacing.space3, end = spacing.space1),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ToneText(
                        text = block.language?.takeIf { it.isNotBlank() } ?: "代码",
                        color = colors.inkMuted,
                        style = typography.xs,
                    )
                    val copyLabel = if (copied) "已复制" else "复制"
                    Box(
                        modifier = Modifier
                            .defaultMinSize(
                                minWidth = spacing.minTouchTarget,
                                minHeight = spacing.minTouchTarget,
                            )
                            .clip(ToneTheme.shapes.sm)
                            .semantics {
                                contentDescription = "复制代码块"
                            }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = TonePressIndication,
                                role = Role.Button,
                                onClick = {
                                    onCopy()
                                    copied = true
                                },
                            )
                            .padding(horizontal = spacing.space2),
                        contentAlignment = Alignment.Center,
                    ) {
                        ToneText(
                            text = copyLabel,
                            color = if (copied) colors.successInk else colors.inkSecondary,
                            style = typography.xs,
                        )
                    }
                }
            }
            ToneDivider(subtle = true)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(spacing.space3),
            ) {
                BasicText(
                    text = block.code,
                    style = typography.code.copy(color = colors.ink),
                )
            }
        }
    }
}

@Composable
private fun MarkdownInlineText(
    inlines: List<ToneMarkdownInline>,
    style: TextStyle,
    colors: ToneColorPalette,
    onLinkClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val annotated = remember(inlines, colors, onLinkClick) {
        buildAnnotatedString {
            appendInlines(
                inlines = inlines,
                colors = colors,
                onLinkClick = onLinkClick,
            )
        }
    }
    BasicText(
        text = annotated,
        style = style,
        modifier = modifier,
    )
}

private fun AnnotatedString.Builder.appendInlines(
    inlines: List<ToneMarkdownInline>,
    colors: ToneColorPalette,
    onLinkClick: (String) -> Unit,
) {
    inlines.forEach { node ->
        when (node) {
            is ToneMarkdownInline.Text -> append(node.value)

            is ToneMarkdownInline.Bold -> {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                    appendInlines(node.children, colors, onLinkClick)
                }
            }

            is ToneMarkdownInline.Italic -> {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    appendInlines(node.children, colors, onLinkClick)
                }
            }

            is ToneMarkdownInline.InlineCode -> {
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = colors.bgSubtle,
                        color = colors.ink,
                    ),
                ) {
                    append(" ${node.code} ")
                }
            }

            is ToneMarkdownInline.Link -> {
                val linkStyle = TextLinkStyles(
                    style = SpanStyle(
                        color = colors.infoInk,
                        textDecoration = TextDecoration.Underline,
                    ),
                )
                withLink(
                    LinkAnnotation.Clickable(
                        tag = "md_link",
                        styles = linkStyle,
                        linkInteractionListener = { onLinkClick(node.url) },
                    ),
                ) {
                    append(node.label)
                }
            }
        }
    }
}

private fun isSafeExternalLink(url: String): Boolean {
    val lower = url.trim().lowercase()
    return lower.startsWith("https://") ||
        lower.startsWith("http://") ||
        lower.startsWith("mailto:")
}

private fun copyCodeToClipboard(context: Context, code: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("FDBase Code", code))
}
