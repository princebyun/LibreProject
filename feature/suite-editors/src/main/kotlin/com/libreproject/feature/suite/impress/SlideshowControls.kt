package com.libreproject.feature.suite.impress

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Create
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PresentToAll
import androidx.compose.material.icons.outlined.RadioButtonChecked
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.automirrored.outlined.SpeakerNotes
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.libreproject.core.common.HexColor
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.model.SlideshowState
import com.libreproject.feature.suite.ColorSwatch
import com.libreproject.feature.suite.ColorSwatchGrid
import com.libreproject.feature.suite.R
import com.libreproject.feature.suite.rgbToColor
import java.util.Locale

private const val DEFAULT_INK_RGB = 0xD32F2F

private val PRESENTER_INK_COLORS = listOf(
    ColorSwatch(DEFAULT_INK_RGB, R.string.suite_color_red),
    ColorSwatch(0x1976D2, R.string.suite_color_blue),
    ColorSwatch(0x2E7D32, R.string.suite_color_green),
    ColorSwatch(0xF57C00, R.string.suite_color_orange),
)

/** Below this width the tool chips and the slide buttons do not fit on one line. */
private val LABELLED_TOOLS_MIN_WIDTH = 600.dp

/** Formats elapsed slideshow seconds cleanly as `MM:SS` or `HH:MM:SS`. */
fun formatPresentationTimer(elapsedSeconds: Long): String {
    val safe = elapsedSeconds.coerceAtLeast(0L)
    val hours = safe / 3600L
    val minutes = (safe % 3600L) / 60L
    val seconds = safe % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

internal fun slideshowInkRgb(hex: String): Int =
    HexColor.parseRgbLong(hex, defaultRgb = DEFAULT_INK_RGB.toLong()).toInt()

internal fun parseSlideshowColor(hex: String): Color = rgbToColor(slideshowInkRgb(hex))

/** Where the slides are shown, the timer, and the way out. */
@Composable
internal fun SlideshowTopBar(
    state: SlideshowState,
    onToggleTimer: () -> Unit,
    onResetTimer: () -> Unit,
    onExitSlideshow: () -> Unit,
    isSlideOnly: Boolean = false,
    /** Switches between the slide alone and the presenter console; `null` hides the button. */
    onToggleSlideOnly: (() -> Unit)? = null,
) {
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LibreSpacing.sm, vertical = LibreSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
        ) {
            Icon(
                imageVector = Icons.Outlined.PresentToAll,
                contentDescription = null,
                tint = if (state.externalDisplayName != null) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Text(
                text = state.externalDisplayName?.let {
                    stringResource(R.string.suite_slideshow_external_connected, it)
                } ?: stringResource(R.string.suite_slideshow_local_mode),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = formatPresentationTimer(state.elapsedSeconds),
                style = MaterialTheme.typography.titleMedium,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
            IconButton(onClick = onToggleTimer) {
                Icon(
                    imageVector = if (state.isTimerRunning) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                    contentDescription = stringResource(R.string.suite_slideshow_timer_toggle),
                )
            }
            IconButton(onClick = onResetTimer) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = stringResource(R.string.suite_slideshow_timer_reset),
                )
            }
            if (onToggleSlideOnly != null) {
                IconButton(onClick = onToggleSlideOnly) {
                    Icon(
                        imageVector = if (isSlideOnly) Icons.AutoMirrored.Outlined.SpeakerNotes else Icons.Outlined.Fullscreen,
                        contentDescription = stringResource(
                            if (isSlideOnly) R.string.suite_slideshow_presenter_view else R.string.suite_slideshow_slide_only,
                        ),
                    )
                }
            }
            IconButton(onClick = onExitSlideshow) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.suite_slideshow_exit),
                )
            }
        }
    }
}

/**
 * Laser, ink and slide buttons. On a narrow screen the tools shrink to icons and the ink colors get
 * a line of their own, so the slide buttons never leave the screen.
 */
@Composable
internal fun SlideshowBottomBar(
    state: SlideshowState,
    slideIndex: Int,
    slideCount: Int,
    canClearInk: Boolean,
    onToggleLaser: () -> Unit,
    onToggleInk: () -> Unit,
    onSelectInkColor: (String) -> Unit,
    onClearInk: () -> Unit,
    onToggleCover: () -> Unit,
    onTogglePicker: () -> Unit,
    onStep: (Int) -> Unit,
) {
    Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LibreSpacing.sm, vertical = LibreSpacing.xs),
        ) {
            val labelled = maxWidth >= LABELLED_TOOLS_MIN_WIDTH
            Column {
                if (state.isInkModeActive) {
                    InkTools(
                        activeInkColorHex = state.activeInkColorHex,
                        canClearInk = canClearInk,
                        onSelectInkColor = onSelectInkColor,
                        onClearInk = onClearInk,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                ) {
                    ToolToggle(
                        icon = Icons.Outlined.RadioButtonChecked,
                        labelRes = R.string.suite_slideshow_laser,
                        selected = state.isLaserActive,
                        labelled = labelled,
                        onClick = onToggleLaser,
                    )
                    ToolToggle(
                        icon = Icons.Outlined.Create,
                        labelRes = R.string.suite_slideshow_ink,
                        selected = state.isInkModeActive,
                        labelled = labelled,
                        onClick = onToggleInk,
                    )
                    ToolToggle(
                        icon = Icons.Outlined.VisibilityOff,
                        labelRes = R.string.suite_slideshow_cover,
                        selected = state.isScreenCovered,
                        labelled = labelled,
                        onClick = onToggleCover,
                    )
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { onStep(-1) }, enabled = slideIndex > 0) {
                        Icon(Icons.Outlined.ChevronLeft, contentDescription = stringResource(R.string.suite_prev_part))
                    }
                    val pickLabel = stringResource(R.string.suite_slideshow_pick_slide)
                    TextButton(
                        onClick = onTogglePicker,
                        modifier = Modifier.semantics { onClick(label = pickLabel, action = null) },
                    ) {
                        Text(
                            text = "${slideIndex + 1} / ${slideCount.coerceAtLeast(1)}",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    IconButton(onClick = { onStep(1) }, enabled = slideIndex < slideCount - 1) {
                        Icon(Icons.Outlined.ChevronRight, contentDescription = stringResource(R.string.suite_next_part))
                    }
                }
            }
        }
    }
}

@Composable
private fun InkTools(
    activeInkColorHex: String,
    canClearInk: Boolean,
    onSelectInkColor: (String) -> Unit,
    onClearInk: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        ColorSwatchGrid(
            swatches = PRESENTER_INK_COLORS,
            selectedRgb = slideshowInkRgb(activeInkColorHex),
            onSelect = { rgb -> onSelectInkColor(HexColor.formatRgbHex(rgb.toLong())) },
        )
        IconButton(onClick = onClearInk, enabled = canClearInk) {
            Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.suite_slideshow_clear_ink))
        }
    }
}

@Composable
private fun ToolToggle(
    icon: ImageVector,
    @StringRes labelRes: Int,
    selected: Boolean,
    labelled: Boolean,
    onClick: () -> Unit,
) {
    if (labelled) {
        FilterChip(
            selected = selected,
            onClick = onClick,
            leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp)) },
            label = { Text(stringResource(labelRes)) },
        )
    } else {
        FilledIconToggleButton(checked = selected, onCheckedChange = { onClick() }) {
            Icon(icon, contentDescription = stringResource(labelRes))
        }
    }
}
