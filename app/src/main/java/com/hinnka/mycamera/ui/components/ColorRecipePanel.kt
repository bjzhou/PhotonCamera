package com.hinnka.mycamera.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.lut.CurveUtils
import com.hinnka.mycamera.model.ColorRecipeParams
import com.hinnka.mycamera.model.EffectParams
import com.hinnka.mycamera.model.RecipeParam
import com.hinnka.mycamera.ui.theme.AccentColor
import kotlin.math.abs

private enum class RecipeDockTool(
    val icon: RecipeDockIcon,
) {
    PALETTE(RecipeDockIcon.PALETTE),
    BASIC(RecipeDockIcon.BASIC),
    CURVE(RecipeDockIcon.CURVE),
    GRADING(RecipeDockIcon.GRADING),
    LCH(RecipeDockIcon.LCH),
    CALIBRATION(RecipeDockIcon.CALIBRATION),
    STYLE_FX(RecipeDockIcon.STYLE_FX),
    REMARKS(RecipeDockIcon.REMARKS),
}

private enum class BasicRecipeControl(
    val titleRes: Int,
    val recipeParam: RecipeParam? = null,
    val effectType: EffectType? = null,
    val dividerBefore: Boolean = false,
) {
    EXPOSURE(R.string.recipe_param_exposure, recipeParam = RecipeParam.EXPOSURE),
    TONE(R.string.recipe_palette_tone, recipeParam = RecipeParam.TONALITY),
    CONTRAST(R.string.recipe_param_contrast, recipeParam = RecipeParam.CONTRAST),
    HIGHLIGHTS(R.string.recipe_param_highlights, recipeParam = RecipeParam.HIGHLIGHTS),
    SHADOWS(R.string.recipe_param_shadows, recipeParam = RecipeParam.SHADOWS),

    TEMPERATURE(R.string.recipe_param_temperature, recipeParam = RecipeParam.TEMPERATURE, dividerBefore = true),
    TINT(R.string.recipe_param_tint, recipeParam = RecipeParam.TINT),
    SATURATION(R.string.recipe_param_saturation, recipeParam = RecipeParam.SATURATION),

    SHARPNESS(R.string.recipe_param_sharpness, recipeParam = RecipeParam.SHARPNESS, dividerBefore = true),
    CLARITY(R.string.recipe_param_clarity, effectType = EffectType.CLARITY),
    VIGNETTE(R.string.recipe_param_vignette, effectType = EffectType.VIGNETTE),
    FILM_GRAIN(R.string.recipe_param_film_grain, effectType = EffectType.FILM_GRAIN),
}

private enum class StyleFxControl(
    val titleRes: Int,
    val recipeParam: RecipeParam? = null,
    val effectType: EffectType? = null,
    val dividerBefore: Boolean = false,
) {
    COLOR(R.string.recipe_param_color, recipeParam = RecipeParam.COLOR),
    FADE(R.string.recipe_param_fade, recipeParam = RecipeParam.FADE),
    BLEACH_BYPASS(R.string.recipe_param_bleach_bypass, recipeParam = RecipeParam.BLEACH_BYPASS),

    FLASH(R.string.recipe_param_flash, effectType = EffectType.FLASH, dividerBefore = true),
    BLOOM(R.string.recipe_param_bloom, effectType = EffectType.BLOOM),
    SOFT_LIGHT(R.string.recipe_param_soft_light, effectType = EffectType.SOFT_LIGHT),

    HALATION(R.string.recipe_param_halation, effectType = EffectType.HALATION, dividerBefore = true),
    CHROMATIC_ABERRATION(R.string.recipe_param_chromatic_aberration, effectType = EffectType.CHROMATIC_ABERRATION),
    NOISE(R.string.recipe_param_noise, effectType = EffectType.NOISE),
}

private data class LchChannelSpec(
    val titleRes: Int,
    val chipColor: Color,
    val baseHueDeg: Float,
    val hueParam: RecipeParam,
    val chromaParam: RecipeParam,
    val lightnessParam: RecipeParam,
) {
    val allParams: List<RecipeParam> get() = listOf(hueParam, chromaParam, lightnessParam)
}

private data class CalibrationChannelSpec(
    val titleRes: Int,
    val chipColor: Color,
    val baseHueDeg: Float,
    val hueParam: RecipeParam,
    val saturationParam: RecipeParam,
) {
    val allParams: List<RecipeParam> get() = listOf(hueParam, saturationParam)
}

private val lchChannelSpecs = listOf(
    LchChannelSpec(
        R.string.recipe_lch_skin, Color(0xFFD8A47F), 26f,
        RecipeParam.SKIN_HUE, RecipeParam.SKIN_CHROMA, RecipeParam.SKIN_LIGHTNESS
    ),
    LchChannelSpec(
        R.string.recipe_lch_red, Color(0xFFFF453A), 0f,
        RecipeParam.RED_HUE, RecipeParam.RED_CHROMA, RecipeParam.RED_LIGHTNESS
    ),
    LchChannelSpec(
        R.string.recipe_lch_orange, Color(0xFFFF9F0A), 32f,
        RecipeParam.ORANGE_HUE, RecipeParam.ORANGE_CHROMA, RecipeParam.ORANGE_LIGHTNESS
    ),
    LchChannelSpec(
        R.string.recipe_lch_yellow, Color(0xFFFFD60A), 56f,
        RecipeParam.YELLOW_HUE, RecipeParam.YELLOW_CHROMA, RecipeParam.YELLOW_LIGHTNESS
    ),
    LchChannelSpec(
        R.string.recipe_lch_green, Color(0xFF5BD44A), 122f,
        RecipeParam.GREEN_HUE, RecipeParam.GREEN_CHROMA, RecipeParam.GREEN_LIGHTNESS
    ),
    LchChannelSpec(
        R.string.recipe_lch_cyan, Color(0xFF28D7F2), 186f,
        RecipeParam.CYAN_HUE, RecipeParam.CYAN_CHROMA, RecipeParam.CYAN_LIGHTNESS
    ),
    LchChannelSpec(
        R.string.recipe_lch_blue, Color(0xFF4B7BFF), 226f,
        RecipeParam.BLUE_HUE, RecipeParam.BLUE_CHROMA, RecipeParam.BLUE_LIGHTNESS
    ),
    LchChannelSpec(
        R.string.recipe_lch_purple, Color(0xFFA855F7), 274f,
        RecipeParam.PURPLE_HUE, RecipeParam.PURPLE_CHROMA, RecipeParam.PURPLE_LIGHTNESS
    ),
    LchChannelSpec(
        R.string.recipe_lch_magenta, Color(0xFFFF40C5), 318f,
        RecipeParam.MAGENTA_HUE, RecipeParam.MAGENTA_CHROMA, RecipeParam.MAGENTA_LIGHTNESS
    ),
)

