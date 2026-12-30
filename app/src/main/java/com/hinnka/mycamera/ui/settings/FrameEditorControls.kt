package com.hinnka.mycamera.ui.settings

import com.hinnka.mycamera.ui.components.AppModalBottomSheet

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.ui.theme.OnAccentColor
import com.hinnka.mycamera.R
import com.hinnka.mycamera.frame.DividerOrientation
import com.hinnka.mycamera.frame.ElementAlignment
import com.hinnka.mycamera.frame.FontWeight as FrameFontWeight
import com.hinnka.mycamera.frame.FrameEditorDraft
import com.hinnka.mycamera.frame.FrameBackgroundType
import com.hinnka.mycamera.frame.FrameElementDraft
import com.hinnka.mycamera.frame.FrameLocationFormat
import com.hinnka.mycamera.frame.FramePosition
import com.hinnka.mycamera.frame.FramePlacement
import com.hinnka.mycamera.frame.FrameReference
import com.hinnka.mycamera.frame.FrameTextStyle
import com.hinnka.mycamera.frame.LocationAddress
import com.hinnka.mycamera.frame.LocationDisplayMode
import com.hinnka.mycamera.frame.LocationFormatSpec
import com.hinnka.mycamera.frame.LocationPlaceField
import com.hinnka.mycamera.frame.LogoType
import com.hinnka.mycamera.frame.TextType
import com.hinnka.mycamera.ui.components.CustomSlider
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.viewmodel.CameraViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import java.io.File
import kotlin.math.roundToInt
import com.hinnka.mycamera.ui.icons.AppIcons

@Composable
internal fun ColorField(
    label: String,
    value: Int,
    onValueChange: (Int) -> Unit
) {
    var showPicker by remember { mutableStateOf(false) }

    Surface(
        onClick = { showPicker = true },
        color = Color.White.copy(alpha = 0.05f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = label,
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 12.sp
                )
                Text(
                    text = colorToHex(value),
                    color = Color.White.copy(alpha = 0.88f),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .checkerboardBackground()
                    .background(Color(value))
                    .border(1.dp, Color.White.copy(alpha = 0.24f), RoundedCornerShape(4.dp))
            )
        }
    }

    if (showPicker) {
        ColorPickerDialog(
            title = label,
            initialColor = value,
            onDismiss = { showPicker = false },
            onConfirm = { color ->
                showPicker = false
                onValueChange(color)
            }
        )
    }
}

