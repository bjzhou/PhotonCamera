package com.hinnka.mycamera.lut

import android.content.Context
import android.util.LruCache
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.hinnka.mycamera.data.CustomImportManager
import com.hinnka.mycamera.gallery.GalleryManager
import com.hinnka.mycamera.mgc.PhotonLookContract
import com.hinnka.mycamera.model.LegacyColorRecipeMigration
import com.hinnka.mycamera.model.ColorRecipeParams
import com.hinnka.mycamera.utils.PLog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * DataStore 扩展属性
 */
private val Context.colorRecipeDataStore: DataStore<Preferences> by preferencesDataStore(name = "color_recipe_preferences")

/**
 * LUT 管理器
 *
 * 负责 LUT 的加载、缓存和管理，以及色彩配方的持久化
 */
class LutManager(private val context: Context) {

    companion object {
        private const val TAG = "LutManager"

        // LUT 缓存大小（最多缓存 5 个 LUT）
        private const val CACHE_SIZE = 5

        // 内置 LUT 目录
        private const val BUILT_IN_LUT_FOLDER = "luts"

        // 色彩配方 DataStore Key（每个 LUT ID 存一条 JSON）
        private fun recipeKey(lutId: String, target: BaselineColorCorrectionTarget? = null) =
            stringPreferencesKey(
                target?.let { "${it.name.lowercase()}_${lutId}_recipe" } ?: "${lutId}_recipe"
            )

        // 旧版逐字段 Key（仅用于迁移读取，新数据不再写入）
        private val legacyFieldNames = listOf(
            "exposure", "contrast", "saturation", "temperature", "tint", "fade", "color",
            "highlights", "shadows", "tonality", "toneToe", "toneShoulder", "tonePivot",
            "paletteX", "paletteY", "paletteDensity",
            "filmGrain", "vignette", "flash", "bleachBypass", "clarity", "sharpness", "bloom", "softLight", "halation", "redHalation", "chromaticAberration",
            "noise", "lowRes",
            "skinHue", "skinChroma", "skinLightness",
            "redHue", "redChroma", "redLightness",
            "orangeHue", "orangeChroma", "orangeLightness",
            "yellowHue", "yellowChroma", "yellowLightness",
            "greenHue", "greenChroma", "greenLightness",
            "cyanHue", "cyanChroma", "cyanLightness",
            "blueHue", "blueChroma", "blueLightness",
            "purpleHue", "purpleChroma", "purpleLightness",
            "magentaHue", "magentaChroma", "magentaLightness",
            "gradingShadowHue", "gradingShadowAmount", "gradingShadowLuminance",
            "gradingMidtoneHue", "gradingMidtoneAmount", "gradingMidtoneLuminance",
            "gradingHighlightHue", "gradingHighlightAmount", "gradingHighlightLuminance",
            "gradingBalance", "gradingBlending",
            "lutIntensity"
        )

        private fun readLegacyParams(preferences: Preferences, lutId: String): ColorRecipeParams {
            fun f(name: String, default: Float = 0f) =
                preferences[floatPreferencesKey("${lutId}_$name")] ?: default
            fun s(name: String) =
                preferences[stringPreferencesKey("${lutId}_$name")] ?: ""
            return ColorRecipeParams(
                exposure = f("exposure"),
                contrast = f("contrast", 1f),
                saturation = f("saturation", 1f),
                temperature = f("temperature"),
                tint = f("tint"),
                fade = f("fade"),
                color = f("color"),
                highlights = f("highlights"),
                shadows = f("shadows"),
                tonality = f("tonality"),
                filmGrain = f("filmGrain"),
                vignette = f("vignette"),
                flash = f("flash"),
                bleachBypass = f("bleachBypass"),
                clarity = f("clarity"),
                sharpness = f("sharpness"),
                bloom = f("bloom"),
                softLight = f("softLight"),
                halation = 0f,
                redHalation = f("redHalation"),
                chromaticAberration = f("chromaticAberration"),
                noise = f("noise"),
                lowRes = f("lowRes"),
                skinHue = f("skinHue"),
                skinChroma = f("skinChroma"),
                skinLightness = f("skinLightness"),
                redHue = f("redHue"),
                redChroma = f("redChroma"),
                redLightness = f("redLightness"),
                orangeHue = f("orangeHue"),
                orangeChroma = f("orangeChroma"),
                orangeLightness = f("orangeLightness"),
                yellowHue = f("yellowHue"),
                yellowChroma = f("yellowChroma"),
                yellowLightness = f("yellowLightness"),
                greenHue = f("greenHue"),
                greenChroma = f("greenChroma"),
                greenLightness = f("greenLightness"),
                cyanHue = f("cyanHue"),
                cyanChroma = f("cyanChroma"),
                cyanLightness = f("cyanLightness"),
                blueHue = f("blueHue"),
                blueChroma = f("blueChroma"),
                blueLightness = f("blueLightness"),
                purpleHue = f("purpleHue"),
                purpleChroma = f("purpleChroma"),
                purpleLightness = f("purpleLightness"),
                magentaHue = f("magentaHue"),
                magentaChroma = f("magentaChroma"),
                magentaLightness = f("magentaLightness"),
                gradingShadowHue = f("gradingShadowHue"),
                gradingShadowAmount = f("gradingShadowAmount"),
                gradingShadowLuminance = f("gradingShadowLuminance"),
                gradingMidtoneHue = f("gradingMidtoneHue"),
                gradingMidtoneAmount = f("gradingMidtoneAmount"),
                gradingMidtoneLuminance = f("gradingMidtoneLuminance"),
                gradingHighlightHue = f("gradingHighlightHue"),
                gradingHighlightAmount = f("gradingHighlightAmount"),
                gradingHighlightLuminance = f("gradingHighlightLuminance"),
                gradingBalance = f("gradingBalance"),
                gradingBlending = f("gradingBlending", 0.5f),
                lutIntensity = f("lutIntensity", 1f),
                remarks = s("remarks"),
            ).let {
                LegacyColorRecipeMigration.migrate(
                    params = it,
                    paletteX = f("paletteX", 0.5f),
                    paletteY = f("paletteY", 0.5f),
                    paletteDensity = f("paletteDensity", 1f),
                    hasTonality = preferences[floatPreferencesKey("${lutId}_tonality")] != null,
                )
            }
        }

        private fun androidx.datastore.preferences.core.MutablePreferences.removeLegacyKeys(lutId: String) {
            legacyFieldNames.forEach { name -> remove(floatPreferencesKey("${lutId}_$name")) }
            remove(stringPreferencesKey("${lutId}_remarks"))
        }

        private fun readSavedColorRecipeParams(
            preferences: Preferences,
            lutId: String,
            target: BaselineColorCorrectionTarget?
        ): ColorRecipeParams? {
            preferences[recipeKey(lutId, target)]?.let { return ColorRecipeParams.fromJson(it) }
            if (target != null) return null
            val hasLegacyRecipe = legacyFieldNames.any { name ->
                preferences[floatPreferencesKey("${lutId}_$name")] != null
            } || preferences[stringPreferencesKey("${lutId}_remarks")] != null
            return if (hasLegacyRecipe) readLegacyParams(preferences, lutId) else null
        }
    }

