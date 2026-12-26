package com.fdbase.mobile.core.tone

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.fdbase.mobile.core.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToneMarkdownTextRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun rendersMixedMarkdownAndCopiesCodeBlock() {
        var copiedCode: String? = null
        val markdown = """
            # 季度复盘
            
            关键结论包含 **核心指标** 与 `sync_outbox` 任务，详见 [审批详情](fdb://approvals/apr-1)。
            
            - 第一条建议
            - 第二条建议
            
            > 离线草稿会在恢复联网后自动投递。
            
            ---
            
            ```kotlin
            val ok = true
            ```
        """.trimIndent()

        composeRule.setContent {
            ToneTheme(themeMode = ThemeMode.LIGHT, reducedMotion = true) {
                ToneMarkdownText(
                    markdown = markdown,
                    onCopyCode = { copiedCode = it },
                )
            }
        }

        composeRule.onNodeWithText("季度复盘").assertIsDisplayed()
        composeRule.onNodeWithText("第一条建议").assertIsDisplayed()
        composeRule.onNodeWithText("kotlin").assertIsDisplayed()
        composeRule.onNodeWithText("val ok = true").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("复制代码块").performClick()
        composeRule.waitForIdle()
        assertEquals("val ok = true", copiedCode)
        composeRule.onNodeWithText("已复制").assertIsDisplayed()
    }

    @Test
    fun rendersUnclosedStreamingCodeFenceAndEmptyInputSafely() {
        val streaming = """
            正在流式输出 **未闭合文本
            
            ```sql
            SELECT * FROM orders
        """.trimIndent()

        composeRule.setContent {
            ToneTheme(themeMode = ThemeMode.DARK, reducedMotion = true) {
                ToneMarkdownText(markdown = "")
                ToneMarkdownText(markdown = streaming)
            }
        }

        composeRule.onNodeWithText("sql").assertIsDisplayed()
        composeRule.onNodeWithText("SELECT * FROM orders").assertIsDisplayed()
    }
}
