package com.libreproject.benchmark

import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.UiObject2
import com.libreproject.core.common.LibreTrace
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Start-up, opening and scrolling, with the engine's share of each from [LibreTrace]. */
@OptIn(ExperimentalMetricApi::class)
@RunWith(AndroidJUnit4::class)
class LibreBenchmark {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun startHome() = rule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(StartupTimingMetric()),
        iterations = ITERATIONS,
        startupMode = StartupMode.COLD,
        setupBlock = { pressHome() },
    ) {
        startActivityAndWait()
    }

    @Test
    fun openDocumentFromCold() = rule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(
            TraceSectionMetric(LibreTrace.ENGINE_INIT, TraceSectionMetric.Mode.First),
            TraceSectionMetric(LibreTrace.DOCUMENT_OPEN, TraceSectionMetric.Mode.First),
            TraceSectionMetric(LibreTrace.DOCUMENT_READ, TraceSectionMetric.Mode.First),
            TraceSectionMetric(LibreTrace.TILE_WAIT_VISIBLE, TraceSectionMetric.Mode.Max),
        ),
        iterations = ITERATIONS,
        startupMode = StartupMode.COLD,
        setupBlock = { pressHome() },
    ) {
        openDocument()
    }

    @Test
    fun scrollDocument() {
        lateinit var canvas: UiObject2
        rule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = listOf(
                FrameTimingMetric(),
                TraceSectionMetric(LibreTrace.TILE_PAINT),
                TraceSectionMetric(LibreTrace.TILE_WAIT_VISIBLE, TraceSectionMetric.Mode.Average),
                TraceSectionMetric(LibreTrace.TILE_WAIT_VISIBLE, TraceSectionMetric.Mode.Max),
                TraceSectionMetric(LibreTrace.TILE_WAIT_PREFETCH, TraceSectionMetric.Mode.Average),
                TraceSectionMetric(LibreTrace.TILE_WAIT_PREFETCH, TraceSectionMetric.Mode.Max),
            ),
            iterations = ITERATIONS,
            setupBlock = {
                // A fresh process each time: tiles painted before must not be reused.
                killProcess()
                canvas = openDocument()
            },
        ) {
            flingThrough(canvas)
        }
    }

    private companion object {
        const val ITERATIONS = 5
    }
}