@Composable
internal fun ColorPickerDialog(
    title: String,
    initialColor: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
    allowAlpha: Boolean = true
) {
    fun displayHex(color: Int): String = if (allowAlpha) colorToHex(color)
        else String.format(java.util.Locale.ROOT, "#%06X", color and 0xFFFFFF)

    fun parseHex(text: String): Int? = if (allowAlpha) parseColorHexInput(text)
        else text.trim().removePrefix("#")
            .takeIf { hex -> hex.length == 6 && hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } }
            ?.let(::parseColorHexInput)

    val hsv = remember(initialColor) {
        FloatArray(3).also { AndroidColor.colorToHSV(initialColor, it) }
    }
    var hue by remember(initialColor) { mutableStateOf(hsv[0]) }
    var saturation by remember(initialColor) { mutableStateOf(hsv[1]) }
    var value by remember(initialColor) { mutableStateOf(hsv[2]) }
    var alpha by remember(initialColor) { mutableStateOf((initialColor ushr 24) / 255f) }
    var selectedColor by remember(initialColor) { mutableIntStateOf(initialColor) }
    var colorHexText by remember(initialColor) { mutableStateOf(displayHex(initialColor)) }
    val isColorHexError = parseHex(colorHexText) == null

    fun updateColorFromHsv(
        newHue: Float = hue,
        newSaturation: Float = saturation,
        newValue: Float = value,
        newAlpha: Float = alpha
    ) {
        hue = newHue.coerceIn(0f, 360f)
        saturation = newSaturation.coerceIn(0f, 1f)
        value = newValue.coerceIn(0f, 1f)
        alpha = newAlpha.coerceIn(0f, 1f)
        selectedColor = hsvToColor(hue, saturation, value, alpha)
        colorHexText = displayHex(selectedColor)
    }

    fun updateColorFromHex(color: Int) {
        val parsedHsv = FloatArray(3).also { AndroidColor.colorToHSV(color, it) }
        hue = parsedHsv[0]
        saturation = parsedHsv[1]
        value = parsedHsv[2]
        alpha = (color ushr 24) / 255f
        selectedColor = color
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .checkerboardBackground()
                            .background(Color(selectedColor))
                            .border(1.dp, Color.White.copy(alpha = 0.24f), RoundedCornerShape(8.dp))
                    )
                    Text(
                        text = displayHex(selectedColor),
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                OutlinedTextField(
                    value = colorHexText,
                    onValueChange = { text ->
                        colorHexText = text
                        parseHex(text)?.let(::updateColorFromHex)
                    },
                    label = { Text(stringResource(R.string.frame_editor_color_hex_value)) },
                    supportingText = {
                        Text(
                            text = if (isColorHexError) {
                                stringResource(if (allowAlpha) R.string.frame_editor_color_hex_error else R.string.settings_accent_color_hex_error)
                            } else {
                                stringResource(if (allowAlpha) R.string.frame_editor_color_hex_hint else R.string.settings_accent_color_hex_hint)
                            }
                        )
                    },
                    isError = isColorHexError,
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Ascii),
                    modifier = Modifier.fillMaxWidth()
                )

                SaturationValuePicker(
                    hue = hue,
                    saturation = saturation,
                    value = value,
                    onColorPositionChange = { newSaturation, newValue ->
                        updateColorFromHsv(
                            newSaturation = newSaturation,
                            newValue = newValue
                        )
                    }
                )

                HuePicker(
                    hue = hue,
                    onHueChange = { updateColorFromHsv(newHue = it) }
                )

                if (allowAlpha) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.frame_editor_color_opacity),
                            color = Color.White.copy(alpha = 0.7f),
                            fontSize = 12.sp
                        )
                        Text(
                            text = "${(alpha * 100).roundToInt()}%",
                            color = Color.White.copy(alpha = 0.86f),
                            fontSize = 12.sp
                        )
                    }
                    CustomSlider(
                        value = alpha,
                        onValueChange = { updateColorFromHsv(newAlpha = it) },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(selectedColor) },
                enabled = !isColorHexError
            ) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
        containerColor = Color(0xFF1A1A1A),
        textContentColor = Color.White,
        titleContentColor = Color.White
    )
}

@Composable
private fun SaturationValuePicker(
    hue: Float,
    saturation: Float,
    value: Float,
    onColorPositionChange: (Float, Float) -> Unit
) {
    fun updatePosition(offset: Offset, width: Float, height: Float) {
        if (width <= 0f || height <= 0f) return
        onColorPositionChange(
            (offset.x / width).coerceIn(0f, 1f),
            (1f - offset.y / height).coerceIn(0f, 1f)
        )
    }

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(150.dp)
            .clip(RoundedCornerShape(12.dp))
            .pointerInput(hue) {
                detectDragGestures(
                    onDragStart = { offset -> updatePosition(offset, size.width.toFloat(), size.height.toFloat()) },
                    onDrag = { change, _ -> updatePosition(change.position, size.width.toFloat(), size.height.toFloat()) }
                )
            }
    ) {
        drawRect(
            brush = Brush.horizontalGradient(
                colors = listOf(Color.White, Color.hsv(hue, 1f, 1f))
            )
        )
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.Transparent, Color.Black)
            )
        )
        val marker = Offset(saturation * size.width, (1f - value) * size.height)
        drawCircle(Color.Black.copy(alpha = 0.45f), radius = 11.dp.toPx(), center = marker)
        drawCircle(Color.White, radius = 9.dp.toPx(), center = marker)
        drawCircle(Color.hsv(hue, saturation, value), radius = 7.dp.toPx(), center = marker)
    }
}