    // LUT 缓存
    private val lutCache = LruCache<String, LutConfig>(CACHE_SIZE)

    // LUT 色彩倾向缓存 (ID -> [R, G, B])
    private val tendencyCache = mutableMapOf<String, FloatArray>()

    // 可用 LUT 列表
    private var availableLuts: List<LutInfo> = emptyList()

    // 自定义导入管理器
    private val customImportManager = CustomImportManager(context)

    private val recipeVersions = MutableStateFlow<Map<String, Long>>(emptyMap())

    fun observeRecipeVersion(
        lutId: String,
        target: BaselineColorCorrectionTarget? = null
    ): Flow<Long> {
        val key = recipeKey(lutId, target).name
        return recipeVersions.map { it[key] ?: 0L }.distinctUntilChanged()
    }

    private fun bumpRecipeVersion(
        lutId: String,
        target: BaselineColorCorrectionTarget? = null
    ) {
        val key = recipeKey(lutId, target).name
        recipeVersions.update { versions ->
            versions + (key to ((versions[key] ?: 0L) + 1L))
        }
    }

    /**
     * 获取指定 LUT 的色彩配方参数 Flow
     */
    fun getColorRecipeParams(
        lutId: String,
        target: BaselineColorCorrectionTarget? = null
    ): Flow<ColorRecipeParams> {
        return context.colorRecipeDataStore.data.map { preferences ->
            readSavedColorRecipeParams(preferences, lutId, target) ?: ColorRecipeParams.DEFAULT
        }
    }