private val calibrationChannelSpecs = listOf(
    CalibrationChannelSpec(
        R.string.recipe_lch_red, Color(0xFFE53935), 0f,
        RecipeParam.PRIMARY_RED_HUE, RecipeParam.PRIMARY_RED_SATURATION
    ),
    CalibrationChannelSpec(
        R.string.recipe_lch_green, Color(0xFF43A047), 120f,
        RecipeParam.PRIMARY_GREEN_HUE, RecipeParam.PRIMARY_GREEN_SATURATION
    ),
    CalibrationChannelSpec(
        R.string.recipe_lch_blue, Color(0xFF1E88E5), 230f,
        RecipeParam.PRIMARY_BLUE_HUE, RecipeParam.PRIMARY_BLUE_SATURATION
    ),
)

internal val DefaultColorRecipePanelContainerColor = Color(0xF2121316)

/**
 * 色彩配方控制面板（无反相机精密工作台）
 *
 * - 扁平单层底部工具坞，一键直达：调色盘 / 基础 / 曲线 / 色彩分级 / LCH / 校准 / 风格质感 / 备注
 * - 全量 100 级精度（-100..+100 / 0..100），每 5 档磁吸与触觉反馈
 * - 全局拖动透视模式：拖动任意滑轨/标尺/调色盘/色轮/曲线时自动淡隐非操作区域
 */