@Composable
private fun HuePicker(
    hue: Float,
    onHueChange: (Float) -> Unit
) {
    fun updateHue(offset: Offset, width: Float) {
        if (width <= 0f) return
        onHueChange(((offset.x / width).coerceIn(0f, 1f) * 360f).coerceIn(0f, 360f))
    }

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(20.dp)
            .clip(RoundedCornerShape(10.dp))
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { offset -> updateHue(offset, size.width.toFloat()) },
                    onDrag = { change, _ -> updateHue(change.position, size.width.toFloat()) }
                )
            }
    ) {
        drawRect(
            brush = Brush.horizontalGradient(
                colors = listOf(
                    Color.Red,
                    Color.Yellow,
                    Color.Green,
                    Color.Cyan,
                    Color.Blue,
                    Color.Magenta,
                    Color.Red
                )
            )
        )
        val x = (hue / 360f).coerceIn(0f, 1f) * (size.width - 20.dp.toPx()) + 10.dp.toPx()
        drawCircle(Color.Black.copy(alpha = 0.45f), radius = 10.dp.toPx(), center = Offset(x, size.height / 2f))
        drawCircle(Color.White, radius = 8.dp.toPx(), center = Offset(x, size.height / 2f))
        drawCircle(Color.hsv(hue, 1f, 1f), radius = 6.dp.toPx(), center = Offset(x, size.height / 2f))
    }
}

private fun Modifier.checkerboardBackground(): Modifier {
    return drawBehind {
        drawRect(Color.White.copy(alpha = 0.22f))
        val tileSize = 6.dp.toPx()
        var y = 0f
        var row = 0
        while (y < size.height) {
            var x = 0f
            var column = 0
            while (x < size.width) {
                if ((row + column) % 2 == 0) {
                    drawRect(
                        color = Color.Black.copy(alpha = 0.12f),
                        topLeft = Offset(x, y),
                        size = Size(
                            width = tileSize.coerceAtMost(size.width - x),
                            height = tileSize.coerceAtMost(size.height - y)
                        )
                    )
                }
                x += tileSize
                column++
            }
            y += tileSize
            row++
        }
    }
}

@Composable
internal fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, color = Color.White)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
internal fun <T> DropdownSelectionField(
    label: String,
    currentLabel: String,
    options: List<T>,
    optionLabel: @Composable (T) -> String,
    onSelected: (T) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.7f),
            fontSize = 12.sp
        )
        Box {
            OutlinedButton(
                onClick = { expanded = true },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = currentLabel,
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false }
            ) {
                options.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(optionLabel(option)) },
                        onClick = {
                            expanded = false
                            onSelected(option)
                        }
                    )
                }
            }
        }
    }
}

@Composable
internal fun RuleLine(text: String) {
    Text(
        text = text,
        color = Color.White.copy(alpha = 0.72f),
        fontSize = 13.sp
    )
}

internal enum class FrameElementType {
    TEXT,
    LOGO,
    DIVIDER,
    SPACER
}

internal fun createDraftElement(type: FrameElementType): FrameElementDraft {
    return when (type) {
        FrameElementType.TEXT -> FrameElementDraft.Text()
        FrameElementType.LOGO -> FrameElementDraft.Logo()
        FrameElementType.DIVIDER -> FrameElementDraft.Divider()
        FrameElementType.SPACER -> FrameElementDraft.Spacer()
    }
}

internal fun duplicateElement(element: FrameElementDraft): FrameElementDraft {
    return when (element) {
        is FrameElementDraft.Text -> element.copy(draftId = java.util.UUID.randomUUID().toString())
        is FrameElementDraft.Logo -> element.copy(draftId = java.util.UUID.randomUUID().toString())
        is FrameElementDraft.Divider -> element.copy(draftId = java.util.UUID.randomUUID().toString())
        is FrameElementDraft.Spacer -> element.copy(draftId = java.util.UUID.randomUUID().toString())
    }
}