    /**
     * 初始化，扫描可用的 LUT 文件（包括内置和自定义）
     */
    fun initialize() {
        val builtInLuts = LutParser.listAvailableLuts(context, BUILT_IN_LUT_FOLDER)
        val customLuts = customImportManager.getCustomLuts()
        val categoryOverrides = customImportManager.getCategoryOverrides()
        val favoriteOverrides = customImportManager.getFavoriteOverrides()

        // 合并列表并以 ID 去重，避免 ID 重复导致的 Jetpack Compose 主键重复崩溃
        val allLuts = (customLuts + builtInLuts).distinctBy { it.id }

        // 自定义 LUT 恢复用户分类，内置 LUT 使用目录配置中的分类。
        availableLuts = allLuts.map { lut ->
            val overriddenCategory = categoryOverrides[lut.id].takeUnless { lut.isBuiltIn }
            val overriddenFavorite = favoriteOverrides[lut.id]
            val encoding = if (lut.fileName.isBlank()) null else runCatching {
                val input = if (lut.isBuiltIn) context.assets.open(lut.fileName)
                    else java.io.File(lut.fileName).inputStream()
                input.use(LutParser::readInputEncoding)
            }.onFailure {
                PLog.w(TAG, "Cannot read LUT input encoding: ${lut.id}", it)
            }.getOrNull()
            lut.copy(
                category = overriddenCategory ?: lut.category,
                isFavorite = overriddenFavorite ?: lut.isFavorite,
                inputCurve = encoding?.first,
                inputColorSpace = encoding?.second
            )
        }

        PLog.d(TAG, "Found ${availableLuts.size} LUT files (${customLuts.size} custom, ${builtInLuts.size} built-in)")
    }

    /**
     * 获取可用的 LUT 列表（自定义 LUT 在前）
     */
    fun getAvailableLuts(): List<LutInfo> = availableLuts

    /**
     * 通过 ID 获取 LUT 信息
     */
    fun getLutInfo(id: String): LutInfo? {
        return availableLuts.find { it.id == id }
    }

    /**
     * 加载 LUT 配置
     *
     * @param id LUT ID
     * @return LUT 配置，如果加载失败返回 null
     */
    private fun loadPhotoColorMatch(id: String, ref: PhotoColorMatch.Ref): LutConfig? {
        val file = GalleryManager.getAiColorMatchFile(context, ref.photoId, ref.version)
        if (!file.isFile) {
            PLog.w(TAG, "AI color match LUT is missing: ${file.absolutePath}")
            return null
        }
        return try {
            file.inputStream().use { LutParser.parse(it, "") }.takeIf { it.isValid() }?.also { lutCache.put(id, it) }
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to load AI color match LUT: $id", e)
            null
        }
    }

    fun loadLut(id: String): LutConfig? {
        // 先从缓存查找
        lutCache.get(id)?.let {
            //PLog.d(TAG, "LUT loaded from cache: $id")
            return it
        }

        PhotoColorMatch.parse(id)?.let { ref ->
            return loadPhotoColorMatch(id, ref)
        }

        // 查找 LUT 信息
        val lutInfo = getLutInfo(id) ?: run {
//            PLog.w(TAG, "LUT not found: $id")
            return null
        }

        // 从文件加载
        return try {
            val lutConfig = if (lutInfo.isBuiltIn) {
                if (lutInfo.fileName.isBlank()) {
                    return null
                }
                // 内置 LUT 从 assets 加载
                LutParser.parseFromAssets(context, lutInfo.fileName)
            } else {
                // 自定义 LUT 从文件系统加载
                java.io.File(lutInfo.fileName).inputStream().use { inputStream ->
                    LutParser.parse(inputStream, lutInfo.getName())
                }
            }

            if (lutConfig.isValid()) {
                // 添加到缓存
                lutCache.put(id, lutConfig)
//                PLog.d(TAG, "LUT loaded: $id, size: ${lutConfig.size}")
                lutConfig
            } else {
                PLog.e(TAG, "Invalid LUT data: $id")
                null
            }
        } catch (e: Exception) {
            PLog.w(TAG, "Failed to load LUT: $id", e)
            null
        }
    }

