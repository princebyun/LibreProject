package com.libreproject.feature.suite.writer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.ContentControl
import com.libreproject.core.model.ContentControlInput
import com.libreproject.feature.suite.ContextualToolbar
import com.libreproject.feature.suite.R
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Fills the form field the cursor is in: one of its choices, or a date. */
@Composable
fun ContentControlBar(
    control: ContentControl,
    onFill: (ContentControlInput) -> Unit,
    modifier: Modifier = Modifier,
) {
    ContextualToolbar(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier,
        itemSpacing = LibreSpacing.sm,
    ) {
        Text(
            text = control.title.ifBlank { stringResource(R.string.suite_writer_form_field) },
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // A long name must not push the button off a phone's screen.
            modifier = Modifier.widthIn(max = 180.dp),
        )
        if (control.choices.isNotEmpty()) ChoiceButton(control, onFill)
        if (control.isDate) DateButton(control, onFill)
    }
}

@Composable
private fun ChoiceButton(control: ContentControl, onFill: (ContentControlInput) -> Unit) {
    var menuOpen by remember(control) { mutableStateOf(false) }
    Box {
        FilledTonalButton(onClick = { menuOpen = true }) {
            Text(stringResource(R.string.suite_writer_form_choose_item))
            Icon(imageVector = Icons.Outlined.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            control.choices.forEachIndexed { index, choice ->
                DropdownMenuItem(
                    text = { Text(choice) },
                    onClick = {
                        menuOpen = false
                        onFill(ContentControlInput.Choice(index))
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateButton(control: ContentControl, onFill: (ContentControlInput) -> Unit) {
    var dialogOpen by rememberSaveable(control) { mutableStateOf(false) }
    FilledTonalButton(onClick = { dialogOpen = true }) {
        Icon(imageVector = Icons.Outlined.DateRange, contentDescription = null)
        Text(stringResource(R.string.suite_writer_form_choose_date))
    }
    if (!dialogOpen) return

    // The engine does not tell which date the field holds.
    val dateState = rememberDatePickerState(initialSelectedDateMillis = LocalDate.now().toPickerMillis())
    val selected = dateState.selectedDateMillis
    DatePickerDialog(
        onDismissRequest = { dialogOpen = false },
        confirmButton = {
            TextButton(
                onClick = {
                    dialogOpen = false
                    if (selected != null) onFill(ContentControlInput.Date(pickerDate(selected)))
                },
                enabled = selected != null,
            ) { Text(stringResource(R.string.suite_writer_form_date_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = { dialogOpen = false }) { Text(stringResource(R.string.suite_calc_dialog_cancel)) }
        },
    ) {
        DatePicker(state = dateState, modifier = Modifier.verticalScroll(rememberScrollState()))
    }
}

/** The date picker counts in UTC days, whatever the device's time zone is. */
internal fun LocalDate.toPickerMillis(): Long = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

internal fun pickerDate(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()

@Preview(showBackground = true, widthDp = 420)
@Composable
private fun ContentControlBarChoicePreview() {
    LibreTheme {
        ContentControlBar(
            control = ContentControl(title = "결재 상태", choices = listOf("승인", "반려", "보류")),
            onFill = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 420)
@Composable
private fun ContentControlBarDatePreview() {
    LibreTheme {
        ContentControlBar(control = ContentControl(isDate = true), onFill = {})
    }
}