internal fun updateElement(draft: FrameEditorDraft, updated: FrameElementDraft): FrameEditorDraft {
    return if (draft.elementsTop?.any { it.draftId == updated.draftId } == true) {
        draft.copy(
            elementsTop = draft.elementsTop.map { if (it.draftId == updated.draftId) updated else it },
            selectedElementId = updated.draftId
        )
    } else {
        draft.copy(
            elements = draft.elements.map { if (it.draftId == updated.draftId) updated else it },
            selectedElementId = updated.draftId
        )
    }
}

internal fun updateTextElementById(
    draft: FrameEditorDraft,
    elementId: String,
    updater: (FrameElementDraft.Text) -> FrameElementDraft.Text
): FrameEditorDraft {
    return if (draft.elementsTop?.any { it.draftId == elementId } == true) {
        draft.copy(
            elementsTop = draft.elementsTop.map { element ->
                if (element is FrameElementDraft.Text && element.draftId == elementId) {
                    updater(element)
                } else {
                    element
                }
            },
            selectedElementId = elementId
        )
    } else {
        draft.copy(
            elements = draft.elements.map { element ->
                if (element is FrameElementDraft.Text && element.draftId == elementId) {
                    updater(element)
                } else {
                    element
                }
            },
            selectedElementId = elementId
        )
    }
}

internal fun updateLogoElementById(
    draft: FrameEditorDraft,
    elementId: String,
    updater: (FrameElementDraft.Logo) -> FrameElementDraft.Logo
): FrameEditorDraft {
    return if (draft.elementsTop?.any { it.draftId == elementId } == true) {
        draft.copy(
            elementsTop = draft.elementsTop.map { element ->
                if (element is FrameElementDraft.Logo && element.draftId == elementId) {
                    updater(element)
                } else {
                    element
                }
            },
            selectedElementId = elementId
        )
    } else {
        draft.copy(
            elements = draft.elements.map { element ->
                if (element is FrameElementDraft.Logo && element.draftId == elementId) {
                    updater(element)
                } else {
                    element
                }
            },
            selectedElementId = elementId
        )
    }
}

internal fun FrameEditorDraft.applyLegacyCustomProperties(properties: Map<String, String>): FrameEditorDraft {
    if (properties.isEmpty()) return this

    val updatedElements = elements.map { element ->
        when (element) {
            is FrameElementDraft.Text -> {
                val overrideText = properties[element.textType.name]
                val fontFamily = if (element.textType == TextType.DEVICE_MODEL) {
                    properties["DEVICE_MODEL_FONT"]?.let { legacyFont ->
                        when (legacyFont) {
                            "Default" -> null
                            "SlacksideOne" -> "SlacksideOne.ttf"
                            else -> legacyFont
                        }
                    } ?: element.fontFamily
                } else {
                    element.fontFamily
                }
                element.copy(
                    overrideText = overrideText ?: element.overrideText,
                    fontFamily = fontFamily
                )
            }

            is FrameElementDraft.Logo -> {
                if (element.logoType == LogoType.BRAND) {
                    element.copy(overrideSource = properties["LOGO"] ?: element.overrideSource)
                } else {
                    element
                }
            }

            else -> element
        }
    }

    return copy(elements = updatedElements)
}

private fun colorToHex(color: Int): String {
    return if ((color ushr 24) == 0xFF) {
        String.format("#%06X", color and 0xFFFFFF)
    } else {
        String.format("#%08X", color)
    }
}

private fun parseColorHexInput(input: String): Int? {
    val hex = input.trim()
        .removePrefix("#")
        .removePrefix("0x")
        .removePrefix("0X")
    val argb = when (hex.length) {
        3 -> "FF${expandShortHex(hex)}"
        4 -> expandShortHex(hex)
        6 -> "FF$hex"
        8 -> hex
        else -> return null
    }
    if (!argb.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) {
        return null
    }
    return argb.toLong(16).toInt()
}

private fun expandShortHex(hex: String): String {
    return buildString(hex.length * 2) {
        hex.forEach { digit ->
            append(digit)
            append(digit)
        }
    }
}

