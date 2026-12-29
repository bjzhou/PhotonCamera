package com.hinnka.mycamera.ui.camera.m3

import android.graphics.Bitmap
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.frame.FrameInfo
import com.hinnka.mycamera.lut.LutInfo
import com.hinnka.mycamera.lut.PresetThumbnailInput
import com.hinnka.mycamera.lut.builtInLutCategories
import com.hinnka.mycamera.lut.inLutCategory
import com.hinnka.mycamera.lut.orderedLutCategoryTitles
import com.hinnka.mycamera.model.CameraPreset
import com.hinnka.mycamera.model.LutSelectorMode
import com.hinnka.mycamera.ui.components.FrameSelector
import com.hinnka.mycamera.ui.components.LookOptionList
import com.hinnka.mycamera.ui.components.LutItem
import com.hinnka.mycamera.ui.components.PresetsPanel
import com.hinnka.mycamera.ui.components.lookOptionGridHeight
import com.hinnka.mycamera.ui.components.lookThumbnailFooterHeight
import com.hinnka.mycamera.ui.components.lutCategoryTitle
import com.hinnka.mycamera.ui.components.presetDisplayName
import com.hinnka.mycamera.ui.icons.AppIcons
import com.hinnka.mycamera.ui.theme.M3CameraShapeTokens
import com.hinnka.mycamera.ui.theme.M3Motion

private const val M3NoLutId = "none"

