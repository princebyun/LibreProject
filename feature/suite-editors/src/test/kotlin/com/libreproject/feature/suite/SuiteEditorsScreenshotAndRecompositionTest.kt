package com.libreproject.feature.suite

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.FormattingToolbarState
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.calc.CalcFormulaBar
import com.libreproject.feature.suite.calc.CalcSortDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Automated UI screenshot, 200% font-scale layout, dark-mode, and recomposition-skipping tests
 * for `:feature:suite-editors` (G20, #53).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class SuiteEditorsScreenshotAndRecompositionTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val roborazziOptions = RoborazziOptions(
        compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.02f),
    )

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun writerFormattingBar_phoneLightAndDark() {
        val dispatched = mutableListOf<UnoCommand>()
        val state = FormattingToolbarState(
            fontName = "Liberation Sans",
            fontSizePt = 11f,
            isBold = true,
            isItalic = false,
            canUndo = true,
            canRedo = false,
        )
        composeRule.setContent {
            LibreTheme(darkTheme = false) {
                Surface(modifier = Modifier.fillMaxWidth()) {
                    WriterFormattingBar(
                        formattingState = state,
                        isReadOnly = false,
                        hasTextSelection = true,
                        onExecuteUno = { cmd, _ -> dispatched += cmd },
                    )
                }
            }
        }
        composeRule.onNodeWithText("Liberation Sans").assertIsDisplayed()
        composeRule.onRoot().captureRoboImage(
            filePath = "src/test/snapshots/suite_writer_bar_phone_light.png",
            roborazziOptions = roborazziOptions,
        )
        // Clicking Bold emits .uno:Bold cleanly.
        composeRule.onNodeWithContentDescription("굵게").performClick()
        assertEquals(listOf(UnoCommand.BOLD), dispatched)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-xhdpi")
    fun writerFormattingBar_tabletDark() {
        composeRule.setContent {
            LibreTheme(darkTheme = true) {
                Surface(modifier = Modifier.fillMaxWidth()) {
                    WriterFormattingBar(
                        formattingState = FormattingToolbarState(
                            fontName = "Carlito",
                            fontSizePt = 10.5f,
                            isBold = true,
                            isUnderline = true,
                            canUndo = true,
                            canRedo = true,
                        ),
                        isReadOnly = false,
                        hasTextSelection = true,
                        onExecuteUno = { _, _ -> },
                    )
                }
            }
        }
        composeRule.onNodeWithText("Carlito").assertIsDisplayed()
        composeRule.onRoot().captureRoboImage(
            filePath = "src/test/snapshots/suite_writer_bar_tablet_dark.png",
            roborazziOptions = roborazziOptions,
        )
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi", fontScale = 2.0f)
    fun calcSortDialog_fontScale200PercentKeepsColumnFieldWideAndSubmits() {
        val dispatched = mutableListOf<Pair<UnoCommand, Map<String, UnoArgValue>>>()
        composeRule.setContent {
            LibreTheme(darkTheme = false) {
                CalcSortDialog(
                    selectedAddress = "B2:D20",
                    onExecuteUno = { cmd, args -> dispatched += cmd to args },
                    onDismiss = {},
                )
            }
        }
        // At 200% font scale SortKeyRow stacks the field full-width above the sort chips (#54, G20).
        val firstColBounds = composeRule.onNodeWithText("B").getUnclippedBoundsInRoot()
        assertTrue(
            "Expected wide column input at 200% font scale, got ${firstColBounds.width}",
            firstColBounds.width >= 160.dp,
        )
        composeRule.onNode(isDialog()).captureRoboImage(
            filePath = "src/test/snapshots/suite_calc_sort_dialog_font200.png",
            roborazziOptions = roborazziOptions,
        )
        composeRule.onNodeWithText("정렬").performClick()
        assertEquals(1, dispatched.size)
        assertEquals(UnoCommand.CALC_DATA_SORT, dispatched.single().first)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-xhdpi")
    fun calcFormulaBar_tabletLayout() {
        composeRule.setContent {
            LibreTheme(darkTheme = false) {
                Surface(modifier = Modifier.fillMaxWidth()) {
                    CalcFormulaBar(
                        calcState = CalcSpreadsheetState(
                            activeAddressLabel = "C12",
                            formulaInputText = "=SUM(B2:B11)",
                            isFormulaEditing = true,
                        ),
                        isCompact = false,
                        isExpanded = true,
                        isReadOnly = false,
                        onFormulaInputChange = { _, _ -> },
                        onFormulaCursorChange = {},
                        onCommitFormula = {},
                        onCancelFormula = {},
                        onNavigateAddress = {},
                        onOpenFunctionWizard = {},
                        onAutoSum = {},
                    )
                }
            }
        }
        composeRule.onNodeWithText("=SUM(B2:B11)").assertIsDisplayed()
        composeRule.onRoot().captureRoboImage(
            filePath = "src/test/snapshots/suite_calc_formula_bar_tablet.png",
            roborazziOptions = roborazziOptions,
        )
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-xhdpi")
    fun writerFormattingBar_skipsRecompositionWhenUnrelatedCursorTickChanges() {
        val barCompositions = java.util.concurrent.atomic.AtomicInteger(0)
        var bumpCursor: () -> Unit = {}

        composeRule.setContent {
            var cursorTick by remember { mutableIntStateOf(0) }
            bumpCursor = { cursorTick += 1 }
            val stableState = remember { FormattingToolbarState(fontName = "Carlito", fontSizePt = 11f) }
            val stableAction = remember { { _: UnoCommand, _: Map<String, UnoArgValue> -> } }
            val stableCounter = remember { { barCompositions.incrementAndGet(); Unit } }
            LibreTheme {
                Column {
                    Text("cursor=$cursorTick")
                    TrackedWriterBar(
                        state = stableState,
                        onExecuteUno = stableAction,
                        onComposed = stableCounter,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(1, barCompositions.get())

        // Move cursor 5 times without changing FormattingToolbarState: stable bar must skip recomposition (#53, G20).
        repeat(5) {
            composeRule.runOnIdle { bumpCursor() }
            composeRule.waitForIdle()
        }
        assertEquals(1, barCompositions.get())
    }
}

@Composable
private fun TrackedWriterBar(
    state: FormattingToolbarState,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onComposed: () -> Unit,
) {
    SideEffect { onComposed() }
    WriterFormattingBar(
        formattingState = state,
        isReadOnly = false,
        onExecuteUno = onExecuteUno,
    )
}
