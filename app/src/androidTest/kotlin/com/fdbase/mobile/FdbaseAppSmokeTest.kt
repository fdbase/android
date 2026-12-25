package com.fdbase.mobile

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device / emulator smoke instrumentation test verifying clean cold launch,
 * Onboarding Tone UI surface semantics, and input reactivity with zero crashes.
 */
@RunWith(AndroidJUnit4::class)
class FdbaseAppSmokeTest {
    @get:Rule
    @Suppress("DEPRECATION")
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun coldLaunchShowsOnboardingAndEnablesConnectAfterUrlInput() {
        composeRule.waitForIdle()

        composeRule.onNodeWithText("接入您的 FDBase 工作区").assertIsDisplayed()
        composeRule.onNodeWithTag("onboarding_server_url").assertIsDisplayed()
        composeRule.onNodeWithTag("onboarding_connect_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("onboarding_connect_btn").assertIsNotEnabled()

        composeRule.onNode(
            hasSetTextAction() and hasAnyAncestor(hasTestTag("onboarding_server_url")),
        ).performTextInput("https://workspace.example.invalid")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("onboarding_connect_btn").assertIsEnabled()
    }
}
