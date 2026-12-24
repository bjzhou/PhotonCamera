package com.hinnka.mycamera.ui.settings

import android.util.Size
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.camera.CameraInfo
import com.hinnka.mycamera.ui.components.AppModalBottomSheet
import com.hinnka.mycamera.ui.components.rawDcpLensOptions
import com.hinnka.mycamera.ui.icons.AppIcons
import com.hinnka.mycamera.ui.theme.AccentColor
import java.util.Locale
import kotlin.math.abs

internal data class PhotoResolutionChoice(
    val size: Size,
    val isHighResolution: Boolean = false,
)

internal data class PhotoResolutionChoices(
    val choices: List<PhotoResolutionChoice>,
    val autoSize: Size,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhotoResolutionSetting(
    title: String,
    description: String,
    cameras: List<CameraInfo>,
    selectedResolutions: Map<String, Size>,
    showMegapixels: Boolean,
    choicesProvider: (CameraInfo) -> PhotoResolutionChoices,
    onResolutionSelected: (cameraId: String, size: Size?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val lensOptions = rawDcpLensOptions(cameras)
    val camerasById = remember(cameras) { cameras.associateBy { it.cameraId } }
    val highResTag = stringResource(R.string.settings_photo_resolution_high_res_tag)
    var showSheet by remember { mutableStateOf(false) }
    var selectingLensId by remember { mutableStateOf<String?>(null) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = lensOptions.isNotEmpty()) { showSheet = true }
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = description,
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
        }

        Spacer(modifier = Modifier.width(16.dp))

        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = Color.White.copy(alpha = if (lensOptions.isNotEmpty()) 0.6f else 0.25f),
        )
    }

    if (showSheet) {
        val selectedLens = lensOptions.firstOrNull { it.id == selectingLensId }
        val choicesByLensId = remember(cameras, showSheet) {
            cameras.associate { camera -> camera.cameraId to choicesProvider(camera) }
        }
        AppModalBottomSheet(
            onDismissRequest = {
                showSheet = false
                selectingLensId = null
            },
            dragHandle = { BottomSheetDefaults.DragHandle(color = Color.White.copy(alpha = 0.2f)) },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (selectedLens != null) {
                        IconButton(
                            onClick = { selectingLensId = null },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.back),
                                tint = Color.White.copy(alpha = 0.8f),
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    Text(
                        text = selectedLens?.label ?: title,
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 560.dp),
                    contentPadding = PaddingValues(bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (selectedLens == null) {
                        items(lensOptions, key = { it.id }) { lens ->
                            val lensChoices = choicesByLensId[lens.id]
                            val overrideSize = selectedResolutions[lens.id]
                            val summary = if (overrideSize != null) {
                                formatResolutionOptionLabel(
                                    size = overrideSize,
                                    showMegapixels = showMegapixels,
                                    highResTag = null,
                                )
                            } else if (lensChoices != null) {
                                stringResource(
                                    R.string.settings_photo_resolution_auto_with_size,
                                    formatDimensions(lensChoices.autoSize),
                                )
                            } else {
                                stringResource(R.string.settings_photo_resolution_auto)
                            }
                            PhotoResolutionLensItem(
                                name = lens.label,
                                summary = summary,
                                isOverridden = overrideSize != null,
                                onClick = { selectingLensId = lens.id },
                            )
                        }
                    } else {
                        val camera = camerasById[selectedLens.id]
                        val lensChoices = camera?.let { choicesByLensId[it.cameraId] }
                        val currentOverride = selectedResolutions[selectedLens.id]

                        item(key = "auto") {
                            val autoLabel = if (lensChoices != null) {
                                stringResource(
                                    R.string.settings_photo_resolution_auto_with_size,
                                    formatDimensions(lensChoices.autoSize),
                                )
                            } else {
                                stringResource(R.string.settings_photo_resolution_auto)
                            }
                            PhotoResolutionOptionItem(
                                label = autoLabel,
                                isSelected = currentOverride == null,
                                onClick = {
                                    onResolutionSelected(selectedLens.id, null)
                                    selectingLensId = null
                                },
                            )
                        }

                        val availableChoices = lensChoices?.choices.orEmpty()
                        items(
                            items = availableChoices,
                            key = { "${it.size.width}x${it.size.height}" },
                        ) { choice ->
                            PhotoResolutionOptionItem(
                                label = formatResolutionOptionLabel(
                                    size = choice.size,
                                    showMegapixels = showMegapixels,
                                    highResTag = highResTag.takeIf { choice.isHighResolution },
                                ),
                                isSelected = currentOverride == choice.size,
                                onClick = {
                                    onResolutionSelected(selectedLens.id, choice.size)
                                    selectingLensId = null
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PhotoResolutionLensItem(
    name: String,
    summary: String,
    isOverridden: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (isOverridden) AccentColor.copy(alpha = 0.12f) else Color.Transparent
            )
            .clickable(onClick = onClick)
            .padding(16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                color = Color.White,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = summary,
                color = if (isOverridden) AccentColor else Color.White.copy(alpha = 0.58f),
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.5f),
        )
    }
}

@Composable
private fun PhotoResolutionOptionItem(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (isSelected) AccentColor.copy(alpha = 0.12f) else Color.Transparent
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = if (isSelected) AccentColor else Color.White,
            fontSize = 14.sp,
            modifier = Modifier.weight(1f),
        )
        if (isSelected) {
            Spacer(modifier = Modifier.width(12.dp))
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                tint = AccentColor,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

private fun formatDimensions(size: Size): String = "${size.width} × ${size.height}"

private fun formatResolutionOptionLabel(
    size: Size,
    showMegapixels: Boolean,
    highResTag: String?,
): String {
    val parts = buildList {
        if (showMegapixels) {
            val mp = (size.width.toDouble() * size.height.toDouble()) / 1_000_000.0
            add(String.format(Locale.US, "%.1f MP", mp))
        }
        add(formatAspectRatioLabel(size))
        if (!highResTag.isNullOrEmpty()) add(highResTag)
    }
    return "${formatDimensions(size)} (${parts.joinToString(" · ")})"
}

private fun formatAspectRatioLabel(size: Size): String {
    val longSide = maxOf(size.width, size.height)
    val shortSide = minOf(size.width, size.height)
    if (shortSide <= 0) return ""
    val ratio = longSide.toFloat() / shortSide.toFloat()
    val known = listOf(
        1f to "1:1",
        5f / 4f to "5:4",
        4f / 3f to "4:3",
        3f / 2f to "3:2",
        16f / 10f to "16:10",
        16f / 9f to "16:9",
        19.5f / 9f to "19.5:9",
        20f / 9f to "20:9",
        21f / 9f to "21:9",
    )
    known.firstOrNull { abs(it.first - ratio) < 0.02f }?.let { return it.second }
    val divisor = gcd(longSide, shortSide)
    val rw = longSide / divisor
    val rh = shortSide / divisor
    return if (rw <= 25 && rh <= 25) "$rw:$rh" else String.format(Locale.US, "%.2f:1", ratio)
}

private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
