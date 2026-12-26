package com.fdbase.mobile.core.tone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToneMarkdownParserTest {

    @Test
    fun parsesMixedMarkdownBlocksAndInlines() {
        val sample = """
            # 一级标题
            ## 二级标题
            ### 三级标题

            普通段落包含 **加粗**、*斜体*、`inline_code` 与 [审批单](fdb://approvals/apr-1)。

            - 无序项 A
            - 无序项 **B**

            1. 第一步
            2. 第二步

            > 这是一段引用说明

            ---

            ```kotlin
            val total = 42
            println(total)
            ```
        """.trimIndent()

        val blocks = ToneMarkdownParser.parse(sample)
        assertEquals(9, blocks.size)

        val h1 = blocks[0] as ToneMarkdownBlock.Heading
        assertEquals(1, h1.level)
        assertEquals(listOf(ToneMarkdownInline.Text("一级标题")), h1.inlines)

        val h2 = blocks[1] as ToneMarkdownBlock.Heading
        assertEquals(2, h2.level)

        val h3 = blocks[2] as ToneMarkdownBlock.Heading
        assertEquals(3, h3.level)

        val para = blocks[3] as ToneMarkdownBlock.Paragraph
        assertTrue(para.inlines.any { it is ToneMarkdownInline.Bold })
        assertTrue(para.inlines.any { it is ToneMarkdownInline.Italic })
        assertTrue(para.inlines.any { it == ToneMarkdownInline.InlineCode("inline_code") })
        assertTrue(para.inlines.any { it == ToneMarkdownInline.Link("审批单", "fdb://approvals/apr-1") })

        val ul = blocks[4] as ToneMarkdownBlock.UnorderedList
        assertEquals(2, ul.items.size)

        val ol = blocks[5] as ToneMarkdownBlock.OrderedList
        assertEquals(2, ol.items.size)
        assertEquals(1, ol.items[0].number)
        assertEquals(2, ol.items[1].number)

        val quote = blocks[6] as ToneMarkdownBlock.BlockQuote
        assertEquals(1, quote.paragraphs.size)

        assertTrue(blocks[7] is ToneMarkdownBlock.HorizontalRule)

        val code = blocks[8] as ToneMarkdownBlock.CodeBlock
        assertEquals("kotlin", code.language)
        assertEquals("val total = 42\nprintln(total)", code.code)
        assertFalse(code.isUnclosed)
    }

    @Test
    fun degradesGracefullyOnUnclosedStreamingMarkersAndCodeFence() {
        val streaming = """
            正在生成 **未闭合加粗 与 `未闭合行内代码 和 [未闭合链接](fdb://spaces/demo

            ```json
            {"status": "streaming",
        """.trimIndent()

        val blocks = ToneMarkdownParser.parse(streaming)
        assertEquals(2, blocks.size)

        val para = blocks[0] as ToneMarkdownBlock.Paragraph
        assertTrue(para.inlines.isNotEmpty())
        val renderedText = para.inlines.filterIsInstance<ToneMarkdownInline.Text>().joinToString("") { it.value }
        assertTrue(renderedText.contains("**未闭合加粗"))

        val code = blocks[1] as ToneMarkdownBlock.CodeBlock
        assertEquals("json", code.language)
        assertTrue(code.isUnclosed)
        assertTrue(code.code.contains("\"status\""))
    }

    @Test
    fun handlesEmptyBlankAndVeryLongInputsWithoutFailure() {
        assertTrue(ToneMarkdownParser.parse("").isEmpty())
        assertTrue(ToneMarkdownParser.parse("   \n\t\n  ").isEmpty())

        val longParagraph = buildString {
            repeat(5_000) { idx ->
                append("片段$idx **加粗** ")
            }
        }
        val blocks = ToneMarkdownParser.parse(longParagraph)
        assertEquals(1, blocks.size)
        assertTrue(blocks[0] is ToneMarkdownBlock.Paragraph)

        val unclosedStars = "*".repeat(10_000)
        val starBlocks = ToneMarkdownParser.parse(unclosedStars)
        assertTrue(starBlocks.isNotEmpty())
    }
}