/**
 * Material 3 Look / Filter / Preset / Frame Browser Panel.
 * Uses an M3 tonal surface container (`surfaceContainerLow` with `28.dp` top corners),
 * M3 `SingleChoiceSegmentedButtonRow` for mode switching, M3 `FilterChip` category strip,
 * M3 `FilledTonalIconButton` action bar, and reuses the shared LUT/Preset/Frame thumbnail pipeline.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun M3LookPanel(
    availableLuts: List<LutInfo>,
    currentLutId: String?,
    thumbnail: Bitmap?,
    presetThumbnailInput: PresetThumbnailInput?,
    onLutSelected: (String?) -> Unit,
    allPresets: List<CameraPreset>,
    presetModeEnabled: Boolean,
    activePresetId: String?,
    presetLookActive: Boolean,
    selectedMode: LutSelectorMode,
    onModeSelected: (LutSelectorMode) -> Unit,
    availableFrames: List<FrameInfo>,
    currentFrameId: String?,
    onFrameSelected: ((String?) -> Unit)?,
    onFrameManagementClick: (() -> Unit)?,
    onPresetSelected: (CameraPreset?) -> Unit,
    onPresetLongClick: ((CameraPreset) -> Unit)? = null,
    onCreatePresetClick: () -> Unit,
    onEditPreset: ((String) -> Unit)?,
    onPresetManagementClick: () -> Unit,
    onEditClick: (() -> Unit)?,
    onManageClick: ((String) -> Unit)?,
    categoryOrder: List<String>,
    headerContent: (@Composable () -> Unit)? = null,
    showExpandedOptions: Boolean = true,
    scrollCaption: Boolean = true,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val favoriteText = stringResource(R.string.favorite)
    val uncategorizedText = stringResource(R.string.uncategorized)
    val styleText = stringResource(R.string.filter)
    val frameText = stringResource(R.string.frame)
    val presetText = stringResource(R.string.preset_title)
    val noneText = stringResource(R.string.none)

    val categorizedLuts = remember(availableLuts) {
        availableLuts.filterNot { it.id == M3NoLutId }
    }
    val categoryTabs = remember(categorizedLuts, categoryOrder, favoriteText, uncategorizedText) {
        orderedLutCategoryTitles(categorizedLuts, categoryOrder, uncategorizedText, favoriteText)
    }

    val activeLutId = currentLutId
    val editActiveLut = onEditClick.takeIf { !presetLookActive && activeLutId != null }
    val supportsFrames = onFrameSelected != null
    val supportsPresets = presetModeEnabled
    val actualMode = when (selectedMode) {
        LutSelectorMode.Style -> LutSelectorMode.Style
        LutSelectorMode.Frame -> if (supportsFrames) LutSelectorMode.Frame else LutSelectorMode.Style
        LutSelectorMode.Presets -> if (supportsPresets) LutSelectorMode.Presets else LutSelectorMode.Style
    }

    var lastLutManageClickTime by remember { mutableLongStateOf(0L) }
    val manageLut: ((String) -> Unit)? = onManageClick?.let { manage ->
        { lutId ->
            val now = System.currentTimeMillis()
            if (now - lastLutManageClickTime > 1000) {
                lastLutManageClickTime = now
                manage(lutId)
            }
        }
    }

    val selectedLut = remember(categorizedLuts, activeLutId) { categorizedLuts.find { it.id == activeLutId } }
    var browsedCategory by remember(actualMode == LutSelectorMode.Style) {
        mutableStateOf<String?>(null)
    }
    val selectedCategory = browsedCategory?.takeIf { it in categoryTabs }
        ?: selectedLut?.let { if (it.isFavorite) favoriteText else it.category.ifEmpty { uncategorizedText } }
            ?.takeIf { it in categoryTabs }
        ?: builtInLutCategories.firstOrNull { it in categoryTabs }
        ?: categoryTabs.first()
    val lutOptions = remember(selectedCategory, categorizedLuts, favoriteText, uncategorizedText) {
        categorizedLuts.inLutCategory(selectedCategory, uncategorizedText, favoriteText)
    }
    LaunchedEffect(activeLutId, categorizedLuts) {
        if (selectedLut != null && selectedLut !in lutOptions) {
            browsedCategory = null
        }
    }

    fun applyLutSelection(lutId: String) {
        browsedCategory = selectedCategory
        onLutSelected(lutId)
    }

    val activePreset = allPresets.firstOrNull { it.id == activePresetId }
    val currentFrame = availableFrames.find { it.id == currentFrameId }
    val lutFooterHeight = lookThumbnailFooterHeight()

    val itemModes = remember(supportsFrames) {
        buildList {
            add(LutSelectorMode.Style)
            if (supportsFrames) add(LutSelectorMode.Frame)
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        headerContent?.invoke()

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(M3Motion.defaultSpatial()),
            shape = M3CameraShapeTokens.SheetTopShape,
            color = colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Header Row: Top-level Preset entry | Item-level LUT/Frame switcher + Action Buttons
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (supportsPresets || itemModes.size > 1) {
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (supportsPresets) {
                                    val presetSelected = actualMode == LutSelectorMode.Presets
                                    Surface(
                                        onClick = { onModeSelected(LutSelectorMode.Presets) },
                                        shape = CircleShape,
                                        color = if (presetSelected) {
                                            colorScheme.primaryContainer
                                        } else {
                                            colorScheme.surfaceContainerHigh
                                        },
                                        contentColor = if (presetSelected) {
                                            colorScheme.onPrimaryContainer
                                        } else {
                                            colorScheme.onSurfaceVariant
                                        },
                                        border = if (presetSelected) {
                                            null
                                        } else {
                                            BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.6f))
                                        },
                                        modifier = Modifier.height(32.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(
                                                imageVector = AppIcons.Bookmark,
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp),
                                            )
                                            Text(
                                                text = presetText,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = if (presetSelected) FontWeight.SemiBold else FontWeight.Medium,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }

                                    VerticalDivider(
                                        modifier = Modifier.height(16.dp),
                                        color = colorScheme.outlineVariant.copy(alpha = 0.5f),
                                    )
                                }

                                Surface(
                                    shape = CircleShape,
                                    color = colorScheme.surfaceContainerHigh,
                                    border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.6f)),
                                    modifier = Modifier.height(32.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(2.dp),
                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        itemModes.forEach { mode ->
                                            val modeSelected = actualMode == mode
                                            val label = when (mode) {
                                                LutSelectorMode.Style -> styleText
                                                LutSelectorMode.Frame -> frameText
                                                LutSelectorMode.Presets -> presetText
                                            }
                                            Surface(
                                                onClick = { onModeSelected(mode) },
                                                shape = CircleShape,
                                                color = if (modeSelected) {
                                                    colorScheme.secondaryContainer
                                                } else {
                                                    androidx.compose.ui.graphics.Color.Transparent
                                                },
                                                contentColor = if (modeSelected) {
                                                    colorScheme.onSecondaryContainer
                                                } else {
                                                    colorScheme.onSurfaceVariant
                                                },
                                                modifier = Modifier.height(28.dp),
                                            ) {
                                                Box(
                                                    modifier = Modifier.padding(horizontal = 10.dp),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Text(
                                                        text = label,
                                                        style = MaterialTheme.typography.labelMedium,
                                                        fontWeight = if (modeSelected) FontWeight.SemiBold else FontWeight.Medium,
                                                        maxLines = 1,
                                                        softWrap = false,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            Text(
                                text = styleText,
                                style = MaterialTheme.typography.titleSmall,
                                color = colorScheme.onSurface
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when (actualMode) {
                            LutSelectorMode.Style -> {
                                editActiveLut?.let { edit ->
                                    FilledTonalIconButton(
                                        onClick = edit,
                                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                                            containerColor = colorScheme.primaryContainer,
                                            contentColor = colorScheme.onPrimaryContainer
                                        ),
                                        modifier = Modifier.requiredSize(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = AppIcons.Tune,
                                            contentDescription = stringResource(R.string.edit),
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                }
                                manageLut?.let { manage ->
                                    FilledTonalIconButton(
                                        onClick = { manage(activeLutId ?: "") },
                                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                                            containerColor = colorScheme.surfaceContainerHigh,
                                            contentColor = colorScheme.onSurfaceVariant
                                        ),
                                        modifier = Modifier.requiredSize(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Settings,
                                            contentDescription = stringResource(R.string.settings_filter_management),
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                }
                            }
                            LutSelectorMode.Presets -> {
                                FilledTonalIconButton(
                                    onClick = onCreatePresetClick,
                                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                                        containerColor = if (activePreset == null) {
                                            colorScheme.primaryContainer
                                        } else {
                                            colorScheme.surfaceContainerHigh
                                        },
                                        contentColor = if (activePreset == null) {
                                            colorScheme.onPrimaryContainer
                                        } else {
                                            colorScheme.onSurface
                                        }
                                    ),
                                    modifier = Modifier.requiredSize(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = stringResource(R.string.preset_new),
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                                FilledTonalIconButton(
                                    onClick = onPresetManagementClick,
                                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                                        containerColor = colorScheme.surfaceContainerHigh,
                                        contentColor = colorScheme.onSurfaceVariant
                                    ),
                                    modifier = Modifier.requiredSize(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Settings,
                                        contentDescription = stringResource(R.string.settings_preset_management),
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            }
                            LutSelectorMode.Frame -> {
                                onFrameManagementClick?.let { manage ->
                                    FilledTonalIconButton(
                                        onClick = manage,
                                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                                            containerColor = colorScheme.surfaceContainerHigh,
                                            contentColor = colorScheme.onSurfaceVariant
                                        ),
                                        modifier = Modifier.requiredSize(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Settings,
                                            contentDescription = stringResource(R.string.settings_frame_management),
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Sub-bar: Style Category FilterChips OR Active Preset/Frame Caption
                when (actualMode) {
                    LutSelectorMode.Style -> {
                        val tabIndex = categoryTabs.indexOf(selectedCategory).coerceAtLeast(0)
                        val tabListState = rememberLazyListState(initialFirstVisibleItemIndex = tabIndex)
                        LaunchedEffect(selectedCategory, tabIndex, activeLutId) {
                            val layout = tabListState.layoutInfo
                            val fullyVisible = layout.visibleItemsInfo.any {
                                it.key == selectedCategory && it.offset >= layout.viewportStartOffset &&
                                    it.offset + it.size <= layout.viewportEndOffset
                            }
                            if (!fullyVisible) tabListState.scrollToItem(tabIndex)
                        }
                        val isNoneActive = activeLutId == null || activeLutId == M3NoLutId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Pinned left "None / Clear Filter" icon button — stays fixed while categories scroll
                            FilledTonalIconButton(
                                onClick = { applyLutSelection(M3NoLutId) },
                                colors = IconButtonDefaults.filledTonalIconButtonColors(
                                    containerColor = if (isNoneActive) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh,
                                    contentColor = if (isNoneActive) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant
                                ),
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = AppIcons.Block,
                                    contentDescription = stringResource(R.string.lut_clear_filter),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            VerticalDivider(
                                modifier = Modifier
                                    .padding(horizontal = 8.dp)
                                    .height(18.dp),
                                color = colorScheme.outlineVariant.copy(alpha = 0.5f)
                            )
                            LazyRow(
                                modifier = Modifier.weight(1f),
                                state = tabListState,
                                contentPadding = PaddingValues(end = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                items(categoryTabs, key = { it }) { category ->
                                    val isSelected = selectedCategory == category
                                    FilterChip(
                                        selected = isSelected,
                                        onClick = { browsedCategory = category },
                                        label = {
                                            Text(
                                                text = lutCategoryTitle(category),
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                                            )
                                        },
                                        border = null,
                                        colors = FilterChipDefaults.filterChipColors(
                                            containerColor = colorScheme.surfaceContainerHigh,
                                            labelColor = colorScheme.onSurfaceVariant,
                                            selectedContainerColor = colorScheme.primaryContainer,
                                            selectedLabelColor = colorScheme.onPrimaryContainer
                                        ),
                                        modifier = Modifier.height(32.dp)
                                    )
                                }
                            }
                        }
                    }
                    LutSelectorMode.Presets -> {
                        val caption = activePreset?.let { presetDisplayName(it) }
                        if (caption != null) {
                            Text(
                                text = caption,
                                style = MaterialTheme.typography.labelLarge,
                                color = colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .padding(horizontal = 16.dp)
                                    .then(if (scrollCaption) Modifier.basicMarquee() else Modifier)
                            )
                        }
                    }
                    LutSelectorMode.Frame -> {
                        val caption = if (currentFrameId == null) noneText else (currentFrame?.name ?: noneText)
                        Text(
                            text = caption,
                            style = MaterialTheme.typography.labelLarge,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .padding(horizontal = 16.dp)
                                .then(if (scrollCaption) Modifier.basicMarquee() else Modifier)
                        )
                    }
                }

                // Thumbnail Grid Content (reusing exact LUT / Preset / Frame pipeline)
                val emptyStyleList = actualMode == LutSelectorMode.Style && lutOptions.isEmpty()
                if (!showExpandedOptions || emptyStyleList) {
                    val optionCount = when (actualMode) {
                        LutSelectorMode.Style -> lutOptions.size.coerceAtLeast(1)
                        LutSelectorMode.Presets -> allPresets.size
                        LutSelectorMode.Frame -> availableFrames.size + 1
                    }
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(lookOptionGridHeight(maxWidth, lutFooterHeight, optionCount)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (showExpandedOptions) {
                                Text(
                                    text = stringResource(
                                        if (selectedCategory == favoriteText) R.string.favorite_empty_title
                                        else R.string.category_empty_title
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    when (actualMode) {
                        LutSelectorMode.Style -> LookOptionList(
                            options = lutOptions,
                            key = { it.id },
                            selectedIndex = lutOptions.indexOfFirst { it.id == activeLutId },
                            expanded = true,
                            itemFooterHeight = lutFooterHeight,
                            contentKey = selectedCategory
                        ) { lut ->
                            LutItem(
                                id = lut.id,
                                name = lut.getName(),
                                previewBitmap = thumbnail,
                                isSelected = activeLutId == lut.id,
                                isVip = lut.isVip,
                                retainPreview = true,
                                onClick = {
                                    if (activeLutId != lut.id || presetLookActive) {
                                        applyLutSelection(lut.id)
                                    } else {
                                        editActiveLut?.invoke()
                                    }
                                },
                                onEditClick = editActiveLut.takeIf { activeLutId == lut.id },
                                onManageClick = manageLut?.let { manage -> { manage(lut.id) } },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        LutSelectorMode.Frame -> FrameSelector(
                            availableFrames = availableFrames,
                            currentFrameId = currentFrameId,
                            onFrameSelected = requireNotNull(onFrameSelected),
                            expanded = true,
                            onManageFrames = onFrameManagementClick
                        )
                        LutSelectorMode.Presets -> PresetsPanel(
                            activePresetId = activePresetId,
                            allPresets = allPresets,
                            onPresetSelected = onPresetSelected,
                            onManagePresets = onPresetManagementClick,
                            thumbnail = thumbnail,
                            thumbnailInput = presetThumbnailInput,
                            expanded = true,
                            onEditPreset = onEditPreset,
                            onPresetLongClick = onPresetLongClick,
                        )
                    }
                }
            }
        }
    }
}