private fun hsvToColor(hue: Float, saturation: Float, value: Float, alpha: Float): Int {
    return AndroidColor.HSVToColor(
        (alpha.coerceIn(0f, 1f) * 255).roundToInt(),
        floatArrayOf(
            hue.coerceIn(0f, 360f),
            saturation.coerceIn(0f, 1f),
            value.coerceIn(0f, 1f)
        )
    )
}

@Composable
internal fun frameElementTypeLabel(type: FrameElementType): String = when (type) {
    FrameElementType.TEXT -> stringResource(R.string.frame_editor_element_text)
    FrameElementType.LOGO -> stringResource(R.string.frame_editor_element_logo)
    FrameElementType.DIVIDER -> stringResource(R.string.frame_editor_element_divider)
    FrameElementType.SPACER -> stringResource(R.string.frame_editor_element_spacer)
}

@Composable
internal fun frameBackgroundTypeLabel(type: FrameBackgroundType): String = when (type) {
    FrameBackgroundType.COLOR -> stringResource(R.string.frame_editor_background_color)
    FrameBackgroundType.GAUSSIAN_BLUR -> stringResource(R.string.frame_editor_background_blur)
    FrameBackgroundType.LIQUID_GLASS -> stringResource(R.string.frame_editor_background_glass)
}

@Composable
internal fun framePositionLabel(position: FramePosition): String = when (position) {
    FramePosition.TOP -> stringResource(R.string.frame_editor_position_top)
    FramePosition.BOTTOM -> stringResource(R.string.frame_editor_position_bottom)
    FramePosition.BOTH -> stringResource(R.string.frame_editor_position_both)
    FramePosition.OVERLAY -> stringResource(R.string.frame_editor_position_overlay)
    FramePosition.BORDER -> stringResource(R.string.frame_editor_position_border)
    FramePosition.IMAGE -> stringResource(R.string.frame_editor_position_image)
}

@Composable
internal fun LocationFormatEditor(
    draftId: String,
    rawFormat: String?,
    onFormatChange: (String?) -> Unit,
) {
    val spec = FrameLocationFormat.parse(rawFormat)
    var rememberedPlaceFields by remember(draftId) {
        mutableStateOf(
            (spec as? LocationFormatSpec.PlaceName)?.fields ?: LocationPlaceField.DEFAULT_FIELDS
        )
    }
    if (spec is LocationFormatSpec.PlaceName) {
        rememberedPlaceFields = spec.fields
    }

    DropdownSelectionField(
        label = stringResource(R.string.frame_editor_text_format),
        currentLabel = locationDisplayModeLabel(spec.mode),
        options = LocationDisplayMode.entries,
        optionLabel = { locationDisplayModeLabel(it) },
        onSelected = { mode ->
            val newSpec = when (mode) {
                LocationDisplayMode.PLACE_NAME -> LocationFormatSpec.PlaceName(rememberedPlaceFields)
                LocationDisplayMode.DMS_COORDINATES -> LocationFormatSpec.DmsCoordinates
                LocationDisplayMode.DECIMAL_COORDINATES -> LocationFormatSpec.DecimalCoordinates
            }
            onFormatChange(newSpec.serialize())
        }
    )

    if (spec is LocationFormatSpec.PlaceName) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.frame_editor_location_place_fields),
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 12.sp
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                LocationPlaceField.ALL_ORDERED.forEach { field ->
                    val selected = field in spec.fields
                    FilterChip(
                        selected = selected,
                        onClick = {
                            val updated = spec.fields.toMutableSet()
                            if (selected) {
                                if (updated.size <= 1) return@FilterChip
                                updated.remove(field)
                            } else {
                                updated.add(field)
                            }
                            rememberedPlaceFields = updated
                            onFormatChange(LocationFormatSpec.PlaceName(updated).serialize())
                        },
                        label = {
                            Text(
                                text = locationPlaceFieldLabel(field),
                                fontSize = 12.sp
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = AccentColor.copy(alpha = 0.22f),
                            selectedLabelColor = AccentColor,
                            containerColor = Color.White.copy(alpha = 0.08f),
                            labelColor = Color.White.copy(alpha = 0.85f)
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            borderColor = Color.White.copy(alpha = 0.2f),
                            selectedBorderColor = AccentColor
                        )
                    )
                }
            }
        }
    }

    val previewText = FrameLocationFormat.format(
        spec = spec,
        latitude = 31.2304,
        longitude = 121.4737,
        address = LocationAddress.sample(),
        legacyLocation = null,
    )
    if (!previewText.isNullOrBlank()) {
        Text(
            text = stringResource(R.string.frame_editor_location_preview_format, previewText),
            color = Color.White.copy(alpha = 0.6f),
            fontSize = 12.sp
        )
    }
}

