package com.lifelog.app.ui.events

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Functions
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.lifelog.app.domain.compute.ComputedSpecCodec
import com.lifelog.app.domain.compute.FormulaCheck
import com.lifelog.app.domain.compute.FormulaEdits
import com.lifelog.app.domain.compute.FormulaError
import com.lifelog.app.domain.compute.FormulaSuggestions
import com.lifelog.app.domain.compute.FormulaText
import com.lifelog.app.domain.compute.FunctionDef
import com.lifelog.app.domain.compute.FunctionRegistry
import com.lifelog.app.domain.compute.PreviewResult
import com.lifelog.app.domain.compute.SpecState
import com.lifelog.app.domain.compute.Suggestion
import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.FieldValue
import com.lifelog.app.domain.model.isComputed
import com.lifelog.app.ui.components.SectionHeader
import com.lifelog.app.ui.components.SheetHeader
import com.lifelog.app.ui.theme.Spacing
import com.lifelog.app.util.toShortDisplayDate

/*
 * The parts of the event editor that are about computed fields: the formula in the field
 * sheet, the list of functions, and what the field list says about a formula.
 */

/** What the editor calls a computed field where it names the type of the others. */
internal const val COMPUTED_LABEL = "Computed"

/** From this window height on, the formula and the suggestions both fit above the keyboard. */
private const val MIN_HEIGHT_FOR_STRIP_DP = 480

/** Decimals the field sheet offers; null is automatic. */
private val decimalChoices = listOf(null, 0, 1, 2, 3, 4)

/** The formula in the field sheet, as it is being edited. */
@Stable
internal class FormulaEditorState(text: TextFieldValue, decimals: Int?, unreadable: String?) {
    var text by mutableStateOf(text)
    var decimals by mutableStateOf(decimals)

    /** The stored formula if this version cannot read it, until the user replaces it. */
    var unreadable by mutableStateOf(unreadable)

    /** [field] is the one being edited, and [siblings] are the event's other fields. */
    @Composable
    fun check(field: EventField, siblings: List<EventField>): FormulaCheck =
        remember(field, siblings, text.text, decimals, unreadable) {
            unreadable?.let { FormulaCheck.Ok(it) }
                ?: FormulaEdits.check(field, text.text, decimals, siblings + field)
        }

    companion object {
        val Saver = listSaver<FormulaEditorState, Any?>(
            save = { listOf(it.text.text, it.text.selection.start, it.text.selection.end, it.decimals, it.unreadable) },
            restore = { (text, start, end, decimals, unreadable) ->
                FormulaEditorState(
                    TextFieldValue(text as String, TextRange(start as Int, end as Int)),
                    decimals as Int?,
                    unreadable as String?
                )
            }
        )
    }
}

@Composable
internal fun rememberFormulaEditorState(field: EventField?, siblings: List<EventField>): FormulaEditorState =
    rememberSaveable(saver = FormulaEditorState.Saver) {
        val stored = field?.takeIf { it.isComputed }?.computedSpecJson?.let(ComputedSpecCodec::decode)
        val spec = (stored as? SpecState.Readable)?.spec
        val text = spec?.let { FormulaText.toDisplay(it.source, siblings + listOfNotNull(field)) }.orEmpty()
        FormulaEditorState(
            TextFieldValue(text, TextRange(text.length)),
            spec?.decimals,
            (stored as? SpecState.Unreadable)?.raw
        )
    }