    /**
     * 清除缓存中的特定 LUT
     */
    fun evictLut(id: String) {
        lutCache.remove(id)
    }

    /**
     * 清除所有缓存
     */
    fun clearCache() {
        lutCache.evictAll()
        PLog.d(TAG, "LUT cache cleared")
    }

    /**
     * 获取缓存状态信息
     */
    fun getCacheInfo(): String {
        return "LUT Cache: ${lutCache.size()}/${CACHE_SIZE}, hits=${lutCache.hitCount()}, misses=${lutCache.missCount()}"
    }

    /**
     * 获取指定 LUT 的色彩倾向性（带缓存）
     */
    fun getLutTendency(id: String): FloatArray? {
        tendencyCache[id]?.let { return it }
        
        val lutConfig = loadLut(id) ?: return null
        val tendency = LutColorAnalyzer.analyzeTendency(lutConfig)
        tendencyCache[id] = tendency
        return tendency
    }

    /**
     * 为指定颜色推荐最合适的 LUT 列表
     * @param targetColor 目标颜色 (Color Int)
     * @param limit 推荐数量
     * @return 按匹配度排序的 LUT 列表
     */
    fun recommendLutsForColor(targetColor: Int, limit: Int = 5): List<LutInfo> {
        return availableLuts
            .mapNotNull { info ->
                val tendency = getLutTendency(info.id) ?: return@mapNotNull null
                val score = LutColorAnalyzer.calculateSuitability(targetColor, tendency)
                info to score
            }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    // ========== 色彩配方持久化方法 ==========

    /**
     * 保存指定 LUT 的色彩配方参数
     *
     * @param lutId LUT ID
     * @param params 色彩配方参数
     */
    suspend fun saveColorRecipeParams(
        lutId: String,
        params: ColorRecipeParams,
        target: BaselineColorCorrectionTarget? = null
    ) {
        context.colorRecipeDataStore.edit { preferences ->
            preferences[recipeKey(lutId, target)] = params.toJson()
            if (target == null) {
                preferences.removeLegacyKeys(lutId)
            }
        }
        bumpRecipeVersion(lutId, target)
        if (target == null) {
            PhotonLookContract.notifyLookChanged(context)
        }
//        PLog.d(TAG, "Color recipe params saved for LUT [$lutId]: $params")
    }

    /**
     * 加载指定 LUT 的色彩配方参数（一次性读取）
     *
     * @param lutId LUT ID
     * @return 色彩配方参数，如果未设置则返回默认值
     */
    suspend fun loadColorRecipeParams(
        lutId: String,
        target: BaselineColorCorrectionTarget? = null
    ): ColorRecipeParams {
        return loadSavedColorRecipeParams(lutId, target) ?: ColorRecipeParams.DEFAULT
    }

    /** null 表示没有绑定配方，与用户明确保存的默认配方区分。 */
    suspend fun loadSavedColorRecipeParams(
        lutId: String,
        target: BaselineColorCorrectionTarget? = null
    ): ColorRecipeParams? {
        val preferences = context.colorRecipeDataStore.data.firstOrNull() ?: return null
        return readSavedColorRecipeParams(preferences, lutId, target)
    }

    /**
     * 重置指定 LUT 的色彩配方参数为默认值
     *
     * @param lutId LUT ID
     */
    suspend fun resetColorRecipeParams(
        lutId: String,
        target: BaselineColorCorrectionTarget? = null
    ) {
        saveColorRecipeParams(lutId, ColorRecipeParams.DEFAULT, target)
        PLog.d(TAG, "Color recipe params reset to default for LUT [$lutId]")
    }

    /**
     * 删除指定 LUT 的色彩配方参数
     *
     * @param lutId LUT ID
     */
    suspend fun deleteColorRecipeParams(
        lutId: String,
        target: BaselineColorCorrectionTarget? = null
    ) {
        context.colorRecipeDataStore.edit { preferences ->
            preferences.remove(recipeKey(lutId, target))
            if (target == null) {
                preferences.removeLegacyKeys(lutId)
            }
        }
        bumpRecipeVersion(lutId, target)
        PLog.d(TAG, "Color recipe params deleted for LUT [$lutId]")
    }
}