internal fun textFormatCategory(type: TextType): Int = when (type) {
    TextType.DATE, TextType.TIME, TextType.DATETIME -> 1
    TextType.LOCATION -> 2
    else -> 0
}

@Composable
private fun locationDisplayModeLabel(mode: LocationDisplayMode): String = when (mode) {
    LocationDisplayMode.PLACE_NAME -> stringResource(R.string.frame_editor_location_format_place_name)
    LocationDisplayMode.DMS_COORDINATES -> stringResource(R.string.frame_editor_location_format_dms)
    LocationDisplayMode.DECIMAL_COORDINATES -> stringResource(R.string.frame_editor_location_format_decimal)
}

@Composable
private fun locationPlaceFieldLabel(field: LocationPlaceField): String = when (field) {
    LocationPlaceField.COUNTRY -> stringResource(R.string.frame_editor_location_field_country)
    LocationPlaceField.PROVINCE -> stringResource(R.string.frame_editor_location_field_province)
    LocationPlaceField.CITY -> stringResource(R.string.frame_editor_location_field_city)
    LocationPlaceField.DISTRICT -> stringResource(R.string.frame_editor_location_field_district)
    LocationPlaceField.COMMUNE -> stringResource(R.string.frame_editor_location_field_commune)
}

@Composable
internal fun textTypeLabel(type: TextType): String = when (type) {
    TextType.DEVICE_MODEL -> stringResource(R.string.frame_editor_text_type_device_model)
    TextType.BRAND -> stringResource(R.string.frame_editor_text_type_brand)
    TextType.DATE -> stringResource(R.string.frame_editor_text_type_date)
    TextType.TIME -> stringResource(R.string.frame_editor_text_type_time)
    TextType.DATETIME -> stringResource(R.string.frame_editor_text_type_datetime)
    TextType.LOCATION -> stringResource(R.string.frame_editor_text_type_location)
    TextType.ISO -> stringResource(R.string.frame_editor_text_type_iso)
    TextType.SHUTTER_SPEED -> stringResource(R.string.frame_editor_text_type_shutter_speed)
    TextType.FOCAL_LENGTH -> stringResource(R.string.frame_editor_text_type_focal_length)
    TextType.FOCAL_LENGTH_35MM -> stringResource(R.string.frame_editor_text_type_focal_length_35mm)
    TextType.APERTURE -> stringResource(R.string.frame_editor_text_type_aperture)
    TextType.RESOLUTION -> stringResource(R.string.frame_editor_text_type_resolution)
    TextType.CUSTOM -> stringResource(R.string.frame_editor_text_type_custom)
    TextType.APP_NAME -> stringResource(R.string.frame_editor_text_type_app_name)
    TextType.FILTER_NAME -> stringResource(R.string.frame_editor_text_type_filter_name)
}

@Composable
internal fun logoTypeLabel(type: LogoType): String = when (type) {
    LogoType.BRAND -> stringResource(R.string.frame_editor_logo_type_brand)
    LogoType.APP -> stringResource(R.string.frame_editor_logo_type_app)
}

@Composable
internal fun alignmentLabel(alignment: ElementAlignment): String = when (alignment) {
    ElementAlignment.START -> stringResource(R.string.frame_editor_alignment_start)
    ElementAlignment.CENTER -> stringResource(R.string.frame_editor_alignment_center)
    ElementAlignment.END -> stringResource(R.string.frame_editor_alignment_end)
}

