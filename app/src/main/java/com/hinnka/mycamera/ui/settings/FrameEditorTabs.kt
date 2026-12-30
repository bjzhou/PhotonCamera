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
internal fun FrameBasicTab(
    draft: FrameEditorDraft,
    onDraftChange: (FrameEditorDraft) -> Unit,
    onPickImage: () -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SectionCard(title = stringResource(R.string.frame_editor_section_identity)) {
                TextFieldSection(
                    label = stringResource(R.string.name),
                    value = draft.name,
                    onValueChange = { onDraftChange(draft.copy(name = it)) }
                )
                DropdownSelectionField(
                    label = stringResource(R.string.frame_editor_layout_position),
                    currentLabel = framePositionLabel(draft.layout.position),
                    options = FramePosition.entries,
                    optionLabel = { framePositionLabel(it) },
                    onSelected = { position ->
                        onDraftChange(draft.copy(layout = draft.layout.copy(
                            position = position,
                            backgroundType = draft.layout.backgroundType.forPosition(position)
                        )))
                    }
                )
            }
        }

        item {
            SectionCard(title = stringResource(R.string.frame_editor_section_layout)) {
                NumberField(
                    label = stringResource(R.string.frame_editor_design_width),
                    value = draft.layout.designSize.width,
                    minimum = Float.MIN_VALUE,
                    onValueChange = {
                        onDraftChange(draft.copy(layout = draft.layout.copy(
                            designSize = draft.layout.designSize.copy(width = it)
                        )))
                    }
                )
                NumberField(
                    label = stringResource(R.string.frame_editor_design_height),
                    value = draft.layout.designSize.height,
                    minimum = Float.MIN_VALUE,
                    onValueChange = {
                        onDraftChange(draft.copy(layout = draft.layout.copy(
                            designSize = draft.layout.designSize.copy(height = it)
                        )))
                    }
                )
                Text(
                    text = stringResource(R.string.frame_editor_dimension_hint),
                    color = Color.White.copy(alpha = 0.65f),
                    fontSize = 12.sp
                )
                if (draft.layout.position != FramePosition.IMAGE) {
                    NumberField(
                        label = stringResource(R.string.frame_editor_layout_height),
                        value = draft.layout.heightPx,
                        onValueChange = {
                            onDraftChange(draft.copy(layout = draft.layout.copy(heightPx = it.coerceAtLeast(0f))))
                        }
                    )
                    NumberField(
                        label = stringResource(R.string.frame_editor_layout_padding),
                        value = draft.layout.paddingPx,
                        onValueChange = {
                            onDraftChange(draft.copy(layout = draft.layout.copy(paddingPx = it.coerceAtLeast(0f))))
                        }
                    )
                    if (draft.layout.position == FramePosition.OVERLAY) {
                        NumberField(
                            label = stringResource(R.string.frame_editor_layout_vertical_padding),
                            value = draft.layout.verticalPaddingPx,
                            onValueChange = {
                                onDraftChange(draft.copy(layout = draft.layout.copy(verticalPaddingPx = it)))
                            }
                        )
                    }
                    DropdownSelectionField(
                        label = stringResource(R.string.frame_editor_background_type),
                        currentLabel = frameBackgroundTypeLabel(draft.layout.backgroundType),
                        options = FrameBackgroundType.entries.filter { it.forPosition(draft.layout.position) == it },
                        optionLabel = { frameBackgroundTypeLabel(it) },
                        onSelected = { onDraftChange(draft.copy(layout = draft.layout.copy(backgroundType = it))) }
                    )
                    if (draft.layout.backgroundType == FrameBackgroundType.GAUSSIAN_BLUR) {
                        Text(
                            text = stringResource(R.string.frame_editor_background_blur_hint),
                            color = Color.White.copy(alpha = 0.65f),
                            fontSize = 12.sp
                        )
                        NumberField(
                            label = stringResource(R.string.frame_editor_background_blur_radius),
                            value = draft.layout.backgroundBlurRadiusPx,
                            onValueChange = {
                                onDraftChange(draft.copy(layout = draft.layout.copy(backgroundBlurRadiusPx = it)))
                            }
                        )
                    } else if (draft.layout.backgroundType == FrameBackgroundType.LIQUID_GLASS) {
                        Text(
                            text = stringResource(R.string.frame_editor_background_glass_hint),
                            color = Color.White.copy(alpha = 0.65f),
                            fontSize = 12.sp
                        )
                    } else {
                        ColorField(
                            label = stringResource(R.string.frame_editor_layout_background),
                            value = draft.layout.backgroundColor,
                            onValueChange = {
                                onDraftChange(draft.copy(layout = draft.layout.copy(backgroundColor = it)))
                            }
                        )
                        ColorField(
                            label = stringResource(R.string.frame_editor_layout_border_color),
                            value = draft.layout.borderColor,
                            onValueChange = {
                                onDraftChange(draft.copy(layout = draft.layout.copy(borderColor = it)))
                            }
                        )
                    }
                    NumberField(
                        label = stringResource(R.string.frame_editor_layout_line_spacing),
                        value = draft.layout.lineSpacingPx,
                        onValueChange = {
                            onDraftChange(draft.copy(layout = draft.layout.copy(lineSpacingPx = it.coerceAtLeast(0f))))
                        }
                    )
                    NumberField(
                        label = stringResource(R.string.frame_editor_element_spacing),
                        value = draft.layout.elementSpacingPx,
                        onValueChange = {
                            onDraftChange(draft.copy(layout = draft.layout.copy(elementSpacingPx = it)))
                        }
                    )
                    if (draft.layout.position == FramePosition.BORDER || draft.layout.position == FramePosition.BOTH) {
                        NumberField(
                            label = stringResource(R.string.frame_editor_layout_border_width),
                            value = draft.layout.borderWidthPx,
                            onValueChange = {
                                onDraftChange(draft.copy(layout = draft.layout.copy(borderWidthPx = it.coerceAtLeast(0f))))
                            }
                        )
                        if (draft.layout.position == FramePosition.BORDER) {
                            NumberField(
                                label = stringResource(R.string.frame_editor_layout_border_height),
                                value = draft.layout.borderHeightPx,
                                onValueChange = {
                                    onDraftChange(draft.copy(layout = draft.layout.copy(borderHeightPx = it)))
                                }
                            )
                        }
                        if (draft.layout.borderWidthPx > 0 ||
                            (draft.layout.position == FramePosition.BORDER && draft.layout.borderHeightPx > 0)
                        ) {
                            NumberField(
                                label = stringResource(R.string.frame_editor_photo_corner_radius),
                                value = draft.layout.photoCornerRadiusPx,
                                onValueChange = {
                                    onDraftChange(draft.copy(layout = draft.layout.copy(photoCornerRadiusPx = it.coerceAtLeast(0f))))
                                }
                            )
                            SwitchRow(
                                label = stringResource(R.string.frame_editor_photo_shadow),
                                checked = draft.layout.photoShadowEnabled,
                                onCheckedChange = {
                                    onDraftChange(
                                        draft.copy(
                                            layout = draft.layout.copy(
                                                photoShadowEnabled = it,
                                                photoShadowRadiusPx = if (it && draft.layout.photoShadowRadiusPx == 0f) {
                                                    108.0f
                                                } else {
                                                    draft.layout.photoShadowRadiusPx
                                                }
                                            )
                                        )
                                    )
                                }
                            )
                            if (draft.layout.photoShadowEnabled) {
                                NumberField(
                                    label = stringResource(R.string.frame_editor_photo_shadow_radius),
                                    value = draft.layout.photoShadowRadiusPx,
                                    onValueChange = {
                                        onDraftChange(draft.copy(layout = draft.layout.copy(photoShadowRadiusPx = it.coerceAtLeast(0f))))
                                    }
                                )
                                NumberField(
                                    label = stringResource(R.string.frame_editor_photo_shadow_offset_x),
                                    value = draft.layout.photoShadowOffsetXPx,
                                    allowNegative = true,
                                    onValueChange = {
                                        onDraftChange(draft.copy(layout = draft.layout.copy(photoShadowOffsetXPx = it)))
                                    }
                                )
                                NumberField(
                                    label = stringResource(R.string.frame_editor_photo_shadow_offset_y),
                                    value = draft.layout.photoShadowOffsetYPx,
                                    allowNegative = true,
                                    onValueChange = {
                                        onDraftChange(draft.copy(layout = draft.layout.copy(photoShadowOffsetYPx = it)))
                                    }
                                )
                                ColorField(
                                    label = stringResource(R.string.frame_editor_photo_shadow_color),
                                    value = draft.layout.photoShadowColor,
                                    onValueChange = {
                                        onDraftChange(draft.copy(layout = draft.layout.copy(photoShadowColor = it)))
                                    }
                                )
                            }
                        }
                    }
                } else {
                    Text(
                        text = stringResource(R.string.frame_editor_image_hint),
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 13.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onPickImage,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = AppIcons.PhotoLibrary,
                            contentDescription = null
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.frame_editor_pick_image))
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = when {
                            !draft.layout.imagePath.isNullOrBlank() -> {
                                val imagePath = draft.layout.imagePath.orEmpty()
                                stringResource(R.string.frame_editor_image_source_path, imagePath.substringAfterLast('/'))
                            }
                            !draft.layout.imageResName.isNullOrBlank() -> {
                                val imageResName = draft.layout.imageResName.orEmpty()
                                stringResource(R.string.frame_editor_image_source_builtin, imageResName)
                            }
                            else -> stringResource(R.string.frame_editor_image_source_missing)
                        },
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 13.sp
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FrameElementsTab(
    draft: FrameEditorDraft,
    onDraftChange: (FrameEditorDraft) -> Unit,
    showAddMenu: Boolean,
    onShowAddMenuChange: (Boolean) -> Unit,
    onImportFont: (String) -> Unit,
    onImportLogo: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (draft.layout.position == FramePosition.IMAGE) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(16.dp)
        ) {
            SectionCard(title = stringResource(R.string.frame_editor_elements_disabled_title)) {
                Text(
                    text = stringResource(R.string.frame_editor_elements_disabled_message),
                    color = Color.White.copy(alpha = 0.7f)
                )
            }
        }
        return
    }

    val lazyListState = rememberLazyListState()
    var editingElementId by remember(draft.sourceFrameId, draft.editableFrameId) {
        mutableStateOf<String?>(null)
    }
    var editingTop by remember { mutableStateOf(false) }

    val currentElements = if (editingTop) {
        draft.elementsTop ?: draft.elements
    } else {
        draft.elements
    }

    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        val fromId = from.key as? String ?: return@rememberReorderableLazyListState
        val toId = to.key as? String ?: return@rememberReorderableLazyListState
        val fromIndex = currentElements.indexOfFirst { it.draftId == fromId }
        val toIndex = currentElements.indexOfFirst { it.draftId == toId }
        if (fromIndex == -1 || toIndex == -1) return@rememberReorderableLazyListState

        val updated = currentElements.toMutableList().apply {
            add(toIndex, removeAt(fromIndex))
        }
        if (editingTop) {
            onDraftChange(draft.copy(elementsTop = updated))
        } else {
            onDraftChange(draft.copy(elements = updated))
        }
    }

    val selectedElement = currentElements.firstOrNull { it.draftId == draft.effectiveSelectedElementId }
    val editingElement = currentElements.firstOrNull { it.draftId == editingElementId }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        state = lazyListState,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (draft.layout.position == FramePosition.BOTH) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val bottomSelected = !editingTop
                    Surface(
                        onClick = { editingTop = false },
                        color = if (bottomSelected) AccentColor.copy(alpha = 0.15f) else Color.White.copy(alpha = 0.05f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .border(
                                width = 1.dp,
                                color = if (bottomSelected) AccentColor else Color.Transparent,
                                shape = RoundedCornerShape(12.dp)
                            )
                    ) {
                        Text(
                            text = stringResource(R.string.frame_editor_position_bottom),
                            color = if (bottomSelected) AccentColor else Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(vertical = 12.dp, horizontal = 16.dp)
                        )
                    }

                    Surface(
                        onClick = {
                            if (draft.elementsTop == null) {
                                onDraftChange(draft.copy(elementsTop = draft.elements.map { duplicateElement(it) }))
                            }
                            editingTop = true
                        },
                        color = if (editingTop) AccentColor.copy(alpha = 0.15f) else Color.White.copy(alpha = 0.05f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .border(
                                width = 1.dp,
                                color = if (editingTop) AccentColor else Color.Transparent,
                                shape = RoundedCornerShape(12.dp)
                            )
                    ) {
                        Text(
                            text = stringResource(R.string.frame_editor_position_top),
                            color = if (editingTop) AccentColor else Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(vertical = 12.dp, horizontal = 16.dp)
                        )
                    }
                }
            }
        }

        item {
            SectionCard(title = stringResource(R.string.frame_editor_section_elements)) {
                Text(
                    text = stringResource(R.string.frame_editor_layer_order_hint),
                    color = Color.White.copy(alpha = 0.65f),
                    fontSize = 12.sp
                )
                Box {
                    OutlinedButton(
                        onClick = { onShowAddMenuChange(true) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(imageVector = Icons.Default.Add, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.frame_editor_add_element))
                    }
                    DropdownMenu(
                        expanded = showAddMenu,
                        onDismissRequest = { onShowAddMenuChange(false) }
                    ) {
                        FrameElementType.entries.forEach { type ->
                            DropdownMenuItem(
                                text = { Text(frameElementTypeLabel(type)) },
                                onClick = {
                                    val newElement = createDraftElement(type)
                                    val updated = currentElements + newElement
                                    if (editingTop) {
                                        onDraftChange(
                                            draft.copy(
                                                elementsTop = updated,
                                                selectedElementId = newElement.draftId
                                            )
                                        )
                                    } else {
                                        onDraftChange(
                                            draft.copy(
                                                elements = updated,
                                                selectedElementId = newElement.draftId
                                            )
                                        )
                                    }
                                    editingElementId = newElement.draftId
                                    onShowAddMenuChange(false)
                                }
                            )
                        }
                    }
                }
            }
        }

        items(currentElements, key = { it.draftId }) { element ->
            ReorderableItem(reorderableState, key = element.draftId) { isDragging ->
                ElementListItem(
                    element = element,
                    selected = element.draftId == draft.effectiveSelectedElementId,
                    dragging = isDragging,
                    onSelect = {
                        onDraftChange(draft.withSelectedElement(element.draftId))
                    },
                    onEdit = {
                        onDraftChange(draft.withSelectedElement(element.draftId))
                        editingElementId = element.draftId
                    },
                    onDuplicate = {
                        val duplicated = duplicateElement(element)
                        val updated = currentElements + duplicated
                        if (editingTop) {
                            onDraftChange(
                                draft.copy(
                                    elementsTop = updated,
                                    selectedElementId = duplicated.draftId
                                )
                            )
                        } else {
                            onDraftChange(
                                draft.copy(
                                    elements = updated,
                                    selectedElementId = duplicated.draftId
                                )
                            )
                        }
                        editingElementId = duplicated.draftId
                    },
                    onDelete = {
                        val updated = currentElements.filterNot { it.draftId == element.draftId }
                        if (editingElementId == element.draftId) {
                            editingElementId = null
                        }
                        if (editingTop) {
                            onDraftChange(
                                draft.copy(
                                    elementsTop = updated,
                                    selectedElementId = updated.firstOrNull()?.draftId
                                )
                            )
                        } else {
                            onDraftChange(
                                draft.copy(
                                    elements = updated,
                                    selectedElementId = updated.firstOrNull()?.draftId
                                )
                            )
                        }
                    },
                    dragModifier = Modifier.draggableHandle()
                )
            }
        }

    }

    LaunchedEffect(editingElementId, draft.elements, draft.elementsTop) {
        val allElements = draft.elements + (draft.elementsTop ?: emptyList())
        if (editingElementId != null && allElements.none { it.draftId == editingElementId }) {
            editingElementId = null
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    if (editingElement != null) {
        AppModalBottomSheet(
            onDismissRequest = { editingElementId = null },
            contentColor = Color.White,
            sheetState = sheetState
        ) {
            Box(modifier = Modifier.height(400.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .padding(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = elementTypeLabel(editingElement),
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = elementSummary(editingElement),
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 12.sp
                    )
                    ElementEditor(
                        element = editingElement,
                        onElementChange = { updated ->
                            onDraftChange(updateElement(draft, updated))
                        },
                        onImportFont = onImportFont,
                        onImportLogo = onImportLogo
                    )
                }
            }
        }
    }
}

@Composable
internal fun FrameRulesTab(modifier: Modifier = Modifier) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SectionCard(title = stringResource(R.string.frame_editor_rules_title_render)) {
                RuleLine(stringResource(R.string.frame_editor_rule_line_global))
                RuleLine(stringResource(R.string.frame_editor_rule_free_layers))
                RuleLine(stringResource(R.string.frame_editor_rule_vertical_divider))
                RuleLine(stringResource(R.string.frame_editor_rule_image_mode))
            }
        }
        item {
            SectionCard(title = stringResource(R.string.frame_editor_rules_title_fonts)) {
                RuleLine(stringResource(R.string.frame_editor_rule_font_default))
                RuleLine(stringResource(R.string.frame_editor_rule_font_dsdigib))
                RuleLine(stringResource(R.string.frame_editor_rule_font_slackside))
            }
        }
    }
}

