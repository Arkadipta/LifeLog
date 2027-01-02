package com.lifelog.app.ui.events

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Label
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lifelog.app.domain.compute.FormulaCheck
import com.lifelog.app.domain.compute.FormulaEdits
import com.lifelog.app.domain.compute.PreviewResult
import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.FieldType
import com.lifelog.app.domain.model.isComputed
import com.lifelog.app.ui.components.ColorDot
import com.lifelog.app.ui.components.IconTile
import com.lifelog.app.ui.components.LabelChip
import com.lifelog.app.ui.components.LifeLogCard
import com.lifelog.app.ui.components.SectionHeader
import com.lifelog.app.ui.components.SheetHeader
import com.lifelog.app.ui.theme.bestContentColor
import com.lifelog.app.ui.theme.EventColors
import com.lifelog.app.ui.theme.Sizing
import com.lifelog.app.ui.theme.Spacing
import com.lifelog.app.util.eventIconCategories
import com.lifelog.app.util.iconForName
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateEventScreen(
    eventId: Long = 0L,
    onNavigateBack: () -> Unit,
    viewModel: CreateEventViewModel = hiltViewModel(),
    draftConfig: EventDraftConfig? = null
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val isDraft = draftConfig != null

    LaunchedEffect(eventId) {
        if (eventId != 0L) viewModel.loadEvent(eventId)
    }

    LaunchedEffect(draftConfig) {
        if (draftConfig != null) viewModel.seedDraftOnce(draftConfig)
    }

    LaunchedEffect(state.isSaved) {
        if (state.isSaved) onNavigateBack()
    }

    var showAddFieldSheet by rememberSaveable { mutableStateOf(false) }
    var editingFieldIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    // Hoisted out of AppearancePicker (rather than local remember there) because that
    // composable is invoked from inside a LazyColumn item{} block, whose per-item
    // rememberSaveable scoping does not reliably restore across Activity recreation.
    var showColorSheet by rememberSaveable { mutableStateOf(false) }
    var showIconSheet by rememberSaveable { mutableStateOf(false) }

    val brokenFormulas = remember(state.fields) { FormulaEdits.brokenFormulas(state.fields) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when {
                            isDraft -> "Configure Event"
                            eventId == 0L -> "New Event"
                            else -> "Edit Event"
                        }
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back")
                    }
                },
                actions = {
                    if (isDraft) {
                        TextButton(onClick = { viewModel.confirmDraft(draftConfig.onConfirm) }) {
                            Text("Next")
                            Spacer(Modifier.width(Spacing.xs))
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowForward,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    } else {
                        IconButton(
                            onClick = { viewModel.save(eventId) },
                            enabled = !state.isLoading
                        ) {
                            if (state.isLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            } else {
                                Icon(Icons.Rounded.Check, "Save")
                            }
                        }
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(Spacing.screenEdge),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg)
        ) {
            item {
                OutlinedTextField(
                    value = state.name,
                    onValueChange = viewModel::setName,
                    label = { Text("Event Name *") },
                    isError = state.nameError != null,
                    supportingText = state.nameError?.let { { Text(it) } },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
            }

            item {
                OutlinedTextField(
                    value = state.description,
                    onValueChange = viewModel::setDescription,
                    label = { Text("Description") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 3
                )
            }

            item {
                OutlinedTextField(
                    value = state.category,
                    onValueChange = viewModel::setCategory,
                    label = { Text("Tag / Category") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Label, null) }
                )
            }

            item {
                AppearancePicker(
                    colorArgb = state.colorArgb,
                    iconName = state.iconName,
                    onColorSelect = viewModel::setColor,
                    onIconSelect = viewModel::setIcon,
                    showColorSheet = showColorSheet,
                    onShowColorSheetChange = { showColorSheet = it },
                    showIconSheet = showIconSheet,
                    onShowIconSheetChange = { showIconSheet = it }
                )
            }

            // In draft mode (CSV import) fields come from the spreadsheet columns and
            // are reviewed in a later step, so the manual Fields editor is hidden.
            if (isDraft) {
                item {
                    Text(
                        "Fields will be created from the columns in your CSV file in the next steps.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SectionHeader("Fields")
                        FilledTonalButton(onClick = { showAddFieldSheet = true }) {
                            Icon(Icons.Rounded.Add, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(Spacing.xs))
                            Text("Add Field")
                        }
                    }
                }

                itemsIndexed(state.fields) { index, field ->
                    FieldConfigCard(
                        field = field,
                        formulaIsBroken = field.id in brokenFormulas,
                        index = index,
                        totalCount = state.fields.size,
                        onEdit = { editingFieldIndex = index },
                        onDelete = { viewModel.removeField(index) },
                        onMoveUp = { viewModel.moveFieldUp(index) },
                        onMoveDown = { viewModel.moveFieldDown(index) }
                    )
                }
            }

            item { Spacer(Modifier.height(Spacing.fabClearance - Spacing.screenEdge)) }
        }
    }

    if (showAddFieldSheet) {
        AddFieldSheet(
            fieldId = state.nextFieldId,
            siblings = state.fields,
            preview = viewModel::preview,
            onDismiss = { showAddFieldSheet = false },
            onAdd = { field ->
                viewModel.addField(field)
                showAddFieldSheet = false
            }
        )
    }

    editingFieldIndex?.let { idx ->
        if (idx < state.fields.size) {
            AddFieldSheet(
                existingField = state.fields[idx],
                fieldId = state.fields[idx].id,
                siblings = state.fields - state.fields[idx],
                preview = viewModel::preview,
                onDismiss = { editingFieldIndex = null },
                onAdd = { field ->
                    if (viewModel.updateField(idx, field)) editingFieldIndex = null
                }
            )
        }
    }

    state.blocked?.let { EditBlockedDialog(it, onDismiss = viewModel::dismissBlocked) }

    if (state.showTypeChangeWarning) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissTypeChangeWarning() },
            icon = {
                Icon(
                    Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.tertiary
                )
            },
            title = { Text("Field type changed") },
            text = {
                Text(
                    "This field already contains data.\n\n" +
                        "Existing values will not be converted automatically. Legacy " +
                        "values may behave differently in editing screens, charts, " +
                        "filters, and sorting.\n\n" +
                        "Continue anyway?"
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.confirmTypeChangeAndSave(eventId) }) {
                    Text("Continue")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissTypeChangeWarning() }) {
                    Text("Cancel")
                }
            }
        )
    }
}

