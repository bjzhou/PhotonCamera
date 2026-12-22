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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FrameEditorScreen(
    viewModel: CameraViewModel,
    frameId: String?,
    imageFrame: Boolean,
    onBack: () -> Unit,
    onSaved: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val backgroundColor = Color(0xFF121212)

    var initialDraft by remember(frameId, imageFrame) {
        mutableStateOf(viewModel.loadFrameEditorDraft(frameId, imageFrame))
    }
    var draft by remember(frameId, imageFrame) { mutableStateOf(initialDraft) }
    var selectedTab by rememberSaveable(frameId, imageFrame) { mutableIntStateOf(0) }
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var isRenderingPreview by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var showDiscardDialog by remember { mutableStateOf(false) }
    var validationMessage by remember { mutableStateOf<String?>(null) }
    var showAddElementMenu by remember { mutableStateOf(false) }
    var pendingFontElementId by remember { mutableStateOf<String?>(null) }
    var pendingLogoElementId by remember { mutableStateOf<String?>(null) }
    val imageImportFailedMessage = stringResource(R.string.import_failed, 1)

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val importedPath = withContext(Dispatchers.IO) {
                viewModel.importFrameEditorImage(uri, draft.editableFrameId)
            }
            if (importedPath != null) {
                val designSize = withContext(Dispatchers.IO) {
                    viewModel.readFrameEditorImageDesignSize(importedPath)
                }
                if (designSize == null) {
                    validationMessage = imageImportFailedMessage
                    return@launch
                }
                draft = draft.copy(
                    layout = draft.layout.copy(
                        imagePath = importedPath,
                        imageResName = null,
                        designSize = designSize
                    )
                )
            } else {
                validationMessage = imageImportFailedMessage
            }
        }
    }

    val fontPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        val targetId = pendingFontElementId ?: return@rememberLauncherForActivityResult
        pendingFontElementId = null
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val importedPath = withContext(Dispatchers.IO) {
                viewModel.getCustomImportManager().importFont(uri)
            }
            if (importedPath != null) {
                draft = updateTextElementById(draft, targetId) { it.copy(fontFamily = importedPath) }
            }
        }
    }

    val logoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        val targetId = pendingLogoElementId ?: return@rememberLauncherForActivityResult
        pendingLogoElementId = null
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val importedPath = withContext(Dispatchers.IO) {
                viewModel.getCustomImportManager().importLogo(uri)
            }
            if (importedPath != null) {
                draft = updateLogoElementById(draft, targetId) { it.copy(overrideSource = importedPath) }
                validationMessage = null
            } else {
                validationMessage = imageImportFailedMessage
            }
        }
    }

    LaunchedEffect(frameId, imageFrame) {
        val loaded = viewModel.loadFrameEditorDraft(frameId, imageFrame)
        val legacyProperties = frameId?.let { viewModel.getFrameCustomProperties(it) }.orEmpty()
        val hydratedDraft = loaded.applyLegacyCustomProperties(legacyProperties)
        initialDraft = hydratedDraft
        draft = hydratedDraft
    }

    val selectionColor = if (selectedTab == 1) AccentColor.toArgb() else null
    LaunchedEffect(draft, selectionColor) {
        isRenderingPreview = true
        delay(150)
        previewBitmap = try {
            viewModel.renderFrameEditorPreview(draft, selectionColor)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        isRenderingPreview = false
    }

    // Selection is editor state, not a change to the saved template.
    val hasChanges = draft.copy(selectedElementId = null) != initialDraft.copy(selectedElementId = null)
    val hasMissingLogoFile = if (draft.layout.position == FramePosition.IMAGE) false else {
        val visibleElements = draft.elements +
            (if (draft.layout.position == FramePosition.BOTH) draft.elementsTop.orEmpty() else emptyList())
        visibleElements.any { element ->
            element is FrameElementDraft.Logo &&
                element.overrideSource?.takeIf { it.startsWith("/") }
                    ?.let { !File(it).isFile } == true
        }
    }
    val canSave = draft.name.trim().isNotEmpty() &&
        (draft.layout.position != FramePosition.IMAGE ||
            !draft.layout.imagePath.isNullOrBlank() ||
            !draft.layout.imageResName.isNullOrBlank())
    val validationNameRequiredMessage = stringResource(R.string.frame_editor_validation_name_required)
    val saveFailedMessage = stringResource(R.string.frame_editor_save_failed)

    fun handleBack() {
        if (hasChanges) {
            showDiscardDialog = true
        } else {
            onBack()
        }
    }

    BackHandler(onBack = ::handleBack)

    ScaffoldWithBottomBar(
        modifier = modifier
            .fillMaxSize()
            .background(backgroundColor),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = when {
                            frameId == null && imageFrame -> stringResource(R.string.frame_editor_new_image_title)
                            frameId == null -> stringResource(R.string.frame_editor_new_title)
                            else -> stringResource(R.string.frame_editor_edit_title)
                        },
                        color = Color.White
                    )
                },
                navigationIcon = {
                    IconButton(onClick = ::handleBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                            tint = Color.White
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = backgroundColor
                )
            )
        },
        bottomBar = {
            Surface(
                color = backgroundColor,
                tonalElevation = 8.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    validationMessage?.let { message ->
                        Text(
                            text = message,
                            color = Color(0xFFFF8A80),
                            fontSize = 12.sp
                        )
                    }
                    if (hasMissingLogoFile) {
                        Text(
                            text = stringResource(R.string.frame_editor_logo_missing),
                            color = Color(0xFFFF8A80),
                            fontSize = 12.sp
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OutlinedButton(
                            onClick = ::handleBack,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.cancel))
                        }

                        Button(
                            onClick = {
                                val validationErrors = draft.validate()
                                if (!canSave || validationErrors.isNotEmpty()) {
                                    validationMessage = validationErrors.joinToString()
                                        .ifBlank { validationNameRequiredMessage }
                                    return@Button
                                }
                                validationMessage = null
                                isSaving = true
                                scope.launch {
                                    val savedId = withContext(Dispatchers.IO) {
                                        viewModel.saveFrameEditorDraft(draft)
                                    }
                                    isSaving = false
                                    if (savedId != null) {
                                        if (draft.editableFrameId == savedId) {
                                            viewModel.saveFrameCustomProperties(savedId, emptyMap())
                                        }
                                        onSaved(savedId)
                                    } else {
                                        validationMessage = saveFailedMessage
                                    }
                                }
                            },
                            enabled = !isSaving && !hasMissingLogoFile,
                            colors = ButtonDefaults.buttonColors(containerColor = AccentColor),
                            modifier = Modifier.weight(1f)
                        ) {
                            if (isSaving) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = OnAccentColor
                                )
                            } else {
                                Text(
                                    text = if (draft.isBuiltInSource) {
                                        stringResource(R.string.frame_editor_save_as_copy)
                                    } else {
                                        stringResource(R.string.save)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(backgroundColor)
                .padding(innerPadding)
        ) {
            PreviewCard(
                previewBitmap = previewBitmap,
                isRendering = isRenderingPreview,
                modifier = Modifier.padding(horizontal = 16.dp)
            )

            ScrollableTabRow(
                selectedTabIndex = selectedTab,
                containerColor = Color.Transparent,
                contentColor = Color.White,
                edgePadding = 16.dp,
                divider = {},
                indicator = { positions ->
                    if (selectedTab < positions.size) {
                        TabRowDefaults.SecondaryIndicator(
                            modifier = Modifier.tabIndicatorOffset(positions[selectedTab]),
                            color = AccentColor
                        )
                    }
                }
            ) {
                listOf(
                    stringResource(R.string.frame_editor_tab_basic),
                    stringResource(R.string.frame_editor_tab_elements),
                    stringResource(R.string.frame_editor_tab_rules)
                ).forEachIndexed { index, title ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        text = { Text(title) }
                    )
                }
            }

            when (selectedTab) {
                0 -> FrameBasicTab(
                    draft = draft,
                    onDraftChange = { draft = it },
                    onPickImage = { imagePicker.launch("*/*") },
                    modifier = Modifier.weight(1f)
                )

                1 -> FrameElementsTab(
                    draft = draft,
                    onDraftChange = { draft = it },
                    showAddMenu = showAddElementMenu,
                    onShowAddMenuChange = { showAddElementMenu = it },
                    onImportFont = { draftId ->
                        pendingFontElementId = draftId
                        fontPicker.launch("*/*")
                    },
                    onImportLogo = { draftId ->
                        pendingLogoElementId = draftId
                        logoPicker.launch("image/*")
                    },
                    modifier = Modifier.weight(1f)
                )

                else -> FrameRulesTab(modifier = Modifier.weight(1f))
            }
        }
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text(stringResource(R.string.frame_editor_discard_title)) },
            text = { Text(stringResource(R.string.frame_editor_discard_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDiscardDialog = false
                        onBack()
                    }
                ) {
                    Text(stringResource(R.string.discard))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@Composable
private fun ScaffoldWithBottomBar(
    modifier: Modifier = Modifier,
    topBar: @Composable () -> Unit,
    bottomBar: @Composable () -> Unit,
    content: @Composable (PaddingValues) -> Unit
) {
    androidx.compose.material3.Scaffold(
        modifier = modifier,
        topBar = topBar,
        bottomBar = bottomBar,
        containerColor = Color(0xFF121212),
        content = content
    )
}

@Composable
private fun PreviewCard(
    previewBitmap: Bitmap?,
    isRendering: Boolean,
    modifier: Modifier = Modifier
) {
    Surface(
        color = Color.White.copy(alpha = 0.04f),
        shape = RoundedCornerShape(24.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .background(Color.White.copy(alpha = 0.06f)),
                contentAlignment = Alignment.Center
            ) {
                when {
                    isRendering -> CircularProgressIndicator(color = AccentColor)
                    previewBitmap != null -> androidx.compose.foundation.Image(
                        bitmap = previewBitmap.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )

                    else -> Text(
                        text = stringResource(R.string.frame_editor_preview_unavailable),
                        color = Color.White.copy(alpha = 0.6f)
                    )
                }
            }

        }
    }
}

@Composable
private fun FrameBasicTab(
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
private fun FrameElementsTab(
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
private fun FrameRulesTab(modifier: Modifier = Modifier) {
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
private fun referenceLabel(reference: FrameReference): String = when (reference) {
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

@Composable
private fun ColorField(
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
private fun SwitchRow(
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
private fun <T> DropdownSelectionField(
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
private fun RuleLine(text: String) {
    Text(
        text = text,
        color = Color.White.copy(alpha = 0.72f),
        fontSize = 13.sp
    )
}

private enum class FrameElementType {
    TEXT,
    LOGO,
    DIVIDER,
    SPACER
}

private fun createDraftElement(type: FrameElementType): FrameElementDraft {
    return when (type) {
        FrameElementType.TEXT -> FrameElementDraft.Text()
        FrameElementType.LOGO -> FrameElementDraft.Logo()
        FrameElementType.DIVIDER -> FrameElementDraft.Divider()
        FrameElementType.SPACER -> FrameElementDraft.Spacer()
    }
}

private fun duplicateElement(element: FrameElementDraft): FrameElementDraft {
    return when (element) {
        is FrameElementDraft.Text -> element.copy(draftId = java.util.UUID.randomUUID().toString())
        is FrameElementDraft.Logo -> element.copy(draftId = java.util.UUID.randomUUID().toString())
        is FrameElementDraft.Divider -> element.copy(draftId = java.util.UUID.randomUUID().toString())
        is FrameElementDraft.Spacer -> element.copy(draftId = java.util.UUID.randomUUID().toString())
    }
}

private fun updateElement(draft: FrameEditorDraft, updated: FrameElementDraft): FrameEditorDraft {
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

private fun updateTextElementById(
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

private fun updateLogoElementById(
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

private fun FrameEditorDraft.applyLegacyCustomProperties(properties: Map<String, String>): FrameEditorDraft {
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
private fun frameElementTypeLabel(type: FrameElementType): String = when (type) {
    FrameElementType.TEXT -> stringResource(R.string.frame_editor_element_text)
    FrameElementType.LOGO -> stringResource(R.string.frame_editor_element_logo)
    FrameElementType.DIVIDER -> stringResource(R.string.frame_editor_element_divider)
    FrameElementType.SPACER -> stringResource(R.string.frame_editor_element_spacer)
}

@Composable
private fun frameBackgroundTypeLabel(type: FrameBackgroundType): String = when (type) {
    FrameBackgroundType.COLOR -> stringResource(R.string.frame_editor_background_color)
    FrameBackgroundType.GAUSSIAN_BLUR -> stringResource(R.string.frame_editor_background_blur)
    FrameBackgroundType.LIQUID_GLASS -> stringResource(R.string.frame_editor_background_glass)
}

@Composable
private fun framePositionLabel(position: FramePosition): String = when (position) {
    FramePosition.TOP -> stringResource(R.string.frame_editor_position_top)
    FramePosition.BOTTOM -> stringResource(R.string.frame_editor_position_bottom)
    FramePosition.BOTH -> stringResource(R.string.frame_editor_position_both)
    FramePosition.OVERLAY -> stringResource(R.string.frame_editor_position_overlay)
    FramePosition.BORDER -> stringResource(R.string.frame_editor_position_border)
    FramePosition.IMAGE -> stringResource(R.string.frame_editor_position_image)
}

@Composable
private fun LocationFormatEditor(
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

private fun textFormatCategory(type: TextType): Int = when (type) {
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
private fun textTypeLabel(type: TextType): String = when (type) {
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
private fun logoTypeLabel(type: LogoType): String = when (type) {
    LogoType.BRAND -> stringResource(R.string.frame_editor_logo_type_brand)
    LogoType.APP -> stringResource(R.string.frame_editor_logo_type_app)
}

@Composable
private fun alignmentLabel(alignment: ElementAlignment): String = when (alignment) {
    ElementAlignment.START -> stringResource(R.string.frame_editor_alignment_start)
    ElementAlignment.CENTER -> stringResource(R.string.frame_editor_alignment_center)
    ElementAlignment.END -> stringResource(R.string.frame_editor_alignment_end)
}

@Composable
private fun fontWeightLabel(weight: FrameFontWeight): String = when (weight) {
    FrameFontWeight.NORMAL -> stringResource(R.string.frame_editor_font_weight_normal)
    FrameFontWeight.MEDIUM -> stringResource(R.string.frame_editor_font_weight_medium)
    FrameFontWeight.BOLD -> stringResource(R.string.frame_editor_font_weight_bold)
}

@Composable
private fun dividerOrientationLabel(orientation: DividerOrientation): String = when (orientation) {
    DividerOrientation.HORIZONTAL -> stringResource(R.string.frame_editor_divider_orientation_horizontal)
    DividerOrientation.VERTICAL -> stringResource(R.string.frame_editor_divider_orientation_vertical)
}

@Composable
private fun frameFontOptions(): List<Pair<String?, String>> = listOf(
    null to stringResource(R.string.default_text),
    "DS-DIGIB.TTF" to "DS-DIGIB.TTF",
    "SlacksideOne.ttf" to "SlacksideOne.ttf"
)

@Composable
private fun fontFamilyLabel(fontFamily: String?): String {
    return frameFontOptions().firstOrNull { it.first == fontFamily }?.second
        ?: fontFamily?.substringAfterLast('/')
        ?: stringResource(R.string.default_text)
}

@Composable
private fun logoSourceOptions(): List<Pair<String?, String>> = listOf(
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
private fun logoSourceLabel(source: String?): String {
    return logoSourceOptions().firstOrNull { it.first == source }?.second
        ?: source?.substringAfterLast('/')
        ?: stringResource(R.string.default_text)
}

@Composable
private fun elementTypeLabel(element: FrameElementDraft): String = when (element) {
    is FrameElementDraft.Text -> stringResource(R.string.frame_editor_element_text)
    is FrameElementDraft.Logo -> stringResource(R.string.frame_editor_element_logo)
    is FrameElementDraft.Divider -> stringResource(R.string.frame_editor_element_divider)
    is FrameElementDraft.Spacer -> stringResource(R.string.frame_editor_element_spacer)
}

@Composable
private fun elementSummary(element: FrameElementDraft): String {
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