@Composable
fun ColorRecipePanel(
    currentParams: ColorRecipeParams,
    onParamChange: (RecipeParam, Float) -> Unit,
    onParamsChange: (ColorRecipeParams) -> Unit,
    onRemarksChange: (String) -> Unit,
    onCurveChange: (CurveChannel, FloatArray?) -> Unit = { _, _ -> },
    imageHistogram: ImageHistogram? = null,
    hideNonBakeable: Boolean = true,
    showLutIntensity: Boolean = false,
    currentEffects: EffectParams? = null,
    onEffectsChange: ((EffectParams) -> Unit)? = null,
    headerControls: (@Composable () -> Unit)? = null,
    containerShape: Shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
    containerColor: Color = DefaultColorRecipePanelContainerColor,
    onResetAll: (() -> Unit)? = null,
    onScrubbingChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val isBakeable: (RecipeParam) -> Boolean = { param ->
        param != RecipeParam.VIGNETTE &&
            param != RecipeParam.FLASH &&
            param != RecipeParam.FILM_GRAIN &&
            param != RecipeParam.CLARITY &&
            param != RecipeParam.SHARPNESS &&
            param != RecipeParam.BLOOM &&
            param != RecipeParam.SOFT_LIGHT &&
            param != RecipeParam.HDF &&
            param != RecipeParam.HALATION &&
            param != RecipeParam.CHROMATIC_ABERRATION &&
            param != RecipeParam.NOISE &&
            param != RecipeParam.LOW_RES
    }

    val showEffects = !hideNonBakeable || (currentEffects != null && onEffectsChange != null)

    val dockTools = remember(hideNonBakeable) {
        buildList {
            add(RecipeDockTool.PALETTE)
            add(RecipeDockTool.BASIC)
            add(RecipeDockTool.CURVE)
            add(RecipeDockTool.GRADING)
            add(RecipeDockTool.LCH)
            add(RecipeDockTool.CALIBRATION)
            add(RecipeDockTool.STYLE_FX)
            if (!hideNonBakeable) add(RecipeDockTool.REMARKS)
        }
    }

    var activeTool by remember { mutableStateOf(RecipeDockTool.PALETTE) }
    if (activeTool !in dockTools) {
        activeTool = dockTools.first()
    }

    val visibleBasicControls = remember(showEffects) {
        BasicRecipeControl.entries.filter { showEffects || it.effectType == null }
    }
    var selectedBasicControl by remember { mutableStateOf(BasicRecipeControl.EXPOSURE) }
    if (selectedBasicControl !in visibleBasicControls) {
        selectedBasicControl = visibleBasicControls.first()
    }

    val visibleStyleFxControls = remember(showEffects) {
        StyleFxControl.entries.filter { showEffects || it.effectType == null }
    }
    var selectedStyleFxControl by remember { mutableStateOf(StyleFxControl.COLOR) }
    if (selectedStyleFxControl !in visibleStyleFxControls) {
        selectedStyleFxControl = visibleStyleFxControls.first()
    }

    var selectedLchIndex by remember { mutableIntStateOf(0) }
    var selectedCalibrationIndex by remember { mutableIntStateOf(0) }
    var isScrubbing by remember { mutableStateOf(false) }
    val onScrubbingChangeState by rememberUpdatedState(onScrubbingChange)

    LaunchedEffect(isScrubbing) {
        onScrubbingChangeState(isScrubbing)
    }
    DisposableEffect(Unit) {
        onDispose {
            onScrubbingChangeState(false)
        }
    }

    fun basicParam(control: BasicRecipeControl): RecipeParam =
        control.effectType?.recipeParam ?: checkNotNull(control.recipeParam)

    fun basicRawValue(control: BasicRecipeControl): Float {
        control.effectType?.let { effect ->
            return currentEffects?.let(effect::getValue) ?: effect.recipeParam.getValue(currentParams)
        }
        return checkNotNull(control.recipeParam).getValue(currentParams)
    }

    fun setBasicRawValue(control: BasicRecipeControl, value: Float) {
        control.effectType?.let { effect ->
            if (currentEffects != null && onEffectsChange != null) {
                onEffectsChange(effect.setValue(currentEffects, value))
                return
            }
            onParamChange(effect.recipeParam, value)
            return
        }
        control.recipeParam?.let { onParamChange(it, value) }
    }

    fun styleFxParam(control: StyleFxControl): RecipeParam =
        control.effectType?.recipeParam ?: checkNotNull(control.recipeParam)

    fun styleFxRawValue(control: StyleFxControl): Float {
        control.effectType?.let { effect ->
            return currentEffects?.let(effect::getValue) ?: effect.recipeParam.getValue(currentParams)
        }
        return checkNotNull(control.recipeParam).getValue(currentParams)
    }

    fun setStyleFxRawValue(control: StyleFxControl, value: Float) {
        control.effectType?.let { effect ->
            if (currentEffects != null && onEffectsChange != null) {
                onEffectsChange(effect.setValue(currentEffects, value))
                return
            }
            onParamChange(effect.recipeParam, value)
            return
        }
        control.recipeParam?.let { onParamChange(it, value) }
    }

    fun isToolModified(tool: RecipeDockTool): Boolean = when (tool) {
        RecipeDockTool.PALETTE ->
            RecipeParam.TONALITY.isModified(currentParams.tonality) ||
                RecipeParam.SATURATION.isModified(currentParams.saturation)
        RecipeDockTool.BASIC ->
            visibleBasicControls.any { basicParam(it).isModified(basicRawValue(it)) }
        RecipeDockTool.CURVE ->
            CurveChannel.entries.any { ch ->
                val pts = currentParams.getCurvePoints(ch)
                pts != null && !CurveUtils.isIdentityCurve(pts)
            }
        RecipeDockTool.GRADING -> currentParams.hasColorGrading()
        RecipeDockTool.LCH ->
            lchChannelSpecs.any { spec -> spec.allParams.any { it.isModified(it.getValue(currentParams)) } }
        RecipeDockTool.CALIBRATION ->
            calibrationChannelSpecs.any { spec -> spec.allParams.any { it.isModified(it.getValue(currentParams)) } }
        RecipeDockTool.STYLE_FX ->
            visibleStyleFxControls.any { styleFxParam(it).isModified(styleFxRawValue(it)) }
        RecipeDockTool.REMARKS -> !currentParams.remarks.isNullOrBlank()
    }

    val hasAnyModification = dockTools.any(::isToolModified) ||
        (showLutIntensity && RecipeParam.LUT_INTENSITY.isModified(currentParams.lutIntensity))

    fun resetTool(tool: RecipeDockTool) {
        when (tool) {
            RecipeDockTool.PALETTE -> {
                onParamsChange(
                    resetParams(currentParams, listOf(RecipeParam.TONALITY, RecipeParam.SATURATION))
                )
            }
            RecipeDockTool.BASIC -> {
                val recipeParams = visibleBasicControls.mapNotNull { it.recipeParam }
                val effectControls = visibleBasicControls.mapNotNull { it.effectType }
                if (effectControls.isNotEmpty() && currentEffects != null && onEffectsChange != null) {
                    onEffectsChange(
                        effectControls.fold(currentEffects) { acc, eff -> eff.setValue(acc, eff.defaultValue) }
                    )
                }
                onParamsChange(
                    resetParams(currentParams, recipeParams + effectControls.map { it.recipeParam })
                )
            }
            RecipeDockTool.CURVE -> {
                onParamsChange(
                    currentParams.copy(
                        masterCurvePoints = null,
                        redCurvePoints = null,
                        greenCurvePoints = null,
                        blueCurvePoints = null,
                    )
                )
            }
            RecipeDockTool.GRADING -> onParamsChange(currentParams.resetColorGrading())
            RecipeDockTool.LCH -> {
                onParamsChange(resetParams(currentParams, lchChannelSpecs.flatMap { it.allParams }))
            }
            RecipeDockTool.CALIBRATION -> {
                onParamsChange(resetParams(currentParams, calibrationChannelSpecs.flatMap { it.allParams }))
            }
            RecipeDockTool.STYLE_FX -> {
                val recipeParams = visibleStyleFxControls.mapNotNull { it.recipeParam }
                val effectControls = visibleStyleFxControls.mapNotNull { it.effectType }
                if (effectControls.isNotEmpty() && currentEffects != null && onEffectsChange != null) {
                    onEffectsChange(
                        effectControls.fold(currentEffects) { acc, eff -> eff.setValue(acc, eff.defaultValue) }
                    )
                }
                onParamsChange(
                    resetParams(currentParams, recipeParams + effectControls.map { it.recipeParam })
                )
            }
            RecipeDockTool.REMARKS -> onRemarksChange("")
        }
    }

    fun resetAllParams() {
        onEffectsChange?.invoke(EffectParams.DEFAULT)
        if (!hideNonBakeable) {
            onParamsChange(ColorRecipeParams.DEFAULT)
            return
        }
        val basicRecipeParams = BasicRecipeControl.entries.mapNotNull { it.recipeParam }
        val styleRecipeParams = StyleFxControl.entries.mapNotNull { it.recipeParam }
        val effectRecipeParams = (BasicRecipeControl.entries.mapNotNull { it.effectType } +
            StyleFxControl.entries.mapNotNull { it.effectType }).map { it.recipeParam }
        val visibleParams = (basicRecipeParams + styleRecipeParams).filter(isBakeable) +
            RecipeParam.SHARPNESS +
            (if (showEffects) effectRecipeParams else emptyList()) +
            calibrationChannelSpecs.flatMap { it.allParams } +
            lchChannelSpecs.flatMap { it.allParams } +
            if (showLutIntensity) listOf(RecipeParam.LUT_INTENSITY) else emptyList()

        onParamsChange(
            resetParams(
                currentParams.copy(
                    masterCurvePoints = null,
                    redCurvePoints = null,
                    greenCurvePoints = null,
                    blueCurvePoints = null,
                ).resetColorGrading(),
                visibleParams
            )
        )
    }

    val panelBgColor by animateColorAsState(
        targetValue = if (isScrubbing) Color.Transparent else containerColor,
        label = "recipePanelBgColor"
    )
    val panelBorderAlpha by animateFloatAsState(
        targetValue = if (isScrubbing || containerColor == Color.Transparent) 0f else 0.08f,
        label = "recipePanelBorderAlpha"
    )
    val chromeAlpha by animateFloatAsState(
        targetValue = if (isScrubbing) 0.06f else 1f,
        label = "recipeChromeAlpha"
    )

    Column(
        modifier = modifier.fillMaxWidth()
    ) {
        // 滤镜强度悬浮在透明区，视觉与精密滑轨完全统一
        if (showLutIntensity) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                FlatLutIntensityRow(
                    intensity = currentParams.lutIntensity,
                    onIntensityChange = { onParamChange(RecipeParam.LUT_INTENSITY, it) },
                    onDragStateChange = { isScrubbing = it },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(containerShape)
                .background(panelBgColor)
                .border(0.5.dp, Color.White.copy(alpha = panelBorderAlpha), containerShape)
                .padding(start = 10.dp, top = 10.dp, end = 10.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 宿主可选场景开关栏（如相册编辑的“同步到滤镜/实况视频”），独立成行不挤压导航
            headerControls?.let { controls ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(chromeAlpha)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    controls()
                }
            }

            // 主工作区
            when (activeTool) {
                RecipeDockTool.PALETTE -> {
                    ColorRecipePalettePanel(
                        currentParams = currentParams,
                        onParamsChange = onParamsChange,
                        onParamChange = onParamChange,
                        showEffects = showEffects,
                        currentEffects = currentEffects,
                        onEffectsChange = onEffectsChange,
                        onDragStateChange = { isScrubbing = it },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                RecipeDockTool.BASIC -> {
                    val entries = visibleBasicControls.map { control ->
                        val param = basicParam(control)
                        val displayInt = param.toDisplayInt(basicRawValue(control))
                        val range = param.displayIntRange()
                        val isSigned = param.usesSignedDisplayScale()
                        val normalized = if (isSigned) {
                            (displayInt / range.last.coerceAtLeast(1).toFloat()).coerceIn(-1f, 1f)
                        } else {
                            (displayInt / range.last.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                        }
                        RecipeDialEntry(
                            id = control,
                            label = stringResource(control.titleRes),
                            valueText = param.formatDisplayInt(displayInt),
                            normalizedOffset = normalized,
                            isSigned = isSigned,
                            isModified = displayInt != param.displayDefaultInt(),
                            accentColor = getBasicControlColor(control),
                            dividerBefore = control.dividerBefore && control != visibleBasicControls.first(),
                        )
                    }
                    DialAndRulerWorkspace(
                        entries = entries,
                        selectedId = selectedBasicControl,
                        selectedTitle = stringResource(selectedBasicControl.titleRes),
                        selectedParam = basicParam(selectedBasicControl),
                        selectedRawValue = basicRawValue(selectedBasicControl),
                        selectedAccent = getBasicControlColor(selectedBasicControl),
                        isScrubbing = isScrubbing,
                        onSelect = { selectedBasicControl = it },
                        onResetItem = { control -> setBasicRawValue(control, basicParam(control).defaultValue) },
                        onValueChange = { raw -> setBasicRawValue(selectedBasicControl, raw) },
                        onDragStateChange = { isScrubbing = it },
                    )
                }

                RecipeDockTool.CURVE -> {
                    CurveEditorPanel(
                        currentParams = currentParams,
                        onCurveChange = onCurveChange,
                        imageHistogram = imageHistogram,
                        onDragStateChange = { isScrubbing = it },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                RecipeDockTool.GRADING -> {
                    ColorGradingPanel(
                        currentParams = currentParams,
                        onParamsChange = onParamsChange,
                        onDragStateChange = { isScrubbing = it },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                RecipeDockTool.LCH -> {
                    LchWorkspace(
                        currentParams = currentParams,
                        selectedIndex = selectedLchIndex,
                        onSelectIndex = { selectedLchIndex = it },
                        onParamChange = onParamChange,
                        onResetChannel = { spec ->
                            onParamsChange(resetParams(currentParams, spec.allParams))
                        },
                        isScrubbing = isScrubbing,
                        onDragStateChange = { isScrubbing = it },
                    )
                }

                RecipeDockTool.CALIBRATION -> {
                    CalibrationWorkspace(
                        currentParams = currentParams,
                        selectedIndex = selectedCalibrationIndex,
                        onSelectIndex = { selectedCalibrationIndex = it },
                        onParamChange = onParamChange,
                        onResetChannel = { spec ->
                            onParamsChange(resetParams(currentParams, spec.allParams))
                        },
                        isScrubbing = isScrubbing,
                        onDragStateChange = { isScrubbing = it },
                    )
                }

                RecipeDockTool.STYLE_FX -> {
                    val entries = visibleStyleFxControls.map { control ->
                        val param = styleFxParam(control)
                        val displayInt = param.toDisplayInt(styleFxRawValue(control))
                        val range = param.displayIntRange()
                        val isSigned = param.usesSignedDisplayScale()
                        val normalized = if (isSigned) {
                            (displayInt / range.last.coerceAtLeast(1).toFloat()).coerceIn(-1f, 1f)
                        } else {
                            (displayInt / range.last.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                        }
                        RecipeDialEntry(
                            id = control,
                            label = stringResource(control.titleRes),
                            valueText = param.formatDisplayInt(displayInt),
                            normalizedOffset = normalized,
                            isSigned = isSigned,
                            isModified = displayInt != param.displayDefaultInt(),
                            accentColor = getParamColor(param),
                            dividerBefore = control.dividerBefore && control != visibleStyleFxControls.first(),
                        )
                    }
                    DialAndRulerWorkspace(
                        entries = entries,
                        selectedId = selectedStyleFxControl,
                        selectedTitle = stringResource(selectedStyleFxControl.titleRes),
                        selectedParam = styleFxParam(selectedStyleFxControl),
                        selectedRawValue = styleFxRawValue(selectedStyleFxControl),
                        selectedAccent = getParamColor(styleFxParam(selectedStyleFxControl)),
                        isScrubbing = isScrubbing,
                        onSelect = { selectedStyleFxControl = it },
                        onResetItem = { control -> setStyleFxRawValue(control, styleFxParam(control).defaultValue) },
                        onValueChange = { raw -> setStyleFxRawValue(selectedStyleFxControl, raw) },
                        onDragStateChange = { isScrubbing = it },
                    )
                }

                RecipeDockTool.REMARKS -> {
                    ColorRecipeRemarksBar(
                        remarks = currentParams.remarks ?: "",
                        onRemarksChange = onRemarksChange,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // 极细分割线 + 单层底部相机工具坞（双击单工具重置，右侧固定全部重置）
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .alpha(chromeAlpha)
                    .background(Color.White.copy(alpha = 0.08f))
            )

            RecipeBottomToolDock(
                tools = dockTools,
                activeTool = activeTool,
                showEffects = showEffects,
                isToolModified = ::isToolModified,
                hasAnyModification = hasAnyModification,
                onSelectTool = { activeTool = it },
                onResetTool = ::resetTool,
                onResetAll = onResetAll ?: ::resetAllParams,
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(chromeAlpha)
            )
        }
    }
}

@Composable
private fun <T> DialAndRulerWorkspace(
    entries: List<RecipeDialEntry<T>>,
    selectedId: T,
    selectedTitle: String,
    selectedParam: RecipeParam,
    selectedRawValue: Float,
    selectedAccent: Color,
    isScrubbing: Boolean,
    onSelect: (T) -> Unit,
    onResetItem: (T) -> Unit,
    onValueChange: (Float) -> Unit,
    onDragStateChange: (Boolean) -> Unit,
) {
    val displayInt = selectedParam.toDisplayInt(selectedRawValue)
    val defaultInt = selectedParam.displayDefaultInt()
    val isModified = displayInt != defaultInt
    val dialStripAlpha by animateFloatAsState(if (isScrubbing) 0.08f else 1f, label = "dialStripAlpha")
    val haptic = LocalHapticFeedback.current

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        RecipeDialStrip(
            entries = entries,
            selectedId = selectedId,
            onSelect = onSelect,
            onReset = onResetItem,
            modifier = Modifier.alpha(dialStripAlpha)
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(selectedId) {
                    detectTapGestures(
                        onDoubleTap = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onValueChange(selectedParam.defaultValue)
                        }
                    )
                },
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(selectedAccent)
                    )
                    Text(
                        text = selectedTitle,
                        color = Color.White.copy(alpha = 0.88f),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                }

                Text(
                    text = selectedParam.formatDisplayInt(displayInt),
                    color = if (isModified || isScrubbing) selectedAccent else Color.White.copy(alpha = 0.55f),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1
                )
            }

            RecipePrecisionRuler(
                value = displayInt,
                valueRange = selectedParam.displayIntRange(),
                defaultValue = defaultInt,
                onValueChange = { nextInt ->
                    onValueChange(selectedParam.fromDisplayInt(nextInt))
                },
                onReset = {
                    onValueChange(selectedParam.defaultValue)
                },
                accentColor = selectedAccent,
                tickStep = DETENT_STEP,
                majorTickStep = if (selectedParam == RecipeParam.EXPOSURE) 10 else 25,
                height = 36.dp,
                onDragStateChange = onDragStateChange,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun LchWorkspace(
    currentParams: ColorRecipeParams,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    onParamChange: (RecipeParam, Float) -> Unit,
    onResetChannel: (LchChannelSpec) -> Unit,
    isScrubbing: Boolean,
    onDragStateChange: (Boolean) -> Unit,
) {
    val safeIndex = selectedIndex.coerceIn(0, lchChannelSpecs.lastIndex)
    val channel = lchChannelSpecs[safeIndex]
    val isChannelModified = channel.allParams.any { it.isModified(it.getValue(currentParams)) }
    var activeSliderIndex by remember { mutableIntStateOf(-1) }
    val headerAlpha by animateFloatAsState(if (isScrubbing) 0.1f else 1f, label = "lchHeaderAlpha")
    val haptic = LocalHapticFeedback.current

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // 9 色实心色点栏（选中外环 + 已改小圆点 + 双击单通道复位）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(headerAlpha),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            lchChannelSpecs.forEachIndexed { index, spec ->
                val isSelected = index == safeIndex
                val isDirty = spec.allParams.any { it.isModified(it.getValue(currentParams)) }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .pointerInput(index) {
                            detectTapGestures(
                                onTap = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelectIndex(index)
                                },
                                onDoubleTap = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onSelectIndex(index)
                                    onResetChannel(spec)
                                }
                            )
                        }
                        .padding(vertical = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Box(
                        modifier = Modifier.size(26.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isSelected) {
                            Box(
                                modifier = Modifier
                                    .size(25.dp)
                                    .border(1.5.dp, Color.White.copy(alpha = 0.9f), CircleShape)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(if (isSelected) 17.dp else 15.dp)
                                .clip(CircleShape)
                                .background(spec.chipColor)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(3.5.dp)
                            .clip(CircleShape)
                            .background(if (isDirty) Color.White.copy(alpha = 0.9f) else Color.Transparent)
                    )
                }
            }
        }

        // 当前通道名与单通道复位
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(headerAlpha)
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(channel.chipColor)
                )
                Text(
                    text = stringResource(channel.titleRes),
                    color = Color.White.copy(alpha = 0.88f),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
            if (isChannelModified) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = stringResource(R.string.color_recipe_reset_all),
                    tint = channel.chipColor,
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onResetChannel(channel)
                        }
                )
            }
        }

        // 3 条真实光谱渐变精密滑轨
        val sliderSpecs = listOf(
            channel.hueParam to lchHueBrush(channel.baseHueDeg),
            channel.chromaParam to lchChromaBrush(channel.baseHueDeg),
            channel.lightnessParam to lchLightnessBrush(channel.baseHueDeg),
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            sliderSpecs.forEachIndexed { idx, (param, brush) ->
                val sliderAlpha by animateFloatAsState(
                    if (isScrubbing && activeSliderIndex != idx) 0.1f else 1f,
                    label = "lchSliderAlpha$idx"
                )
                val displayInt = param.toDisplayInt(param.getValue(currentParams))
                RecipeSpectrumSlider(
                    label = stringResource(param.displayNameRes),
                    value = displayInt,
                    valueRange = param.displayIntRange(),
                    defaultValue = param.displayDefaultInt(),
                    valueText = param.formatDisplayInt(displayInt),
                    onValueChange = { next -> onParamChange(param, param.fromDisplayInt(next)) },
                    onReset = { onParamChange(param, param.defaultValue) },
                    accentColor = channel.chipColor,
                    trackBrush = brush,
                    onDragStateChange = { dragging ->
                        activeSliderIndex = if (dragging) idx else -1
                        onDragStateChange(dragging)
                    },
                    modifier = Modifier.alpha(sliderAlpha)
                )
            }
        }
    }
}

@Composable
private fun CalibrationWorkspace(
    currentParams: ColorRecipeParams,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    onParamChange: (RecipeParam, Float) -> Unit,
    onResetChannel: (CalibrationChannelSpec) -> Unit,
    isScrubbing: Boolean,
    onDragStateChange: (Boolean) -> Unit,
) {
    val safeIndex = selectedIndex.coerceIn(0, calibrationChannelSpecs.lastIndex)
    val channel = calibrationChannelSpecs[safeIndex]
    var activeSliderIndex by remember { mutableIntStateOf(-1) }
    val headerAlpha by animateFloatAsState(if (isScrubbing) 0.1f else 1f, label = "calHeaderAlpha")
    val haptic = LocalHapticFeedback.current

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // RGB 三原色选择栏（带已改指示点，双击单通道复位）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(headerAlpha)
                .clip(RoundedCornerShape(9.dp))
                .background(Color.White.copy(alpha = 0.045f))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            calibrationChannelSpecs.forEachIndexed { index, spec ->
                val isSelected = index == safeIndex
                val isDirty = spec.allParams.any { it.isModified(it.getValue(currentParams)) }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isSelected) Color.White.copy(alpha = 0.14f) else Color.Transparent)
                        .pointerInput(index) {
                            detectTapGestures(
                                onTap = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelectIndex(index)
                                },
                                onDoubleTap = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onSelectIndex(index)
                                    onResetChannel(spec)
                                }
                            )
                        }
                        .padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(spec.chipColor)
                    )
                    Text(
                        text = stringResource(spec.titleRes),
                        color = if (isSelected) Color.White else Color.White.copy(alpha = 0.56f),
                        fontSize = 11.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.padding(start = 6.dp),
                        maxLines = 1
                    )
                    if (isDirty) {
                        Box(
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .size(4.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.85f))
                        )
                    }
                }
            }
        }

        val sliderSpecs = listOf(
            channel.hueParam to lchHueBrush(channel.baseHueDeg, shiftDeg = 55f),
            channel.saturationParam to lchChromaBrush(channel.baseHueDeg),
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            sliderSpecs.forEachIndexed { idx, (param, brush) ->
                val sliderAlpha by animateFloatAsState(
                    if (isScrubbing && activeSliderIndex != idx) 0.1f else 1f,
                    label = "calSliderAlpha$idx"
                )
                val displayInt = param.toDisplayInt(param.getValue(currentParams))
                RecipeSpectrumSlider(
                    label = stringResource(param.displayNameRes),
                    value = displayInt,
                    valueRange = param.displayIntRange(),
                    defaultValue = param.displayDefaultInt(),
                    valueText = param.formatDisplayInt(displayInt),
                    onValueChange = { next -> onParamChange(param, param.fromDisplayInt(next)) },
                    onReset = { onParamChange(param, param.defaultValue) },
                    accentColor = channel.chipColor,
                    trackBrush = brush,
                    onDragStateChange = { dragging ->
                        activeSliderIndex = if (dragging) idx else -1
                        onDragStateChange(dragging)
                    },
                    modifier = Modifier.alpha(sliderAlpha)
                )
            }
        }
    }
}