/**
 * Compact appearance controls: color and icon shown side-by-side under a single
 * header, so they take one row instead of two stacked pickers (keeps the Fields
 * section above the fold on small phones). Each tile previews the current
 * selection and opens its picker sheet.
 */
@Composable
private fun AppearancePicker(
    colorArgb: Int,
    iconName: String,
    onColorSelect: (Int) -> Unit,
    onIconSelect: (String) -> Unit,
    showColorSheet: Boolean,
    onShowColorSheetChange: (Boolean) -> Unit,
    showIconSheet: Boolean,
    onShowIconSheetChange: (Boolean) -> Unit
) {
    val accent = Color(colorArgb)

    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        SectionHeader("Appearance")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            AppearanceTile(
                label = "Color",
                onClick = { onShowColorSheetChange(true) },
                modifier = Modifier.weight(1f)
            ) {
                ColorSwatch(accent, size = Sizing.iconTileSmall)
            }
            AppearanceTile(
                label = "Icon",
                onClick = { onShowIconSheetChange(true) },
                modifier = Modifier.weight(1f)
            ) {
                IconTile(icon = iconForName(iconName), tint = accent, size = Sizing.iconTileSmall)
            }
        }
    }

    if (showColorSheet) {
        ColorPickerSheet(
            selected = colorArgb,
            onSelect = { onColorSelect(it); onShowColorSheetChange(false) },
            onDismiss = { onShowColorSheetChange(false) }
        )
    }
    if (showIconSheet) {
        IconPickerSheet(
            selected = iconName,
            onSelect = { onIconSelect(it); onShowIconSheetChange(false) },
            onDismiss = { onShowIconSheetChange(false) }
        )
    }
}

/** One half of the appearance row: a tappable tile showing a preview and label. */
@Composable
private fun AppearanceTile(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: @Composable () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(Spacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.CenterHorizontally)
        ) {
            leading()
            Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
        }
    }
}

