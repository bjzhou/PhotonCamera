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