@Composable
private fun RecipeBottomToolDock(
    tools: List<RecipeDockTool>,
    activeTool: RecipeDockTool,
    showEffects: Boolean,
    isToolModified: (RecipeDockTool) -> Boolean,
    hasAnyModification: Boolean,
    onSelectTool: (RecipeDockTool) -> Unit,
    onResetTool: (RecipeDockTool) -> Unit,
    onResetAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scrollState = rememberScrollState()
    val fontScale = density.fontScale.coerceAtLeast(1f)
    val dockLabelStyle = TextStyle(
        fontSize = 9.5.sp,
        lineHeight = 11.5.sp,
        platformStyle = PlatformTextStyle(includeFontPadding = false),
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        BoxWithConstraints(
            modifier = Modifier.weight(1f)
        ) {
            // 仅在每个槽位足以完整容纳文案且无需省略号时均分铺满，否则按内容自然宽度紧凑排布并可横向滚动
            val minFitSlotWidth = 42.dp * fontScale
            val fitAllOnScreen = tools.isNotEmpty() && (maxWidth / tools.size) >= minFitSlotWidth

            @Composable
            fun DockToolButton(
                tool: RecipeDockTool,
                itemModifier: Modifier,
                horizontalPadding: androidx.compose.ui.unit.Dp,
            ) {
                val isSelected = tool == activeTool
                val isDirty = isToolModified(tool)
                val titleRes = when (tool) {
                    RecipeDockTool.PALETTE -> R.string.recipe_tab_palette
                    RecipeDockTool.BASIC -> R.string.recipe_color_basic
                    RecipeDockTool.CURVE -> R.string.recipe_tab_curve
                    RecipeDockTool.GRADING -> R.string.recipe_color_grading
                    RecipeDockTool.LCH -> R.string.recipe_tab_lch
                    RecipeDockTool.CALIBRATION -> R.string.recipe_tab_calibration
                    RecipeDockTool.STYLE_FX -> if (showEffects) R.string.effects_group_texture else R.string.recipe_color_style
                    RecipeDockTool.REMARKS -> R.string.recipe_tab_remarks
                }

                Box(
                    modifier = itemModifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (isSelected) Color.White.copy(alpha = 0.12f) else Color.Transparent)
                        .pointerInput(tool) {
                            detectTapGestures(
                                onTap = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelectTool(tool)
                                },
                                onDoubleTap = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onResetTool(tool)
                                }
                            )
                        }
                        .padding(horizontal = horizontalPadding, vertical = 5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        RecipeToolVectorIcon(
                            icon = tool.icon,
                            tint = when {
                                isSelected -> AccentColor
                                isDirty -> Color.White.copy(alpha = 0.9f)
                                else -> Color.White.copy(alpha = 0.5f)
                            },
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = stringResource(titleRes),
                            color = when {
                                isSelected -> Color.White
                                isDirty -> Color.White.copy(alpha = 0.78f)
                                else -> Color.White.copy(alpha = 0.48f)
                            },
                            style = dockLabelStyle,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (isDirty) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 2.dp, end = 2.dp)
                                .size(4.dp)
                                .clip(CircleShape)
                                .background(AccentColor)
                        )
                    }
                }
            }

            if (fitAllOnScreen) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(0.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    tools.forEach { tool ->
                        DockToolButton(
                            tool = tool,
                            itemModifier = Modifier.weight(1f),
                            horizontalPadding = 1.dp,
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(scrollState)
                        .padding(end = if (scrollState.canScrollForward) 12.dp else 0.dp),
                    horizontalArrangement = Arrangement.spacedBy(1.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    tools.forEach { tool ->
                        DockToolButton(
                            tool = tool,
                            itemModifier = Modifier.widthIn(min = 40.dp),
                            horizontalPadding = 4.dp,
                        )
                    }
                }
                if (scrollState.canScrollForward) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .width(16.dp)
                            .height(40.dp)
                            .background(
                                Brush.horizontalGradient(
                                    colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f))
                                )
                            ),
                        contentAlignment = Alignment.CenterEnd
                    ) {
                        Text(
                            text = "›",
                            color = Color.White.copy(alpha = 0.72f),
                            style = TextStyle(
                                fontSize = 13.sp,
                                lineHeight = 13.sp,
                                platformStyle = PlatformTextStyle(includeFontPadding = false),
                            ),
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(end = 1.dp)
                        )
                    }
                }
                if (scrollState.canScrollBackward) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .width(14.dp)
                            .height(40.dp)
                            .background(
                                Brush.horizontalGradient(
                                    colors = listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent)
                                )
                            ),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Text(
                            text = "‹",
                            color = Color.White.copy(alpha = 0.65f),
                            style = TextStyle(
                                fontSize = 13.sp,
                                lineHeight = 13.sp,
                                platformStyle = PlatformTextStyle(includeFontPadding = false),
                            ),
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(start = 1.dp)
                        )
                    }
                }
            }
        }

        // 右侧细竖线 + 固定重置按钮
        Box(
            modifier = Modifier
                .width(0.8.dp)
                .height(20.dp)
                .background(Color.White.copy(alpha = 0.12f))
        )

        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(
                    if (hasAnyModification) Color.White.copy(alpha = 0.09f) else Color.Transparent
                )
                .clickable(enabled = hasAnyModification) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onResetAll()
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = stringResource(R.string.color_recipe_reset_all),
                tint = if (hasAnyModification) AccentColor else Color.White.copy(alpha = 0.28f),
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