/** Solid color tile previewing the chosen accent in the appearance row. */
@Composable
private fun ColorSwatch(color: Color, size: Dp = Sizing.iconTile) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = color,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.size(size)
    ) {}
}

/**
 * Color picker sheet: a small set of curated presets for quick taps, plus a hue
 * wheel + brightness slider so any custom color can be chosen (dark and
 * low-contrast included — that's allowed by design). HSV is the source of truth
 * while editing; [presetArgb] preserves the exact stored value when a preset is
 * tapped and is cleared once the wheel/slider is touched.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ColorPickerSheet(
    selected: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val initialHsv = remember(selected) {
        FloatArray(3).also { android.graphics.Color.colorToHSV(selected, it) }
    }
    var hue by remember { mutableStateOf(initialHsv[0]) }
    var saturation by remember { mutableStateOf(initialHsv[1]) }
    var value by remember { mutableStateOf(initialHsv[2]) }
    var presetArgb by remember {
        mutableStateOf(if (EventColors.any { it.toArgb() == selected }) selected else null)
    }

    val current = Color.hsv(hue, saturation, value)
    val resultArgb = presetArgb ?: current.toArgb()

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SheetHeader(title = "Choose Color", onClose = onDismiss)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Spacing.sheetEdge)
                    .padding(bottom = Spacing.xxl),
                verticalArrangement = Arrangement.spacedBy(Spacing.lg)
            ) {
                ColorPreview(current)

                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    SectionHeader("Palette")
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                        EventColors.forEach { color ->
                            val argb = color.toArgb()
                            ColorDot(
                                color = color,
                                selected = argb == presetArgb,
                                onClick = {
                                    val hsv = FloatArray(3)
                                    android.graphics.Color.colorToHSV(argb, hsv)
                                    hue = hsv[0]; saturation = hsv[1]; value = hsv[2]
                                    presetArgb = argb
                                },
                                size = 44.dp
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    SectionHeader("Custom")
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        ColorWheel(
                            hue = hue,
                            saturation = saturation,
                            value = value,
                            onChange = { h, s -> hue = h; saturation = s; presetArgb = null }
                        )
                    }
                    ValueSlider(
                        hue = hue,
                        saturation = saturation,
                        value = value,
                        onChange = { value = it; presetArgb = null },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Button(
                    onClick = { onSelect(resultArgb) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(Sizing.cta)
                ) {
                    Text("Select color")
                }
            }
        }
    }
}

/** Live preview: the working color with its hex in the contrast-adaptive on-color. */
@Composable
private fun ColorPreview(color: Color) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = color,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                "#%06X".format(0xFFFFFF and color.toArgb()),
                style = MaterialTheme.typography.titleMedium,
                color = color.bestContentColor()
            )
        }
    }
}

/**
 * Hue-saturation wheel: angle = hue, radius from center = saturation. Drawn at
 * the current [value] (darkened toward the rim of brightness) with a draggable
 * thumb. The pointer math and the sweep gradient share the same angle
 * convention so the thumb always sits on the color it selects.
 */
@Composable
private fun ColorWheel(
    hue: Float,
    saturation: Float,
    value: Float,
    onChange: (hue: Float, saturation: Float) -> Unit,
    modifier: Modifier = Modifier,
    diameter: Dp = 224.dp
) {
    val hueColors = remember {
        listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)
    }
    Canvas(
        modifier = modifier
            .size(diameter)
            .pointerInput(Unit) {
                detectTapGestures { handleWheelInput(it, size, onChange) }
            }
            .pointerInput(Unit) {
                detectDragGestures { change, _ -> handleWheelInput(change.position, size, onChange) }
            }
    ) {
        val radius = this.size.minDimension / 2f
        val center = Offset(this.size.width / 2f, this.size.height / 2f)
        drawCircle(Brush.sweepGradient(hueColors, center), radius, center)
        drawCircle(
            Brush.radialGradient(listOf(Color.White, Color.Transparent), center, radius),
            radius,
            center
        )
        if (value < 1f) drawCircle(Color.Black.copy(alpha = 1f - value), radius, center)

        val angle = Math.toRadians(hue.toDouble())
        val thumbDist = saturation * radius
        val thumb = Offset(
            center.x + (cos(angle) * thumbDist).toFloat(),
            center.y + (sin(angle) * thumbDist).toFloat()
        )
        drawCircle(Color.White, 9.dp.toPx(), thumb)
        drawCircle(Color.Black.copy(alpha = 0.4f), 9.dp.toPx(), thumb, style = Stroke(2.dp.toPx()))
    }
}