@Composable
internal fun fontWeightLabel(weight: FrameFontWeight): String = when (weight) {
    FrameFontWeight.NORMAL -> stringResource(R.string.frame_editor_font_weight_normal)
    FrameFontWeight.MEDIUM -> stringResource(R.string.frame_editor_font_weight_medium)
    FrameFontWeight.BOLD -> stringResource(R.string.frame_editor_font_weight_bold)
}

@Composable
internal fun dividerOrientationLabel(orientation: DividerOrientation): String = when (orientation) {
    DividerOrientation.HORIZONTAL -> stringResource(R.string.frame_editor_divider_orientation_horizontal)
    DividerOrientation.VERTICAL -> stringResource(R.string.frame_editor_divider_orientation_vertical)
}

@Composable
internal fun frameFontOptions(): List<Pair<String?, String>> = listOf(
    null to stringResource(R.string.default_text),
    "DS-DIGIB.TTF" to "DS-DIGIB.TTF",
    "SlacksideOne.ttf" to "SlacksideOne.ttf"
)

@Composable
internal fun fontFamilyLabel(fontFamily: String?): String {
    return frameFontOptions().firstOrNull { it.first == fontFamily }?.second
        ?: fontFamily?.substringAfterLast('/')
        ?: stringResource(R.string.default_text)
}

@Composable
internal fun logoSourceOptions(): List<Pair<String?, String>> = listOf(
    null to stringResource(R.string.default_text),
    "none" to stringResource(R.string.none),
    "photon" to "Photon Camera",
    "apple" to "Apple",
    "samsung" to "Samsung",
    "xiaomi" to "Xiaomi",
    "huawei" to "Huawei",
    "honor" to "Honor",
    "oppo" to "OPPO",
    "vivo" to "Vivo",
    "sony" to "Sony",
    "canon" to "Canon",
    "nikon" to "Nikon",
    "fujifilm" to "Fujifilm",
    "leica" to "Leica",
    "hasselblad" to "Hasselblad",
    "hasselblad_l" to "Hasselblad L",
    "dji" to "DJI",
    "panasonic" to "Panasonic",
    "olympus" to "Olympus",
    "pentax" to "Pentax",
    "ricoh" to "Ricoh",
    "xpan" to "XPAN",
)

@Composable
internal fun logoSourceLabel(source: String?): String {
    return logoSourceOptions().firstOrNull { it.first == source }?.second
        ?: source?.substringAfterLast('/')
        ?: stringResource(R.string.default_text)
}

@Composable
internal fun elementTypeLabel(element: FrameElementDraft): String = when (element) {
    is FrameElementDraft.Text -> stringResource(R.string.frame_editor_element_text)
    is FrameElementDraft.Logo -> stringResource(R.string.frame_editor_element_logo)
    is FrameElementDraft.Divider -> stringResource(R.string.frame_editor_element_divider)
    is FrameElementDraft.Spacer -> stringResource(R.string.frame_editor_element_spacer)
}

@Composable
internal fun elementSummary(element: FrameElementDraft): String {
    element.placement?.let { placement ->
        return stringResource(
            R.string.frame_editor_summary_free_layer,
            referenceLabel(placement.reference),
            placement.x * 100f,
            placement.y * 100f
        )
    }
    return when (element) {
        is FrameElementDraft.Text -> stringResource(
            R.string.frame_editor_summary_text,
            textTypeLabel(element.textType),
            alignmentLabel(element.alignment),
            element.line
        )
        is FrameElementDraft.Logo -> stringResource(
            R.string.frame_editor_summary_logo,
            logoTypeLabel(element.logoType),
            alignmentLabel(element.alignment),
            element.widthPx ?: element.legacyHeightPx
        )
        is FrameElementDraft.Divider -> stringResource(
            R.string.frame_editor_summary_divider,
            dividerOrientationLabel(element.orientation),
            alignmentLabel(element.alignment),
            element.lengthPx
        )
        is FrameElementDraft.Spacer -> stringResource(
            R.string.frame_editor_summary_spacer,
            element.line,
            element.widthPx
        )
    }
}