@Composable
private fun FlatLutIntensityRow(
    intensity: Float,
    onIntensityChange: (Float) -> Unit,
    onDragStateChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val param = RecipeParam.LUT_INTENSITY
    val displayInt = param.toDisplayInt(intensity)
    RecipeSpectrumSlider(
        label = stringResource(R.string.filter_intensity),
        value = displayInt,
        valueRange = param.displayIntRange(),
        defaultValue = param.displayDefaultInt(),
        valueText = param.formatDisplayInt(displayInt),
        onValueChange = { next -> onIntensityChange(param.fromDisplayInt(next)) },
        onReset = { onIntensityChange(param.defaultValue) },
        accentColor = Color.White,
        compact = true,
        onDragStateChange = onDragStateChange,
        modifier = modifier
    )
}

private fun lchHueBrush(baseHueDeg: Float, shiftDeg: Float = 38f): Brush {
    val leftHue = ((baseHueDeg - shiftDeg) % 360f + 360f) % 360f
    val midHue = ((baseHueDeg) % 360f + 360f) % 360f
    val rightHue = ((baseHueDeg + shiftDeg) % 360f + 360f) % 360f
    return Brush.horizontalGradient(
        colors = listOf(
            Color.hsv(leftHue, 0.72f, 0.88f),
            Color.hsv(midHue, 0.72f, 0.90f),
            Color.hsv(rightHue, 0.72f, 0.88f),
        )
    )
}