@Composable
private fun ElementListItem(
    element: FrameElementDraft,
    selected: Boolean,
    dragging: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    dragModifier: Modifier,
) {
    val borderColor = if (selected) AccentColor else Color.White.copy(alpha = 0.15f)
    val background = when {
        dragging -> Color.White.copy(alpha = 0.12f)
        selected -> Color.White.copy(alpha = 0.08f)
        else -> Color.White.copy(alpha = 0.04f)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(background)
            .border(1.dp, borderColor, RoundedCornerShape(16.dp))
            .clickable(onClick = onSelect)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = AppIcons.DragHandle,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.5f),
            modifier = dragModifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = elementTypeLabel(element),
                color = Color.White,
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = elementSummary(element),
                color = Color.White.copy(alpha = 0.65f),
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(
            onClick = onEdit,
            modifier = Modifier.size(32.dp)
        ) {
            Icon(
                Icons.Default.Edit,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.size(16.dp)
            )
        }
        IconButton(
            onClick = onDuplicate,
            modifier = Modifier.size(32.dp)
        ) {
            Icon(
                AppIcons.ContentCopy,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.size(16.dp)
            )
        }
        IconButton(
            onClick = onDelete,
            modifier = Modifier.size(32.dp)
        ) {
            Icon(
                Icons.Default.Delete,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun ElementEditor(
    element: FrameElementDraft,
    onElementChange: (FrameElementDraft) -> Unit,
    onImportFont: (String) -> Unit,
    onImportLogo: (String) -> Unit
) {
    if (element !is FrameElementDraft.Spacer) {
        PlacementEditor(
            placement = element.placement,
            isText = element is FrameElementDraft.Text,
            onPlacementChange = { placement ->
                onElementChange(when (element) {
                    is FrameElementDraft.Text -> element.copy(placement = placement)
                    is FrameElementDraft.Logo -> element.copy(placement = placement)
                    is FrameElementDraft.Divider -> element.copy(placement = placement)
                    is FrameElementDraft.Spacer -> element
                })
            }
        )
    }
    when (element) {
        is FrameElementDraft.Text -> {
            val isCustomText = element.textType == TextType.CUSTOM
            val supportsDateTimeFormat = when (element.textType) {
                TextType.DATE, TextType.TIME, TextType.DATETIME -> true
                else -> false
            }
            val isLocationText = element.textType == TextType.LOCATION
            DropdownSelectionField(
                label = stringResource(R.string.frame_editor_text_type),
                currentLabel = textTypeLabel(element.textType),
                options = TextType.entries,
                optionLabel = { textTypeLabel(it) },
                onSelected = { newType ->
                    val shouldResetFormat = textFormatCategory(element.textType) != textFormatCategory(newType)
                    onElementChange(
                        element.copy(
                            textType = newType,
                            format = if (shouldResetFormat) null else element.format
                        )
                    )
                }
            )
            DropdownSelectionField(
                label = stringResource(R.string.frame_editor_alignment),
                currentLabel = alignmentLabel(element.alignment),
                options = ElementAlignment.entries,
                optionLabel = { alignmentLabel(it) },
                onSelected = { onElementChange(element.copy(alignment = it)) }
            )
            if (element.placement == null) {
                IntField(
                    label = stringResource(R.string.frame_editor_line),
                    value = element.line,
                    allowNegative = true,
                    onValueChange = { onElementChange(element.copy(line = it)) }
                )
            }
            NumberField(
                label = stringResource(R.string.frame_editor_text_size),
                value = element.fontSizePx,
                onValueChange = { onElementChange(element.copy(fontSizePx = it.coerceAtLeast(0f))) }
            )
            ColorField(
                label = stringResource(R.string.frame_editor_text_color),
                value = element.color,
                onValueChange = { onElementChange(element.copy(color = it)) }
            )
            TextStyleEditor(
                style = element.style,
                onStyleChange = { onElementChange(element.copy(style = it)) }
            )
            DropdownSelectionField(
                label = stringResource(R.string.frame_editor_font_weight),
                currentLabel = fontWeightLabel(element.fontWeight),
                options = FrameFontWeight.entries,
                optionLabel = { fontWeightLabel(it) },
                onSelected = { onElementChange(element.copy(fontWeight = it)) }
            )
            DropdownSelectionField(
                label = stringResource(R.string.frame_editor_font_family),
                currentLabel = fontFamilyLabel(element.fontFamily),
                options = frameFontOptions(),
                optionLabel = { it.second },
                onSelected = { onElementChange(element.copy(fontFamily = it.first)) }
            )
            OutlinedButton(
                onClick = { onImportFont(element.draftId) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(imageVector = Icons.Default.Add, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.custom_import))
            }
            val customFontPath = element.fontFamily?.takeIf { it.startsWith("/") }
            if (customFontPath != null) {
                Text(
                    text = customFontPath.substringAfterLast('/'),
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 12.sp
                )
                TextButton(
                    onClick = { onElementChange(element.copy(fontFamily = null)) }
                ) {
                    Text(stringResource(R.string.default_text))
                }
            }
            if (isCustomText) {
                val language = LocalConfiguration.current.locales[0].language
                TextFieldSection(
                    label = stringResource(R.string.frame_editor_text_custom_value),
                    value = element.overrideText ?: element.textMap[language]
                        ?: element.textMap["en"] ?: element.format.orEmpty(),
                    singleLine = false,
                    onValueChange = { onElementChange(element.copy(overrideText = it)) }
                )
            } else {
                TextFieldSection(
                    label = stringResource(R.string.frame_editor_text_override),
                    value = element.overrideText.orEmpty(),
                    singleLine = false,
                    onValueChange = { onElementChange(element.copy(overrideText = it.ifBlank { null })) }
                )
            }
            if (supportsDateTimeFormat) {
                TextFieldSection(
                    label = stringResource(R.string.frame_editor_text_format),
                    value = element.format.orEmpty(),
                    onValueChange = { onElementChange(element.copy(format = it.ifBlank { null })) }
                )
            }
            if (isLocationText) {
                LocationFormatEditor(
                    draftId = element.draftId,
                    rawFormat = element.format,
                    onFormatChange = { newFormat ->
                        onElementChange(element.copy(format = newFormat))
                    }
                )
            }
            TextFieldSection(
                label = stringResource(R.string.frame_editor_text_prefix),
                value = element.prefix.orEmpty(),
                onValueChange = { onElementChange(element.copy(prefix = it.ifBlank { null })) }
            )
            TextFieldSection(
                label = stringResource(R.string.frame_editor_text_suffix),
                value = element.suffix.orEmpty(),
                onValueChange = { onElementChange(element.copy(suffix = it.ifBlank { null })) }
            )
        }

        is FrameElementDraft.Logo -> {
            DropdownSelectionField(
                label = stringResource(R.string.frame_editor_logo_type),
                currentLabel = logoTypeLabel(element.logoType),
                options = LogoType.entries,
                optionLabel = { logoTypeLabel(it) },
                onSelected = { onElementChange(element.copy(logoType = it)) }
            )
            DropdownSelectionField(
                label = stringResource(R.string.frame_editor_logo_source),
                currentLabel = logoSourceLabel(element.overrideSource),
                options = logoSourceOptions(),
                optionLabel = { it.second },
                onSelected = { onElementChange(element.copy(overrideSource = it.first)) }
            )
            OutlinedButton(
                onClick = { onImportLogo(element.draftId) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(imageVector = AppIcons.Image, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.custom_import))
            }
            if (element.placement == null) {
                DropdownSelectionField(
                    label = stringResource(R.string.frame_editor_alignment),
                    currentLabel = alignmentLabel(element.alignment),
                    options = ElementAlignment.entries,
                    optionLabel = { alignmentLabel(it) },
                    onSelected = { onElementChange(element.copy(alignment = it)) }
                )
            }
            val customLogoSource = element.overrideSource?.takeIf {
                it.startsWith("/") || it.startsWith("content://")
            }
            if (customLogoSource != null) {
                Text(
                    text = customLogoSource.substringAfterLast('/'),
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 12.sp
                )
                TextButton(
                    onClick = { onElementChange(element.copy(overrideSource = null)) }
                ) {
                    Text(stringResource(R.string.default_text))
                }
            }
            if (element.placement == null) {
                IntField(
                    label = stringResource(R.string.frame_editor_line),
                    value = element.line,
                    allowNegative = true,
                    onValueChange = { onElementChange(element.copy(line = it)) }
                )
            }
            NumberField(
                label = stringResource(
                    if (element.widthPx == null) R.string.frame_editor_logo_legacy_height
                    else R.string.frame_editor_logo_size
                ),
                value = element.widthPx ?: element.legacyHeightPx,
                onValueChange = { onElementChange(element.copy(widthPx = it.coerceAtLeast(0f))) }
            )
            if (element.placement == null) {
                NumberField(
                    label = stringResource(R.string.frame_editor_margin),
                    value = element.marginPx,
                    onValueChange = { onElementChange(element.copy(marginPx = it.coerceAtLeast(0f))) }
                )
            }
            SwitchRow(
                label = stringResource(R.string.frame_editor_logo_light),
                checked = element.light,
                onCheckedChange = { onElementChange(element.copy(light = it)) }
            )
        }

        is FrameElementDraft.Divider -> {
            DropdownSelectionField(
                label = stringResource(R.string.frame_editor_divider_orientation),
                currentLabel = dividerOrientationLabel(element.orientation),
                options = DividerOrientation.entries,
                optionLabel = { dividerOrientationLabel(it) },
                onSelected = { onElementChange(element.copy(orientation = it)) }
            )
            if (element.placement == null) {
                DropdownSelectionField(
                    label = stringResource(R.string.frame_editor_alignment),
                    currentLabel = alignmentLabel(element.alignment),
                    options = ElementAlignment.entries,
                    optionLabel = { alignmentLabel(it) },
                    onSelected = { onElementChange(element.copy(alignment = it)) }
                )
                IntField(
                    label = stringResource(R.string.frame_editor_line),
                    value = element.line,
                    allowNegative = true,
                    onValueChange = { onElementChange(element.copy(line = it)) }
                )
            }
            NumberField(
                label = stringResource(R.string.frame_editor_divider_length),
                value = element.lengthPx,
                onValueChange = { onElementChange(element.copy(lengthPx = it.coerceAtLeast(0f))) }
            )
            NumberField(
                label = stringResource(R.string.frame_editor_divider_thickness),
                value = element.thicknessPx,
                onValueChange = { onElementChange(element.copy(thicknessPx = it.coerceAtLeast(0f))) }
            )
            ColorField(
                label = stringResource(R.string.frame_editor_divider_color),
                value = element.color,
                onValueChange = { onElementChange(element.copy(color = it)) }
            )
            if (element.placement == null) {
                NumberField(
                    label = stringResource(R.string.frame_editor_margin),
                    value = element.marginPx,
                    onValueChange = { onElementChange(element.copy(marginPx = it.coerceAtLeast(0f))) }
                )
            }
        }

        is FrameElementDraft.Spacer -> {
            IntField(
                label = stringResource(R.string.frame_editor_line),
                value = element.line,
                allowNegative = true,
                onValueChange = { onElementChange(element.copy(line = it)) }
            )
            NumberField(
                label = stringResource(R.string.frame_editor_spacer_width),
                value = element.widthPx,
                onValueChange = { onElementChange(element.copy(widthPx = it.coerceAtLeast(0f))) }
            )
        }
    }
}

@Composable
private fun PlacementEditor(
    placement: FramePlacement?,
    isText: Boolean,
    onPlacementChange: (FramePlacement?) -> Unit
) {
    SwitchRow(
        label = stringResource(R.string.frame_editor_free_layer),
        checked = placement != null,
        onCheckedChange = { onPlacementChange(if (it) FramePlacement() else null) }
    )
    if (placement == null) return

    Text(
        text = stringResource(R.string.frame_editor_placement_hint),
        color = Color.White.copy(alpha = 0.65f),
        fontSize = 12.sp
    )
    DropdownSelectionField(
        label = stringResource(R.string.frame_editor_reference),
        currentLabel = referenceLabel(placement.reference),
        options = FrameReference.entries,
        optionLabel = { referenceLabel(it) },
        onSelected = { onPlacementChange(placement.copy(reference = it)) }
    )
    NumberField(
        label = stringResource(R.string.frame_editor_position_x),
        value = placement.x * 100f,
        minimum = 0f,
        maximum = 100f,
        onValueChange = { onPlacementChange(placement.copy(x = it / 100f)) }
    )
    NumberField(
        label = stringResource(R.string.frame_editor_position_y),
        value = placement.y * 100f,
        minimum = 0f,
        maximum = 100f,
        onValueChange = { onPlacementChange(placement.copy(y = it / 100f)) }
    )
    val horizontalAnchors = listOf(
        0f to stringResource(R.string.frame_editor_anchor_left),
        0.5f to stringResource(R.string.frame_editor_anchor_center),
        1f to stringResource(R.string.frame_editor_anchor_right)
    )
    val verticalAnchors = listOf(
        0f to stringResource(R.string.frame_editor_anchor_top),
        0.5f to stringResource(R.string.frame_editor_anchor_center),
        1f to stringResource(R.string.frame_editor_anchor_bottom)
    )
    DropdownSelectionField(
        label = stringResource(R.string.frame_editor_anchor_x),
        currentLabel = horizontalAnchors.firstOrNull { it.first == placement.anchorX }?.second
            ?: stringResource(R.string.frame_editor_anchor_custom, placement.anchorX * 100f),
        options = horizontalAnchors,
        optionLabel = { it.second },
        onSelected = { onPlacementChange(placement.copy(anchorX = it.first)) }
    )
    DropdownSelectionField(
        label = stringResource(R.string.frame_editor_anchor_y),
        currentLabel = verticalAnchors.firstOrNull { it.first == placement.anchorY }?.second
            ?: stringResource(R.string.frame_editor_anchor_custom, placement.anchorY * 100f),
        options = verticalAnchors,
        optionLabel = { it.second },
        onSelected = { onPlacementChange(placement.copy(anchorY = it.first)) }
    )
    if (isText) {
        NumberField(
            label = stringResource(R.string.frame_editor_text_box_width),
            value = placement.widthFraction * 100f,
            minimum = 1f,
            maximum = 100f,
            onValueChange = { onPlacementChange(placement.copy(widthFraction = it / 100f)) }
        )
    }
    NumberField(
        label = stringResource(R.string.frame_editor_rotation),
        value = placement.rotation,
        allowNegative = true,
        minimum = -180f,
        maximum = 180f,
        onValueChange = { onPlacementChange(placement.copy(rotation = it)) }
    )
    NumberField(
        label = stringResource(R.string.frame_editor_opacity),
        value = placement.opacity * 100f,
        minimum = 0f,
        maximum = 100f,
        onValueChange = { onPlacementChange(placement.copy(opacity = it / 100f)) }
    )
}

@Composable
private fun TextStyleEditor(
    style: FrameTextStyle,
    onStyleChange: (FrameTextStyle) -> Unit
) {
    SwitchRow(
        label = stringResource(R.string.frame_editor_text_italic),
        checked = style.italic,
        onCheckedChange = { onStyleChange(style.copy(italic = it)) }
    )
    NumberField(
        label = stringResource(R.string.frame_editor_text_letter_spacing),
        value = style.letterSpacingEm,
        allowNegative = true,
        minimum = -0.1f,
        maximum = 1f,
        onValueChange = { onStyleChange(style.copy(letterSpacingEm = it)) }
    )
    NumberField(
        label = stringResource(R.string.frame_editor_text_line_spacing),
        value = style.lineSpacingMultiplier,
        minimum = 0.5f,
        maximum = 3f,
        onValueChange = { onStyleChange(style.copy(lineSpacingMultiplier = it)) }
    )
    SwitchRow(
        label = stringResource(R.string.frame_editor_text_stroke),
        checked = style.strokeWidthPx > 0f,
        onCheckedChange = { onStyleChange(style.copy(strokeWidthPx = if (it) 1f else 0f)) }
    )
    if (style.strokeWidthPx > 0f) {
        NumberField(
            label = stringResource(R.string.frame_editor_text_stroke_width),
            value = style.strokeWidthPx,
            onValueChange = { onStyleChange(style.copy(strokeWidthPx = it)) }
        )
        ColorField(
            label = stringResource(R.string.frame_editor_text_stroke_color),
            value = style.strokeColor,
            onValueChange = { onStyleChange(style.copy(strokeColor = it)) }
        )
    }
    SwitchRow(
        label = stringResource(R.string.frame_editor_text_shadow),
        checked = style.shadowRadiusPx > 0f,
        onCheckedChange = { onStyleChange(style.copy(shadowRadiusPx = if (it) 3f else 0f)) }
    )
    if (style.shadowRadiusPx > 0f) {
        NumberField(
            label = stringResource(R.string.frame_editor_text_shadow_radius),
            value = style.shadowRadiusPx,
            onValueChange = { onStyleChange(style.copy(shadowRadiusPx = it)) }
        )
        NumberField(
            label = stringResource(R.string.frame_editor_text_shadow_x),
            value = style.shadowOffsetXPx,
            allowNegative = true,
            onValueChange = { onStyleChange(style.copy(shadowOffsetXPx = it)) }
        )
        NumberField(
            label = stringResource(R.string.frame_editor_text_shadow_y),
            value = style.shadowOffsetYPx,
            allowNegative = true,
            onValueChange = { onStyleChange(style.copy(shadowOffsetYPx = it)) }
        )
        ColorField(
            label = stringResource(R.string.frame_editor_text_shadow_color),
            value = style.shadowColor,
            onValueChange = { onStyleChange(style.copy(shadowColor = it)) }
        )
    }
    SwitchRow(
        label = stringResource(R.string.frame_editor_text_gradient),
        checked = style.gradientEndColor != null,
        onCheckedChange = {
            onStyleChange(style.copy(gradientEndColor = if (it) AndroidColor.WHITE else null))
        }
    )
    style.gradientEndColor?.let { color ->
        ColorField(
            label = stringResource(R.string.frame_editor_text_gradient_end),
            value = color,
            onValueChange = { onStyleChange(style.copy(gradientEndColor = it)) }
        )
        Text(
            text = stringResource(R.string.frame_editor_text_gradient_hint),
            color = Color.White.copy(alpha = 0.65f),
            fontSize = 12.sp
        )
    }
}

@Composable
internal fun referenceLabel(reference: FrameReference): String = when (reference) {
    FrameReference.PHOTO -> stringResource(R.string.frame_editor_reference_photo)
    FrameReference.CANVAS -> stringResource(R.string.frame_editor_reference_canvas)
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        color = Color.White.copy(alpha = 0.04f),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                )
                content()
            }
        )
    }
}