private fun handleWheelInput(pos: Offset, size: IntSize, onChange: (Float, Float) -> Unit) {
    val radius = min(size.width, size.height) / 2f
    val dx = pos.x - size.width / 2f
    val dy = pos.y - size.height / 2f
    val saturation = (hypot(dx, dy) / radius).coerceIn(0f, 1f)
    var degrees = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
    if (degrees < 0f) degrees += 360f
    onChange(degrees, saturation)
}

/** Brightness (value) slider: black → the full-brightness hue, with a draggable thumb. */
@Composable
private fun ValueSlider(
    hue: Float,
    saturation: Float,
    value: Float,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val fullColor = Color.hsv(hue, saturation, 1f)
    Canvas(
        modifier = modifier
            .height(28.dp)
            .pointerInput(Unit) {
                detectTapGestures { onChange((it.x / size.width).coerceIn(0f, 1f)) }
            }
            .pointerInput(Unit) {
                detectDragGestures { change, _ -> onChange((change.position.x / size.width).coerceIn(0f, 1f)) }
            }
    ) {
        val trackHeight = this.size.height
        val trackWidth = this.size.width
        val r = trackHeight / 2f
        drawRoundRect(
            brush = Brush.horizontalGradient(listOf(Color.Black, fullColor)),
            cornerRadius = CornerRadius(r, r)
        )
        val tx = (value * trackWidth).coerceIn(r, trackWidth - r)
        drawCircle(Color.White, r * 0.7f, Offset(tx, trackHeight / 2f))
        drawCircle(Color.Black.copy(alpha = 0.35f), r * 0.7f, Offset(tx, trackHeight / 2f), style = Stroke(2.dp.toPx()))
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun IconPickerSheet(
    selected: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SheetHeader(title = "Choose Icon", onClose = onDismiss)
            // One verticalScroll container (mirroring ColorPickerSheet) rather than a
            // LazyVerticalGrid: the sheet's nested-scroll wiring then cooperates with
            // the scroll, so drags move the icon list and only fall through to dismiss
            // the sheet when it is already at the top. The bounded LazyVerticalGrid
            // fought the sheet for the gesture under Material3 1.3.1 — intermittently
            // freezing upward swipes and dismissing on downward ones. The icon set is
            // small and fixed (~130), so eager FlowRow layout costs nothing meaningful.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Spacing.sheetEdge)
                    .padding(bottom = Spacing.xxl),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                eventIconCategories.forEach { category ->
                    SectionHeader(
                        category.title,
                        modifier = Modifier.padding(top = Spacing.sm, bottom = Spacing.xs)
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                        category.icons.forEach { (key, icon) ->
                            val isSelected = key == selected
                            Surface(
                                onClick = { onSelect(key) },
                                shape = MaterialTheme.shapes.medium,
                                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainerHighest,
                                modifier = Modifier.size(56.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = key,
                                        tint = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FieldConfigCard(
    field: EventField,
    formulaIsBroken: Boolean,
    index: Int,
    totalCount: Int,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit
) {
    LifeLogCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                Text(field.name, style = MaterialTheme.typography.titleSmall)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LabelChip(if (field.isComputed) COMPUTED_LABEL else field.type.displayName)
                    if (field.isRequired) {
                        LabelChip(
                            "Required",
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                    if (field.unit.isNotBlank()) {
                        LabelChip(
                            field.unit,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                FormulaStatus(field, formulaIsBroken)
            }

            Column {
                IconButton(onClick = onMoveUp, enabled = index > 0, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.KeyboardArrowUp, "Move up", modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onMoveDown, enabled = index < totalCount - 1, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.KeyboardArrowDown, "Move down", modifier = Modifier.size(18.dp))
                }
            }

            IconButton(onClick = onEdit) { Icon(Icons.Rounded.Edit, "Edit") }
            IconButton(onClick = onDelete) {
                Icon(Icons.Rounded.Delete, "Delete", tint = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddFieldSheet(
    existingField: EventField? = null,
    fieldId: Long,
    siblings: List<EventField>,
    preview: suspend (EventField) -> PreviewResult,
    onDismiss: () -> Unit,
    onAdd: (EventField) -> Unit
) {
    var name by rememberSaveable { mutableStateOf(existingField?.name ?: "") }
    var fieldType by rememberSaveable { mutableStateOf(existingField?.type ?: FieldType.TEXT) }
    var isComputed by rememberSaveable { mutableStateOf(existingField?.isComputed ?: false) }
    var unit by rememberSaveable { mutableStateOf(existingField?.unit ?: "") }
    var isRequired by rememberSaveable { mutableStateOf(existingField?.isRequired ?: false) }
    var options by rememberSaveable { mutableStateOf(existingField?.options?.joinToString("\n") ?: "") }
    var nameError by rememberSaveable { mutableStateOf<String?>(null) }

    val formula = rememberFormulaEditorState(existingField, siblings)
    // A computed field is a Number field whose values come from a formula.
    val draft = EventField(id = fieldId, name = name.trim(), type = FieldType.NUMERIC, unit = unit.trim())
    val check = if (isComputed) formula.check(draft, siblings) else null
    val isSavedField = fieldId > 0L

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SheetHeader(
                title = if (existingField == null) "Add Field" else "Edit Field",
                onClose = onDismiss
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Spacing.sheetEdge)
                    .padding(bottom = Spacing.xxl),
                verticalArrangement = Arrangement.spacedBy(Spacing.lg)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; nameError = null },
                    label = { Text("Field Name *") },
                    isError = nameError != null,
                    supportingText = nameError?.let { { Text(it) } },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    SectionHeader("Field Type")
                    LazyRow(
                        state = rememberLazyListState(if (isComputed) FieldType.entries.size else 0),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(FieldType.entries) { type ->
                            FilterChip(
                                selected = !isComputed && fieldType == type,
                                onClick = { fieldType = type; isComputed = false },
                                enabled = !isSavedField || !isComputed,
                                label = { Text(type.displayName, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                        item {
                            FilterChip(
                                selected = isComputed,
                                onClick = { isComputed = true },
                                enabled = !isSavedField || isComputed,
                                label = { Text(COMPUTED_LABEL, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                    if (isSavedField) SavedFieldCaption()
                }

                if (check != null) FormulaSection(formula, draft, siblings, check, preview)

                if (isComputed || fieldType == FieldType.NUMERIC) {
                    OutlinedTextField(
                        value = unit,
                        onValueChange = { unit = it },
                        label = { Text("Unit (e.g. kg, ml)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (isComputed) DecimalsRow(formula)

                if (!isComputed && (fieldType == FieldType.CHOICE || fieldType == FieldType.MULTI_SELECT)) {
                    OutlinedTextField(
                        value = options,
                        onValueChange = { options = it },
                        label = { Text("Options (one per line)") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 3,
                        maxLines = 6
                    )
                }

                if (!isComputed) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Required field", style = MaterialTheme.typography.bodyLarge)
                        Switch(checked = isRequired, onCheckedChange = { isRequired = it })
                    }
                }

                Button(
                    onClick = {
                        if (name.isBlank()) {
                            nameError = "Name is required"
                            return@Button
                        }
                        if (check is FormulaCheck.Ok) {
                            onAdd(draft.copy(computedSpecJson = check.computedSpecJson))
                            return@Button
                        }
                        onAdd(
                            EventField(
                                id = fieldId,
                                name = name.trim(),
                                type = fieldType,
                                unit = unit.trim(),
                                isRequired = isRequired,
                                options = if (fieldType == FieldType.CHOICE || fieldType == FieldType.MULTI_SELECT) {
                                    options.lines().map { it.trim() }.filter { it.isNotBlank() }
                                } else emptyList(),
                                // A formula on a field that is not a Number is ignored, but not lost.
                                computedSpecJson = existingField
                                    ?.takeIf { !it.isComputed && fieldType != FieldType.NUMERIC }
                                    ?.computedSpecJson
                            )
                        )
                    },
                    enabled = check !is FormulaCheck.Invalid,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(Sizing.cta)
                ) {
                    Text(if (existingField == null) "Add Field" else "Save Field")
                }
            }
        }
    }
}