private fun lchChromaBrush(baseHueDeg: Float): Brush {
    val safeHue = ((baseHueDeg) % 360f + 360f) % 360f
    return Brush.horizontalGradient(
        colors = listOf(
            Color(0xFF4A4E55),
            Color.hsv(safeHue, 0.42f, 0.75f),
            Color.hsv(safeHue, 0.92f, 0.96f),
        )
    )
}

private fun lchLightnessBrush(baseHueDeg: Float): Brush {
    val safeHue = ((baseHueDeg) % 360f + 360f) % 360f
    return Brush.horizontalGradient(
        colors = listOf(
            Color.hsv(safeHue, 0.55f, 0.22f),
            Color.hsv(safeHue, 0.58f, 0.65f),
            Color.hsv(safeHue, 0.22f, 0.98f),
        )
    )
}

private fun ColorRecipeParams.hasColorGrading(): Boolean {
    return gradingShadowAmount > 0.005f ||
        abs(gradingShadowLuminance) > 0.005f ||
        gradingMidtoneAmount > 0.005f ||
        abs(gradingMidtoneLuminance) > 0.005f ||
        gradingHighlightAmount > 0.005f ||
        abs(gradingHighlightLuminance) > 0.005f ||
        abs(gradingBalance) > 0.005f ||
        abs(gradingBlending - 0.5f) > 0.005f
}

