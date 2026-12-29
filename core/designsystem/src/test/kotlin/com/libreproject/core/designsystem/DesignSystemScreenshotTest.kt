package com.libreproject.core.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.libreproject.core.model.DocumentFamily
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Automated UI visual regression tests for `:core:designsystem` across phone/tablet widths,
 * light/dark themes, and 200% font scale (G20).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class DesignSystemScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val roborazziOptions = RoborazziOptions(
        compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.02f),
    )

    @OptIn(ExperimentalLayoutApi::class)
    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun badgesAndPasswordField_phoneLight() {
        composeRule.setContent {
            LibreTheme(darkTheme = false) {
                Surface(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(LibreSpacing.md),
                        verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                            verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                        ) {
                            DocumentFamily.entries.forEach { DocumentFamilyBadge(it) }
                        }
                        LibrePasswordField(
                            value = "Secret123!",
                            onValueChange = {},
                            placeholder = { Text("Password") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithText("Writer").assertIsDisplayed()
        composeRule.onNodeWithText("Base").assertIsDisplayed()
        composeRule.onRoot().captureRoboImage(
            filePath = "src/test/snapshots/designsystem_phone_light.png",
            roborazziOptions = roborazziOptions,
        )
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Test
    @Config(qualifiers = "w412dp-h915dp-night-xxhdpi")
    fun badgesAndPasswordField_phoneDark() {
        composeRule.setContent {
            LibreTheme(darkTheme = true) {
                Surface(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(LibreSpacing.md),
                        verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                            verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                        ) {
                            DocumentFamily.entries.forEach { DocumentFamilyBadge(it) }
                        }
                        LibrePasswordField(
                            value = "Secret123!",
                            onValueChange = {},
                            placeholder = { Text("Password") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithText("Calc").assertIsDisplayed()
        composeRule.onRoot().captureRoboImage(
            filePath = "src/test/snapshots/designsystem_phone_dark.png",
            roborazziOptions = roborazziOptions,
        )
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Test
    @Config(qualifiers = "w1280dp-h800dp-xhdpi")
    fun badgesAndErrorState_tabletLight() {
        composeRule.setContent {
            LibreTheme(darkTheme = false) {
                Surface(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(LibreSpacing.md),
                        verticalArrangement = Arrangement.spacedBy(LibreSpacing.md),
                    ) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                            DocumentFamily.entries.forEach { DocumentFamilyBadge(it) }
                        }
                        LibreErrorState(
                            title = "Could not open document",
                            detail = "Storage permission expired.",
                            onRetry = {},
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithText("Could not open document").assertIsDisplayed()
        composeRule.onRoot().captureRoboImage(
            filePath = "src/test/snapshots/designsystem_tablet_light.png",
            roborazziOptions = roborazziOptions,
        )
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi", fontScale = 2.0f)
    fun formDialog_fontScale200PercentKeepsActionsReachable() {
        composeRule.setContent {
            LibreTheme(darkTheme = false) {
                LibreFormDialog(
                    title = "Protect Document",
                    confirmLabel = "Save",
                    dismissLabel = "Cancel",
                    onConfirm = {},
                    onDismiss = {},
                ) {
                    LibrePasswordField(
                        value = "pass1234",
                        onValueChange = {},
                        placeholder = { Text("Enter password") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    LibrePasswordField(
                        value = "pass1234",
                        onValueChange = {},
                        placeholder = { Text("Confirm password") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        composeRule.onNodeWithText("Save").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()
        composeRule.onNode(isDialog()).captureRoboImage(
            filePath = "src/test/snapshots/designsystem_dialog_font200.png",
            roborazziOptions = roborazziOptions,
        )
    }
}