@Composable
internal fun SavedFieldCaption() {
    Text(
        "A saved field can't be switched between entered and computed. Add a new field instead.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** The formula of [field] with everything that helps to write it. [check] is of its current text. */
@Composable
internal fun FormulaSection(
    state: FormulaEditorState,
    field: EventField,
    siblings: List<EventField>,
    check: FormulaCheck,
    preview: suspend (EventField) -> PreviewResult
) {
    val unreadable = state.unreadable
    if (unreadable != null) {
        UnreadableFormula(unreadable, onReplace = { state.unreadable = null })
    } else {
        FormulaInput(state, field, siblings, check, preview)
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun FormulaInput(
    state: FormulaEditorState,
    field: EventField,
    siblings: List<EventField>,
    check: FormulaCheck,
    preview: suspend (EventField) -> PreviewResult
) {
    val fields = remember(field, siblings) { FormulaSuggestions.fieldsFor(field.id, siblings + field) }
    val text = state.text
    val suggestions = remember(text.text, text.selection, fields) {
        FormulaSuggestions.suggest(
            text.text, text.selection.start, text.selection.end, fields, FunctionRegistry.all
        )
    }
    val focusRequester = remember { FocusRequester() }
    val pick = { picked: Suggestion ->
        val (newText, cursor) = FormulaSuggestions.apply(text.text, suggestions, picked)
        state.text = TextFieldValue(newText, TextRange(cursor))
        focusRequester.requestFocus()
    }

    val keyboard = LocalSoftwareKeyboardController.current
    var showFunctions by rememberSaveable { mutableStateOf(false) }
    var isFocused by remember { mutableStateOf(false) }
    val belowField = remember { BringIntoViewRequester() }
    val keyboardIsOpen = WindowInsets.isImeVisible
    // The text field only keeps its own cursor above the keyboard, not what is under it. On a
    // phone on its side there is room for one of the two, and that has to be the cursor.
    val hasRoomForBoth = LocalConfiguration.current.screenHeightDp >= MIN_HEIGHT_FOR_STRIP_DP
    LaunchedEffect(isFocused, keyboardIsOpen, text.text, hasRoomForBoth) {
        if (isFocused && hasRoomForBoth) belowField.bringIntoView()
    }

    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        val error = (check as? FormulaCheck.Invalid)?.error
        OutlinedTextField(
            value = text,
            onValueChange = { state.text = it },
            label = { Text("Formula") },
            isError = error != null && error != FormulaError.EmptyFormula,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false
            ),
            maxLines = 6,
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
                .onFocusChanged { isFocused = it.isFocused }
        )
        Column(
            modifier = Modifier.bringIntoViewRequester(belowField),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            SuggestionStrip(suggestions.items, pick)
            if (fields.isEmpty()) {
                Text(
                    "Add a Number or Yes/No field to use it in a formula",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            FormulaMessage(field, check, preview)
        }
        FilledTonalButton(
            onClick = {
                // It would cover half of the list.
                keyboard?.hide()
                showFunctions = true
            }
        ) {
            Icon(Icons.Rounded.Functions, null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(Spacing.xs))
            Text("Functions")
        }
    }

    if (showFunctions) {
        FunctionListSheet(
            onPick = { function ->
                pick(Suggestion.Function(function.name))
                showFunctions = false
                keyboard?.show()
            },
            onDismiss = { showFunctions = false }
        )
    }
}

/** One row, always as tall as a chip, so that nothing moves when there is nothing to offer. */
@Composable
private fun SuggestionStrip(items: List<Suggestion>, onPick: (Suggestion) -> Unit) {
    val listState = rememberLazyListState()
    LaunchedEffect(items) { listState.scrollToItem(0) }
    LazyRow(
        state = listState,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        items(items) { item ->
            SuggestionChip(onClick = { onPick(item) }, label = { Text(item.label, maxLines = 1) })
        }
    }
}

/** What is wrong with the formula or, when nothing is, what it gives for the newest entry. */
@Composable
private fun FormulaMessage(
    field: EventField,
    check: FormulaCheck,
    preview: suspend (EventField) -> PreviewResult
) {
    var result by remember { mutableStateOf<PreviewResult?>(null) }
    LaunchedEffect(field, check) {
        result = (check as? FormulaCheck.Ok)?.let { preview(field.copy(computedSpecJson = it.computedSpecJson)) }
    }
    val error = (check as? FormulaCheck.Invalid)?.error
    Text(
        error?.message() ?: result?.message(field.unit).orEmpty(),
        style = MaterialTheme.typography.bodySmall,
        color = if (error == null || error == FormulaError.EmptyFormula) MaterialTheme.colorScheme.onSurfaceVariant
        else MaterialTheme.colorScheme.error
    )
}

@Composable
private fun UnreadableFormula(raw: String, onReplace: () -> Unit) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        OutlinedTextField(
            value = raw,
            onValueChange = {},
            readOnly = true,
            label = { Text("Formula from a newer version") },
            maxLines = 6,
            modifier = Modifier.fillMaxWidth()
        )
        FilledTonalButton(onClick = { confirming = true }) { Text("Replace formula") }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Replace formula?") },
            text = {
                Text("This formula was made with a newer version of LifeLog. Editing it here will replace it.")
            },
            confirmButton = {
                TextButton(onClick = { confirming = false; onReplace() }) { Text("Replace") }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }) { Text("Cancel") }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DecimalsRow(state: FormulaEditorState) {
    if (state.unreadable != null) return
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        SectionHeader("Decimals")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            // A restored formula can have more decimals than are offered here.
            (decimalChoices + state.decimals).distinct().forEach { choice ->
                FilterChip(
                    selected = state.decimals == choice,
                    onClick = { state.decimals = choice },
                    label = { Text(choice?.toString() ?: "Auto", style = MaterialTheme.typography.labelSmall) }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FunctionListSheet(onPick: (FunctionDef) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SheetHeader(title = "Functions", onClose = onDismiss)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = Spacing.xxl)
            ) {
                FunctionRegistry.all.groupBy { it.category }.forEach { (category, functions) ->
                    SectionHeader(
                        category,
                        modifier = Modifier.padding(
                            start = Spacing.sheetEdge, end = Spacing.sheetEdge,
                            top = Spacing.md, bottom = Spacing.xs
                        )
                    )
                    functions.forEach { function ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPick(function) }
                                .padding(horizontal = Spacing.sheetEdge, vertical = Spacing.sm),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(function.signature, style = MaterialTheme.typography.titleSmall)
                            Text(function.summary, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Example: ${function.example}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The line in the field list about a formula that needs the user; nothing for any other field. */
@Composable
internal fun FormulaStatus(field: EventField, isBroken: Boolean) {
    val isUnreadable = remember(field) {
        field.isComputed && field.computedSpecJson?.let(ComputedSpecCodec::decode) is SpecState.Unreadable
    }
    if (isBroken) {
        Text(
            "Formula needs attention",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
    } else if (isUnreadable) {
        Text(
            "Formula from a newer version",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun EditBlockedDialog(block: EditBlock, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.WarningAmber, null, tint = MaterialTheme.colorScheme.tertiary) },
        title = {
            Text(
                when (block) {
                    is EditBlock.FieldInUse -> "Field in use"
                    is EditBlock.BrokenFormula -> "Formula needs attention"
                }
            )
        },
        text = { Text(block.message()) },
        confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } }
    )
}

internal fun EditBlock.message(): String = when (this) {
    is EditBlock.FieldInUse -> {
        val users = usedBy.map { "'$it'" }
        if (users.size == 1) {
            "'$fieldName' is used by the formula for ${users.single()}. Edit or remove ${users.single()} first."
        } else {
            "'$fieldName' is used by the formulas for ${users.joinWithAnd()}. Edit or remove them first."
        }
    }
    is EditBlock.BrokenFormula -> "Fix the formula for '$fieldName' before saving. ${error.message()}"
}

internal fun FormulaError.message(): String = when (this) {
    FormulaError.EmptyFormula -> "Enter a formula."
    is FormulaError.Syntax -> error.detail
    is FormulaError.UnknownFieldName -> "There's no field called '$name'."
    is FormulaError.AmbiguousFieldName -> "Two fields are called '$name'. Rename one to use it in a formula."
    is FormulaError.UnknownField -> "This formula uses a field that no longer exists."
    is FormulaError.UnusableField ->
        "'$name' is a ${type.displayName} field. Formulas can only use Number and Yes/No fields."
    is FormulaError.Cycle -> "This formula refers back to itself: ${names.joinToString(" → ")}."
    FormulaError.BadDecimals -> "Decimals must be between 0 and 10."
}

internal fun PreviewResult.message(unit: String): String = when (this) {
    PreviewResult.NoEntries -> "Preview appears once this event has entries"
    is PreviewResult.Value -> {
        val shown = listOf(FieldValue.Numeric(value).displayString(), unit).filter { it.isNotBlank() }
        "Latest entry (${createdAt.toShortDisplayDate()}): ${shown.joinToString(" ")}"
    }
    is PreviewResult.Missing -> when (emptyFields.size) {
        0 -> "No value for the latest entry"
        1 -> "No value for the latest entry (${emptyFields.single()} is empty)"
        else -> "No value for the latest entry (${emptyFields.joinWithAnd()} are empty)"
    }
}

/** "a", "a and b", "a, b and c". */
private fun List<String>.joinWithAnd(): String =
    if (size < 2) joinToString() else "${dropLast(1).joinToString()} and ${last()}"