private fun ColorRecipeParams.resetColorGrading(): ColorRecipeParams {
    return copy(
        gradingShadowHue = 0f,
        gradingShadowAmount = 0f,
        gradingShadowLuminance = 0f,
        gradingMidtoneHue = 0f,
        gradingMidtoneAmount = 0f,
        gradingMidtoneLuminance = 0f,
        gradingHighlightHue = 0f,
        gradingHighlightAmount = 0f,
        gradingHighlightLuminance = 0f,
        gradingBalance = 0f,
        gradingBlending = 0.5f,
    )
}

private fun resetParams(
    currentParams: ColorRecipeParams,
    params: List<RecipeParam>
): ColorRecipeParams {
    return params.fold(currentParams) { updatedParams, param ->
        param.setValue(updatedParams, param.defaultValue)
    }
}

private fun getBasicControlColor(control: BasicRecipeControl): Color = when (control) {
    BasicRecipeControl.TONE -> Color(0xFFFFC46B)
    BasicRecipeControl.SATURATION -> Color(0xFFFF668D)
    BasicRecipeControl.CONTRAST -> Color(0xFFC18CFF)
    BasicRecipeControl.EXPOSURE -> Color(0xFFFFD45C)
    BasicRecipeControl.TEMPERATURE -> Color(0xFFFF9D57)
    BasicRecipeControl.TINT -> Color(0xFFE56CD8)
    BasicRecipeControl.HIGHLIGHTS -> Color(0xFFFF8D74)
    BasicRecipeControl.SHADOWS -> Color(0xFF748FFF)
    BasicRecipeControl.VIGNETTE -> Color(0xFFB38A74)
    BasicRecipeControl.FILM_GRAIN -> Color(0xFFB7B7B7)
    BasicRecipeControl.CLARITY -> Color(0xFF55D6C2)
    BasicRecipeControl.SHARPNESS -> Color(0xFF7BD7FF)
}