@Composable
private fun TextFieldSection(
    label: String,
    value: String,
    singleLine: Boolean = true,
    onValueChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = singleLine,
        minLines = if (singleLine) 1 else 3,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun NumberField(
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    allowNegative: Boolean = false,
    minimum: Float = if (allowNegative) -Float.MAX_VALUE else 0f,
    maximum: Float = Float.MAX_VALUE,
) {
    var text by remember { mutableStateOf(value.toString()) }
    fun parse(input: String): Float? = input.replace(',', '.').toFloatOrNull()
    LaunchedEffect(value) {
        // Keep intermediate decimal input ("1.", "1.00") while the model updates.
        if (parse(text) != value) text = value.toString()
    }
    val number = parse(text)
    OutlinedTextField(
        value = text,
        onValueChange = { input ->
            text = input
            parse(input)?.takeIf { it.isFinite() && it in minimum..maximum }?.let(onValueChange)
        },
        label = { Text(label) },
        isError = text.isNotEmpty() && (number == null || !number.isFinite() || number !in minimum..maximum),
        singleLine = true,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun IntField(
    label: String,
    value: Int,
    onValueChange: (Int) -> Unit,
    allowNegative: Boolean = false
) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            it.toIntOrNull()?.let { number ->
                if (allowNegative || number >= 0) {
                    onValueChange(number)
                }
            }
        },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth()
    )
}