/**
 * 色彩配方备注栏
 */
@Composable
fun ColorRecipeRemarksBar(
    remarks: String,
    onRemarksChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var text by remember(remarks) { mutableStateOf(remarks) }

    BasicTextField(
        value = text,
        onValueChange = {
            text = it
            onRemarksChange(it)
        },
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.045f))
            .border(0.5.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
            .padding(12.dp)
            .heightIn(min = 90.dp, max = 220.dp),
        textStyle = TextStyle(
            color = Color.White,
            fontSize = 12.sp,
            lineHeight = 16.sp,
        ),
        cursorBrush = SolidColor(Color.White),
        keyboardOptions = KeyboardOptions(
            imeAction = ImeAction.Default
        ),
        decorationBox = { innerTextField ->
            if (text.isEmpty()) {
                Text(
                    text = stringResource(R.string.recipe_placeholder_remarks),
                    color = Color.White.copy(alpha = 0.28f),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
            innerTextField()
        }
    )
}

/**
 * 色彩配方参数滑块（保持旧版调用兼容性，升级至 100 级精度 + 每 5 档磁吸）
 */
@Composable
fun ColorRecipeSlider(
    param: RecipeParam,
    value: Float,
    onValueChange: (Float) -> Unit,
    onDoubleTap: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val displayInt = param.toDisplayInt(value)
    RecipeSpectrumSlider(
        label = stringResource(param.displayNameRes),
        value = displayInt,
        valueRange = param.displayIntRange(),
        defaultValue = param.displayDefaultInt(),
        valueText = param.formatDisplayInt(displayInt),
        onValueChange = { next -> onValueChange(param.fromDisplayInt(next)) },
        onReset = {
            onValueChange(param.defaultValue)
            onDoubleTap()
        },
        accentColor = getParamColor(param),
        modifier = modifier
    )
}

private fun getParamColor(param: RecipeParam): Color {
    return when (param) {
        RecipeParam.EXPOSURE -> Color(0xFFFFD45C)
        RecipeParam.TONALITY -> Color(0xFFFFC46B)
        RecipeParam.CONTRAST -> Color(0xFFC18CFF)
        RecipeParam.SATURATION -> Color(0xFFFF668D)
        RecipeParam.TEMPERATURE -> Color(0xFFFF9D57)
        RecipeParam.TINT -> Color(0xFFE56CD8)
        RecipeParam.FADE -> Color(0xFF90A4AE)
        RecipeParam.COLOR -> Color(0xFF4FC3F7)
        RecipeParam.HIGHLIGHTS -> Color(0xFFFF8D74)
        RecipeParam.SHADOWS -> Color(0xFF748FFF)
        RecipeParam.SKIN_HUE,
        RecipeParam.SKIN_CHROMA,
        RecipeParam.SKIN_LIGHTNESS -> Color(0xFFD8A47F)
        RecipeParam.RED_HUE,
        RecipeParam.RED_CHROMA,
        RecipeParam.RED_LIGHTNESS,
        RecipeParam.PRIMARY_RED_HUE,
        RecipeParam.PRIMARY_RED_SATURATION,
        RecipeParam.PRIMARY_RED_LIGHTNESS -> Color(0xFFFF453A)
        RecipeParam.ORANGE_HUE,
        RecipeParam.ORANGE_CHROMA,
        RecipeParam.ORANGE_LIGHTNESS -> Color(0xFFFF9F0A)
        RecipeParam.YELLOW_HUE,
        RecipeParam.YELLOW_CHROMA,
        RecipeParam.YELLOW_LIGHTNESS -> Color(0xFFFFD60A)
        RecipeParam.GREEN_HUE,
        RecipeParam.GREEN_CHROMA,
        RecipeParam.GREEN_LIGHTNESS,
        RecipeParam.PRIMARY_GREEN_HUE,
        RecipeParam.PRIMARY_GREEN_SATURATION,
        RecipeParam.PRIMARY_GREEN_LIGHTNESS -> Color(0xFF5BD44A)
        RecipeParam.CYAN_HUE,
        RecipeParam.CYAN_CHROMA,
        RecipeParam.CYAN_LIGHTNESS -> Color(0xFF28D7F2)
        RecipeParam.BLUE_HUE,
        RecipeParam.BLUE_CHROMA,
        RecipeParam.BLUE_LIGHTNESS,
        RecipeParam.PRIMARY_BLUE_HUE,
        RecipeParam.PRIMARY_BLUE_SATURATION,
        RecipeParam.PRIMARY_BLUE_LIGHTNESS -> Color(0xFF4B7BFF)
        RecipeParam.PURPLE_HUE,
        RecipeParam.PURPLE_CHROMA,
        RecipeParam.PURPLE_LIGHTNESS -> Color(0xFFA855F7)
        RecipeParam.MAGENTA_HUE,
        RecipeParam.MAGENTA_CHROMA,
        RecipeParam.MAGENTA_LIGHTNESS -> Color(0xFFFF40C5)
        RecipeParam.FILM_GRAIN -> Color(0xFFB7B7B7)
        RecipeParam.NOISE -> Color(0xFFA1887F)
        RecipeParam.VIGNETTE -> Color(0xFFB38A74)
        RecipeParam.FLASH -> Color(0xFFE3F2FD)
        RecipeParam.BLEACH_BYPASS -> Color(0xFF4DD0E1)
        RecipeParam.CLARITY -> Color(0xFF55D6C2)
        RecipeParam.SHARPNESS -> Color(0xFF7BD7FF)
        RecipeParam.BLOOM -> Color(0xFFFFD54F)
        RecipeParam.SOFT_LIGHT -> Color(0xFFE8E1D4)
        RecipeParam.HDF -> Color(0xFFFFC107)
        RecipeParam.HALATION -> Color(0xFFFF7043)
        RecipeParam.CHROMATIC_ABERRATION -> Color(0xFFAB47BC)
        RecipeParam.LOW_RES -> Color(0xFF8D6E63)
        RecipeParam.LUT_INTENSITY -> Color(0xFF9E9E9E)
    }
}
