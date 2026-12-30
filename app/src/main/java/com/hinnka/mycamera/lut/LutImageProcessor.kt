package com.hinnka.mycamera.lut

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLES31
import androidx.core.graphics.createBitmap
import com.hinnka.mycamera.gallery.PostEditGeometry
import com.hinnka.mycamera.hdr.GpuReferenceGainmapProducer
import com.hinnka.mycamera.hdr.HdrLutStack
import com.hinnka.mycamera.hdr.isEncodedSrgbFamily
import com.hinnka.mycamera.model.ColorRecipeParams
import com.hinnka.mycamera.processor.GlesComputeWorkGroup
import com.hinnka.mycamera.processor.DenoiseStrength
import com.hinnka.mycamera.raw.RawEnginePreviewPlan
import com.hinnka.mycamera.raw.RawEnginePreviewSettings
import com.hinnka.mycamera.raw.RawForwardPreviewEngineGl
import com.hinnka.mycamera.raw.MgcGlesSurfaces
import com.hinnka.mycamera.utils.LargeDirectBuffer
import com.hinnka.mycamera.utils.PLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class LivePreviewGeometry(
    val rotationDegrees: Int = 0,
    val straightenDegrees: Float = 0f,
    val mirrorHorizontal: Boolean = false,
    val cropLeft: Float = 0f,
    val cropTop: Float = 0f,
    val cropRight: Float = 1f,
    val cropBottom: Float = 1f,
    val viewportLeft: Float = Float.NaN,
    val viewportTop: Float = Float.NaN,
    val viewportRight: Float = Float.NaN,
    val viewportBottom: Float = Float.NaN,
    val viewportWidth: Float = Float.NaN,
    val viewportHeight: Float = Float.NaN,
)

private data class RenderedTextureTarget(
    val textureId: Int,
    val framebufferId: Int,
)

data class LutStackRenderResult(
    val bitmap: Bitmap,
    /** RGBA_F16 sidecar; R stores the unbounded linear-light luminance ratio. */
    val luminanceGainMap: Bitmap?,
)

/**
 * LUT 图片处理器
 * 
 * 使用 EGL 离屏渲染对静态图片应用 3D LUT
 * 所有 GPU 操作在独立单线程完成，确保 EGL 上下文线程安全
 */
class LutImageProcessor(
    context: Context? = null,
    private val useExternalEglContext: Boolean = false,
) {
    private val appContext = context?.applicationContext

    @Volatile
    private var glThread: Thread? = null

    @Volatile
    private var isReleased = false

    // 单线程调度器，确保所有 EGL 操作在同一线程；外部共享上下文模式下不创建额外线程
    private val glDispatcherDelegate = lazy {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "LutImageProcessor-GL").apply {
                isDaemon = true
                glThread = this
            }
        }.asCoroutineDispatcher()
    }
    private val glDispatcher by glDispatcherDelegate

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglConfig: EGLConfig? = null
    private var supportsWindowSurface = false
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var shaderProgram = 0
    private var imageTextureId = 0
    private var lutTextureId = 0
    private var uploadedLutConfig: LutConfig? = null
    private val hdrLutPass = HdrLutRenderPass()
    internal val rawColorGainmapPrograms = GpuReferenceGainmapProducer.ColorPrograms()

    // 编辑页 GPU 实时直出预览专用资源（与离屏导出/缩略图隔离，避免互相覆盖）
    private var liveWindowSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var liveSurfaceTexture: SurfaceTexture? = null
    private var liveSourceTextureId = 0
    private var liveSourceWidth = 0
    private var liveSourceHeight = 0
    private var liveSourceColorSpace: ColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
    private var liveSourceKey: String? = null
    private var liveBaselineTextureId = 0
    private var liveBaselineFboId = 0
    private var liveBaselineWidth = 0
    private var liveBaselineHeight = 0
    private var liveBaselineCacheKey: Triple<String?, LutConfig?, ColorRecipeParams?>? = null
    private var liveFrameOverlayTextureId = 0
    private var liveFramePlaceholderTextureId = 0
    private var liveFrameOverlayKey: String? = null
    private var liveFrameOverlayWidth = 0
    private var liveFrameOverlayHeight = 0
    private var liveFramePhotoRect = RectF(0f, 0f, 1f, 1f)
    private var liveBlitProgram = 0
    private val basicToneTextures = BasicToneGlTextures()
    private val logInput = LogInputGl()
    private val previewEngine = RawEnginePreviewGl()
    private val rawThumbnailEngineDelegate = lazy {
        RawForwardPreviewEngineGl(checkNotNull(appContext)) {}
    }
    private val rawThumbnailEngine by rawThumbnailEngineDelegate
    private var thumbnailEngineProgram = 0
    private var rawThumbnailOutputProgram = 0
    private var framebufferId = 0
    private var outputTextureId = 0
    private var outputFramebufferWidth = 0
    private var outputFramebufferHeight = 0
    private var pboId = 0
    private var readbackBuffer: ByteBuffer? = null
    private var readbackBufferSize = 0

    private var vertexBuffer: FloatBuffer? = null
    private var texCoordBuffer: FloatBuffer? = null
    private var indexBuffer: ShortBuffer? = null

    private val bitmapMgcDenoiser = BitmapMgcDenoiser()
    private var lutSharpenProgram = 0
    private var lutLuminanceGainProgram = 0
    private var lutSharpenTextureId = 0
    private var lutSharpenFboId = 0
    private var lutSharpenWidth = 0
    private var lutSharpenHeight = 0
    private val filmGrainGl = FilmGrainGl(TAG)
    private val highlightDiffusionGl = HighlightDiffusionGl(TAG)
    private val toneBase = ToneBaseGl(TAG)

    // HDF (Highlight Diffusion) 光晕效果资源
    private var hdfExtractBlurHProgram = 0
    private var hdfBlurVProgram = 0
    private var hdfTexId = IntArray(2)      // 1/4 分辨率模糊纹理
    private var hdfFboId = IntArray(2)      // 1/4 分辨率模糊 FBO
    private var hdfWidth = 0
    private var hdfHeight = 0
    private var softLightBlurHProgram = 0
    private var softLightTexId = IntArray(2)
    private var softLightFboId = IntArray(2)
    private var softLightWidth = 0
    private var softLightHeight = 0

    // Still-image clarity resources. Preview uses the same shaders with its own GL context/resources.
    private var clarityDownsampleProgram = 0
    private var clarityCompositeProgram = 0
    private val clarityPyramidTexId = IntArray(CLARITY_PYRAMID_LEVELS)
    private val clarityPyramidFboId = IntArray(CLARITY_PYRAMID_LEVELS)
    private val clarityPyramidWidths = IntArray(CLARITY_PYRAMID_LEVELS)
    private val clarityPyramidHeights = IntArray(CLARITY_PYRAMID_LEVELS)
    private var clarityOutputTextureId = 0
    private var clarityOutputFboId = 0
    private var clarityOutputWidth = 0
    private var clarityOutputHeight = 0

    private var isInitialized = false

    // Uniform 位置
    private var uImageTextureLoc = 0
    private var uLutTextureLoc = 0
    private var uLutSizeLoc = 0
    private var uLutIntensityLoc = 0
    private var uLutEnabledLoc = 0
    private var uLutCurveLoc = 0
    private var uLutColorSpaceLoc = 0
    private var uInputColorSpaceLoc = 0
    private var uMVPMatrixLoc = 0

    // 色彩配方 Uniform 位置
    private var uColorRecipeEnabledLoc = 0
    private var uExposureLoc = 0
    private var uContrastLoc = 0
    private var uSaturationLoc = 0
    private var uTemperatureLoc = 0
    private var uTintLoc = 0
    private var uFadeLoc = 0
    private var uVibranceLoc = 0
    private var uHighlightsLoc = 0
    private var uShadowsLoc = 0
    private var uVignetteLoc = 0
    private var uBleachBypassLoc = 0
    private var uNoiseLoc = 0
    private var uNoiseSeedLoc = 0
    private var uLowResLoc = 0
    private var uAspectRatioLoc = 0
    private var uLchHueAdjustmentsLoc = 0
    private var uLchChromaAdjustmentsLoc = 0
    private var uLchLightnessAdjustmentsLoc = 0
    private var uPrimaryCalibrationMatrixLoc = 0

    // 曲线纹理
    private var curveTextureId = 0

    /** Initializes only the persistent EGL context and core color pipeline. */
    suspend fun prewarmCapturePipeline(): Boolean = withContext(glDispatcher) {
        if (isReleased) return@withContext false
        val start = System.currentTimeMillis()
        val ready = initialize()
        PLog.d(
            TAG,
            "LUT core capture pipeline initialized ready=$ready, " +
                "took=${System.currentTimeMillis() - start}ms",
        )
        ready
    }

    internal suspend fun detailTileTextureLimit(): Int {
        if (isReleased) return 0
        return withContext(glDispatcher) {
            if (isReleased || !initialize() ||
                !EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
            ) return@withContext 0

            clearGlErrors()
            val limits = IntArray(5)
            GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, limits, 0)
            GLES30.glGetIntegerv(GLES30.GL_MAX_VIEWPORT_DIMS, limits, 1)
            val version = IntArray(2)
            GLES30.glGetIntegerv(GLES30.GL_MAJOR_VERSION, version, 0)
            GLES30.glGetIntegerv(GLES30.GL_MINOR_VERSION, version, 1)
            if (version[0] > 3 || version[0] == 3 && version[1] >= 1) {
                GLES30.glGetIntegerv(GLES31.GL_MAX_FRAMEBUFFER_WIDTH, limits, 3)
                GLES30.glGetIntegerv(GLES31.GL_MAX_FRAMEBUFFER_HEIGHT, limits, 4)
            } else {
                limits[3] = limits[0]
                limits[4] = limits[0]
            }
            checkGlError("query detail tile dimensions", forDetailTiles = true)
            limits.min()
        }
    }

    internal suspend fun releaseDetailTileRenderBuffers() {
        if (isReleased) return
        withContext(NonCancellable + glDispatcher) {
            releaseReadbackBuffer()
            if (!isReleased && isInitialized &&
                EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
            ) {
                releaseImageRenderTargets()
            }
        }
    }

    /**
     * 初始化 EGL 环境
     */
    fun initialize(): Boolean {
        if (isInitialized) return true
        if (isOnGlThread()) {
            return initializeInternal()
        }
        return runBlocking(glDispatcher) {
            initializeInternal()
        }
    }

    private fun initializeInternal(): Boolean {
        if (isInitialized) return true
        try {
            // 获取 EGL Display
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
                PLog.e(TAG, "Unable to get EGL display")
                return false
            }

            // 初始化 EGL
            val version = IntArray(2)
            if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
                PLog.e(TAG, "Unable to initialize EGL")
                eglDisplay = EGL14.EGL_NO_DISPLAY
                return false
            }
            val eglExtensions = EGL14.eglQueryString(eglDisplay, EGL14.EGL_EXTENSIONS).orEmpty()
            val supportsLowPriorityContext =
                eglExtensions.split(' ').contains("EGL_IMG_context_priority")

            // 优先选择同时支持 Window + PBuffer 的配置，以支撑编辑页零回读 GPU 直出
            val dualConfigAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT or EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_NONE
            )
            val pbufferConfigAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE
            )

            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (EGL14.eglChooseConfig(eglDisplay, dualConfigAttribs, 0, configs, 0, 1, numConfigs, 0) &&
                numConfigs[0] > 0 && configs[0] != null
            ) {
                supportsWindowSurface = true
            } else if (EGL14.eglChooseConfig(eglDisplay, pbufferConfigAttribs, 0, configs, 0, 1, numConfigs, 0) &&
                numConfigs[0] > 0 && configs[0] != null
            ) {
                supportsWindowSurface = false
            } else {
                PLog.e(TAG, "Unable to choose EGL config")
                return false
            }

            val config = configs[0] ?: return false
            eglConfig = config

            // 创建 EGL Context
            val normalContextAttribs = intArrayOf(
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
                EGL14.EGL_NONE
            )
            val lowPriorityContextAttribs = intArrayOf(
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
                EGL_CONTEXT_PRIORITY_LEVEL_IMG, EGL_CONTEXT_PRIORITY_LOW_IMG,
                EGL14.EGL_NONE
            )
            val contextAttribs = if (supportsLowPriorityContext) {
                lowPriorityContextAttribs
            } else {
                normalContextAttribs
            }
            eglContext = EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
            if (eglContext == EGL14.EGL_NO_CONTEXT && supportsLowPriorityContext) {
                val eglError = EGL14.eglGetError()
                PLog.w(
                    TAG,
                    "Low-priority EGL context unavailable, falling back to normal priority: error=$eglError"
                )
                eglContext = EGL14.eglCreateContext(
                    eglDisplay,
                    config,
                    EGL14.EGL_NO_CONTEXT,
                    normalContextAttribs,
                    0
                )
            }
            if (eglContext == EGL14.EGL_NO_CONTEXT) {
                PLog.e(TAG, "Unable to create EGL context")
                return false
            }

            // 创建 PBuffer Surface（1x1 占位，实际使用 FBO）
            val surfaceAttribs = intArrayOf(
                EGL14.EGL_WIDTH, 1,
                EGL14.EGL_HEIGHT, 1,
                EGL14.EGL_NONE
            )
            eglSurface = EGL14.eglCreatePbufferSurface(eglDisplay, config, surfaceAttribs, 0)
            if (eglSurface == EGL14.EGL_NO_SURFACE) {
                PLog.e(TAG, "Unable to create EGL surface")
                return false
            }

            // 激活上下文
            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                PLog.e(TAG, "Unable to make EGL current")
                return false
            }
            // 初始化 shader 和缓冲区
            initShaderProgram()
            initBuffers()

            isInitialized = true
            PLog.d(TAG, "LutImageProcessor initialized")
            return true

        } catch (e: Exception) {
            PLog.e(TAG, "Failed to initialize", e)
            return false
        } finally {
            if (!isInitialized) releaseEgl()
        }
    }

    /**
     * 应用 LUT 到 ARGB 数据
     *
     * @param argbData RGBA 16-bit 格式的像素数据 (ShortBuffer) [width, height, r1, g1, b1, a1, ...]
     * @param lutConfig LUT 配置
     * @param colorRecipeParams 色彩配方参数
     */
    suspend fun applyLut(
        argbData: ShortBuffer,
        width: Int,
        height: Int,
        colorSpace: ColorSpace,
        lutConfig: LutConfig?,
        colorRecipeParams: ColorRecipeParams?,
        lutMaskType: Int = 0,
    ): Bitmap = withContext(glDispatcher) {
        currentCoroutineContext().ensureActive()
        if (!isInitialized) {
            if (!initialize()) {
                // 创建一个空白 Bitmap 返回
                return@withContext createBitmap(width, height)
            }
        }

        // 提取色彩配方参数
        val halation = 0f
        val softLight = colorRecipeParams?.softLight ?: 0f

        // 锐度属于色彩配方，在完成 sRGB 调色后统一处理；不读取 RAW/元数据锐化值。
        val sharpening: Float = colorRecipeParams?.sharpness?.coerceIn(-1f, 1f) ?: 0f

        // 激活上下文
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)

        // 创建/更新帧缓冲
        setupFramebuffer(width, height)
        currentCoroutineContext().ensureActive()

        // 上传 RGBA 16-bit 数据作为图片纹理
        uploadImageTextureFromArgb(argbData, width, height)
        currentCoroutineContext().ensureActive()


        // 上传 LUT 纹理
        if (lutConfig != null) {
            uploadLutTexture(lutConfig)
        }

        val inputTexId = imageTextureId

        // HDF 光晕效果预处理（在主 shader 之前，需要模糊的光晕纹理）
        if (halation > 0f) {
            renderHDFBlur(inputTexId, width, height, halation)
            currentCoroutineContext().ensureActive()
        }
        if (softLight > 0f) {
            renderSoftLightBlur(inputTexId, width, height)
            currentCoroutineContext().ensureActive()
        }

        // 执行渲染
        val outputBitmap = performRender(
            width, height,
            inputTexId,
            colorSpace,
            lutConfig,
            colorRecipeParams,
            sharpening,
            lutMaskType,
        )

        outputBitmap
    }

    /** Apply the live-preview engine atlas to the sRGB-encoded original snapshot. */
    suspend fun applyPreviewEngine(
        bitmap: Bitmap,
        plan: RawEnginePreviewPlan,
        sceneLinearSource: Boolean = false,
    ): Bitmap = withContext(glDispatcher) {
        currentCoroutineContext().ensureActive()
        check(!isReleased && initialize()) { "Cannot initialize preset thumbnail renderer" }
        check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext))
        if (thumbnailEngineProgram == 0) {
            thumbnailEngineProgram = createFragmentProgram(
                IMAGE_VERTEX_SHADER,
                """
                    #version 300 es
                    precision highp float;
                    precision highp int;
                    in vec2 vTexCoord;
                    out vec4 fragColor;
                    uniform highp sampler2D uImageTexture;
                    uniform bool uSceneLinearSource;
                    ${PreviewColorShaderModules.COLOR_TRANSFER_CORE}
                    ${RawEnginePreviewGl.SAMPLING_GLSL}
                    ${RawEnginePreviewGl.SCENE_LINEAR_SAMPLING_GLSL}
                    void main() {
                        vec4 source = texture(uImageTexture, vTexCoord);
                        vec3 developed = uSceneLinearSource
                            ? sampleSceneLinearEnginePreview(srgbToLinear(source.rgb))
                            : sampleEnginePreview(source.rgb);
                        fragColor = vec4(developed, source.a);
                    }
                """.trimIndent().trimStart(),
                "presetThumbnailEngine"
            )
            check(thumbnailEngineProgram != 0) { "Cannot compile preset thumbnail engine program" }
        }
        check(previewEngine.prepare(plan, sceneLinearInput = sceneLinearSource)) {
            "Cannot prepare ${plan.engine} thumbnail mapping"
        }
        currentCoroutineContext().ensureActive()
        setupFramebuffer(bitmap.width, bitmap.height)
        uploadImageTexture(bitmap)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebufferId)
        check(framebufferId != 0 && GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) {
            "Incomplete preset thumbnail framebuffer"
        }
        GLES30.glViewport(0, 0, bitmap.width, bitmap.height)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        GLES30.glUseProgram(thumbnailEngineProgram)
        previewEngine.bind(GLES30.glGetUniformLocation(thumbnailEngineProgram, "uEnginePreviewLut"))
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(thumbnailEngineProgram, "uSceneLinearSource"),
            if (sceneLinearSource) 1 else 0,
        )
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, imageTextureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(thumbnailEngineProgram, "uImageTexture"), 0)
        val identity = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(thumbnailEngineProgram, "uMVPMatrix"), 1, false, identity, 0)
        try {
            drawQuad(thumbnailEngineProgram)
            val drawError = GLES30.glGetError()
            check(drawError == GLES30.GL_NO_ERROR) { "Preset thumbnail engine draw failed: ${plan.engine}, GL=$drawError" }
            val pixels = obtainReadbackBuffer(bitmap.width * bitmap.height * 4)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 4)
            GLES30.glReadPixels(0, 0, bitmap.width, bitmap.height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
            val readError = GLES30.glGetError()
            check(readError == GLES30.GL_NO_ERROR) { "Preset thumbnail readback failed: GL=$readError" }
            pixels.position(0)
            createBitmap(bitmap.width, bitmap.height).also { it.copyPixelsFromBuffer(pixels) }
        } finally {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        }
    }

    internal suspend fun applyRawPreviewEngine(
        snapshot: RawThumbnailSnapshot,
        settings: RawEnginePreviewSettings,
    ): Bitmap {
        val color = rawThumbnailEngine.resolve(settings, snapshot.metadata)
        return withContext(glDispatcher) {
            currentCoroutineContext().ensureActive()
            check(!isReleased && initialize()) { "Cannot initialize RAW preset thumbnail renderer" }
            check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext))
            val width = snapshot.width
            val height = snapshot.height
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            val source = MgcGlesSurfaces.texture(GLES30.GL_RGBA16F, width, height, "RAW preset source", GLES30.GL_LINEAR)
            try {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, source)
                GLES30.glBindBuffer(GLES30.GL_PIXEL_UNPACK_BUFFER, 0)
                GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
                GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
                GLES30.glPixelStorei(GLES30.GL_UNPACK_SKIP_PIXELS, 0)
                GLES30.glPixelStorei(GLES30.GL_UNPACK_SKIP_ROWS, 0)
                GLES30.glTexSubImage2D(
                    GLES30.GL_TEXTURE_2D, 0, 0, 0, width, height,
                    GLES30.GL_RGBA, GLES30.GL_FLOAT, snapshot.pixels.duplicate(),
                )
                check(GLES30.glGetError() == GLES30.GL_NO_ERROR) { "RAW preset thumbnail upload failed" }
                val prepared = checkNotNull(rawThumbnailEngine.prepare(source, width, height, color))
                val developed = rawThumbnailEngine.render(prepared)
                check(developed != 0) { "RAW preset engine ${settings.engine} failed" }
                readRawThumbnail(developed, width, height)
            } finally {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                MgcGlesSurfaces.deleteTextures(source)
            }
        }
    }

    private fun readRawThumbnail(texture: Int, width: Int, height: Int): Bitmap {
        if (rawThumbnailOutputProgram == 0) {
            rawThumbnailOutputProgram = createFragmentProgram(
                IMAGE_VERTEX_SHADER,
                """
                    #version 300 es
                    precision highp float;
                    in vec2 vTexCoord;
                    out vec4 fragColor;
                    uniform highp sampler2D uImageTexture;
                    ${PreviewColorShaderModules.COLOR_TRANSFER_CORE}
                    void main() {
                        vec3 linear = texture(uImageTexture, vTexCoord).rgb;
                        fragColor = vec4(linearToSrgb(clamp(linear, 0.0, 1.0)), 1.0);
                    }
                """.trimIndent(),
                "rawPresetThumbnailOutput",
            )
        }
        val program = rawThumbnailOutputProgram
        check(program != 0) { "Cannot compile RAW preset thumbnail output" }
        setupFramebuffer(width, height)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebufferId)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uImageTexture"), 0)
        val identity = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(program, "uMVPMatrix"), 1, false, identity, 0)
        drawQuad(program)
        val pixels = obtainReadbackBuffer(width * height * 4)
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 4)
        GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
        check(GLES30.glGetError() == GLES30.GL_NO_ERROR) { "RAW preset thumbnail readback failed" }
        pixels.position(0)
        return createBitmap(width, height).also { it.copyPixelsFromBuffer(pixels) }
    }

    internal suspend fun bakePreviewEngineCube(plan: RawEnginePreviewPlan): FloatArray = withContext(glDispatcher) {
        currentCoroutineContext().ensureActive()
        check(!isReleased && initialize()) { "Cannot initialize film LUT renderer" }
        check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext))
        check(previewEngine.prepare(plan)) { "Cannot prepare ${plan.engine} LUT mapping" }
        currentCoroutineContext().ensureActive()
        previewEngine.readSrgbCube(obtainReadbackBuffer(RawEnginePreviewGl.ATLAS_READBACK_BYTES))
    }

    suspend fun applyLutStack(
        argbData: ShortBuffer,
        width: Int,
        height: Int,
        colorSpace: ColorSpace,
        baselineLayer: LutRenderLayer?,
        creativeLayer: LutRenderLayer?,
    ): Bitmap {
        val hasBaseline = baselineLayer?.lutConfig != null || baselineLayer?.colorRecipeParams != null
        val hasCreative = creativeLayer?.lutConfig != null || creativeLayer?.colorRecipeParams != null
        return when {
            hasBaseline && hasCreative -> {
                val baseBitmap = applyLut(
                    argbData = argbData,
                    width = width,
                    height = height,
                    colorSpace = colorSpace,
                    lutConfig = baselineLayer.lutConfig,
                    colorRecipeParams = baselineLayer.colorRecipeParams
                )
                applyLut(
                    bitmap = baseBitmap,
                    lutConfig = creativeLayer.lutConfig,
                    colorRecipeParams = creativeLayer.colorRecipeParams
                )
            }
            hasBaseline -> applyLut(
                argbData = argbData,
                width = width,
                height = height,
                colorSpace = colorSpace,
                lutConfig = baselineLayer.lutConfig,
                colorRecipeParams = baselineLayer.colorRecipeParams
            )
            else -> applyLut(
                argbData = argbData,
                width = width,
                height = height,
                colorSpace = colorSpace,
                lutConfig = creativeLayer?.lutConfig,
                colorRecipeParams = creativeLayer?.colorRecipeParams
            )
        }
    }

    /**
     * 应用 LUT 到 Bitmap
     *
     * @param bitmap 输入图片
     * @param lutConfig LUT 配置
     * @param colorRecipeParams 色彩配方参数
     */
    internal data class CurrentContextLutTarget(
        val textureId: Int,
        val framebufferId: Int,
    )

    internal fun initInCurrentContext(): Boolean {
        if (isReleased) return false
        if (isInitialized) return shaderProgram != 0 && vertexBuffer != null && texCoordBuffer != null && indexBuffer != null
        return try {
            initShaderProgram()
            initBuffers()
            val linked = IntArray(1)
            GLES30.glGetProgramiv(shaderProgram, GLES30.GL_LINK_STATUS, linked, 0)
            val ok = shaderProgram != 0 && linked[0] == GLES30.GL_TRUE &&
                vertexBuffer != null && texCoordBuffer != null && indexBuffer != null
            if (ok) {
                isInitialized = true
                PLog.d(TAG, "LutImageProcessor initialized in external EGL context")
            } else {
                PLog.e(TAG, "LutImageProcessor failed to initialize shaders in external EGL context")
                releaseGlResourcesInCurrentContext()
            }
            ok
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to initialize LutImageProcessor in external EGL context", e)
            releaseGlResourcesInCurrentContext()
            false
        }
    }

    /**
     * 在当前已激活的外部 EGL Context 内直接对 GPU 纹理执行完整 LUT Stack（baseline + creative），
     * 避免 GPU -> CPU -> GPU -> CPU 往返。返回的纹理在调用 [releaseTransientTargetsInCurrentContext] 前有效。
     */
    internal fun renderLutStackInCurrentContext(
        inputTextureId: Int,
        width: Int,
        height: Int,
        inputColorSpace: ColorSpace,
        baselineLayer: LutRenderLayer?,
        creativeLayer: LutRenderLayer?,
    ): CurrentContextLutTarget? {
        val layers = listOfNotNull(baselineLayer, creativeLayer).filter {
            it.lutConfig != null || hasVisualAdjustments(it.colorRecipeParams)
        }
        if (layers.isEmpty() || inputTextureId == 0 || width <= 0 || height <= 0) return null
        val initStartNs = System.nanoTime()
        if (!initInCurrentContext()) return null
        val initMs = (System.nanoTime() - initStartNs) / 1_000_000.0

        var intermediateTextureId = 0
        var uploadLutNs = 0L
        var softLightNs = 0L
        var renderNs = 0L
        return try {
            clearGlErrors()
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTextureId)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

            setupFramebuffer(width, height)
            if (framebufferId == 0 || outputTextureId == 0) return null

            var currentInputTexId = inputTextureId
            var lastTarget: RenderedTextureTarget? = null
            for ((index, layer) in layers.withIndex()) {
                if (index > 0) {
                    val prev = lastTarget ?: return null
                    if (intermediateTextureId == 0) {
                        val tex = IntArray(1)
                        GLES30.glGenTextures(1, tex, 0)
                        intermediateTextureId = tex[0]
                        if (intermediateTextureId == 0) return null
                        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, intermediateTextureId)
                        GLES30.glTexImage2D(
                            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, width, height, 0,
                            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
                        )
                        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
                    }
                    GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, prev.framebufferId)
                    GLES30.glReadBuffer(GLES30.GL_COLOR_ATTACHMENT0)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, intermediateTextureId)
                    GLES30.glCopyTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, 0, 0, width, height)
                    GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0)
                    currentInputTexId = intermediateTextureId
                }

                val lutConfig = layer.lutConfig
                val recipeParams = layer.colorRecipeParams
                if (lutConfig != null) {
                    val t0 = System.nanoTime()
                    uploadLutTexture(lutConfig)
                    uploadLutNs += System.nanoTime() - t0
                }
                val softLight = recipeParams?.softLight ?: 0f
                if (softLight > 0f) {
                    val t0 = System.nanoTime()
                    renderSoftLightBlur(currentInputTexId, width, height)
                    softLightNs += System.nanoTime() - t0
                }
                val sharpening = recipeParams?.sharpness?.coerceIn(-1f, 1f) ?: 0f
                val tRender = System.nanoTime()
                lastTarget = performRenderToTexture(
                    width = width,
                    height = height,
                    inputTextureId = currentInputTexId,
                    inputColorSpace = inputColorSpace,
                    lutConfig = lutConfig,
                    colorRecipeParams = recipeParams,
                    sharpening = sharpening,
                    lutMaskType = 0,
                    forDetailTiles = false,
                )
                renderNs += System.nanoTime() - tRender
            }

            val finalTarget = lastTarget ?: return null
            if (finalTarget.textureId == 0 || finalTarget.framebufferId == 0) return null
            GLES31.glMemoryBarrier(
                GLES31.GL_TEXTURE_FETCH_BARRIER_BIT or GLES31.GL_FRAMEBUFFER_BARRIER_BIT
            )
            GLES30.glUseProgram(0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            val glErr = GLES30.glGetError()
            if (glErr != GLES30.GL_NO_ERROR) {
                PLog.e(TAG, "renderLutStackInCurrentContext GL error=0x${Integer.toHexString(glErr)}")
                return null
            }
            PLog.i(
                TAG,
                "Inline LUT timing layers=${layers.size} initMs=$initMs " +
                    "uploadLutMs=${uploadLutNs / 1_000_000.0} " +
                    "softLightMs=${softLightNs / 1_000_000.0} " +
                    "renderMs=${renderNs / 1_000_000.0}",
            )
            CurrentContextLutTarget(finalTarget.textureId, finalTarget.framebufferId)
        } catch (e: Exception) {
            PLog.e(TAG, "renderLutStackInCurrentContext failed", e)
            null
        } finally {
            if (intermediateTextureId != 0) {
                GLES30.glDeleteTextures(1, intArrayOf(intermediateTextureId), 0)
            }
        }
    }

    internal fun releaseTransientTargetsInCurrentContext() {
        if (!isInitialized) return
        // Release full-resolution FBO/textures while preserving compiled shader programs
        // (filmGrainGl, highlightDiffusionGl, toneBase, softLight, clarity) for subsequent shots.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (imageTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(imageTextureId), 0)
            imageTextureId = 0
        }
        releaseOutputFramebuffer()
        releaseClarityFramebuffers()
        filmGrainGl.releaseTargets()
        highlightDiffusionGl.releaseTargets()
        toneBase.releaseTargets()
        GLES30.glDeleteFramebuffers(hdfFboId.size, hdfFboId, 0)
        GLES30.glDeleteFramebuffers(softLightFboId.size, softLightFboId, 0)
        GLES30.glDeleteTextures(hdfTexId.size, hdfTexId, 0)
        GLES30.glDeleteTextures(softLightTexId.size, softLightTexId, 0)
        hdfFboId.fill(0)
        softLightFboId.fill(0)
        hdfTexId.fill(0)
        softLightTexId.fill(0)
        hdfWidth = 0
        hdfHeight = 0
        softLightWidth = 0
        softLightHeight = 0
        GLES30.glUseProgram(0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    internal fun releaseInCurrentContext() {
        if (isReleased) return
        if (isInitialized) {
            releaseGlResourcesInCurrentContext()
            isInitialized = false
        }
        isReleased = true
    }

    private fun hasVisualAdjustments(params: ColorRecipeParams?): Boolean =
        params != null && !params.copy(remarks = "").isDefault()

    suspend fun applyLut(
        bitmap: Bitmap,
        lutConfig: LutConfig?,
        colorRecipeParams: ColorRecipeParams?,
        lutMaskType: Int = 0,
        forDetailTiles: Boolean = false,
    ): Bitmap {
        if (lutConfig == null && !hasVisualAdjustments(colorRecipeParams)) {
            return bitmap
        }
        var rendered: Bitmap? = null
        try {
            return withContext(glDispatcher) {
                renderBitmapLut(bitmap, lutConfig, colorRecipeParams, lutMaskType, forDetailTiles)
                    .also { rendered = it }
            }
        } catch (cancellation: CancellationException) {
            if (forDetailTiles) rendered?.takeUnless { it === bitmap }?.recycle()
            throw cancellation
        }
    }

    private suspend fun renderBitmapLut(
        bitmap: Bitmap,
        lutConfig: LutConfig?,
        colorRecipeParams: ColorRecipeParams?,
        lutMaskType: Int,
        forDetailTiles: Boolean,
    ): Bitmap {
        currentCoroutineContext().ensureActive()
        if (!isInitialized && !initialize()) {
            check(!forDetailTiles) { "Unable to initialize detail tile LUT renderer" }
            return bitmap
        }

        // 提取色彩配方参数
        val halation = 0f
        val softLight = colorRecipeParams?.softLight ?: 0f

        // 锐度属于色彩配方，在完成 sRGB 调色后统一处理；不读取 RAW/元数据锐化值。
        val sharpening: Float = colorRecipeParams?.sharpness?.coerceIn(-1f, 1f) ?: 0f

        // 确保上下文激活
        val madeCurrent = EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
        if (forDetailTiles) {
            check(madeCurrent) { "Unable to activate detail tile EGL context: ${EGL14.eglGetError()}" }
            clearGlErrors()
            val linked = IntArray(1)
            GLES30.glGetProgramiv(shaderProgram, GLES30.GL_LINK_STATUS, linked, 0)
            check(linked[0] == GLES30.GL_TRUE && vertexBuffer != null &&
                texCoordBuffer != null && indexBuffer != null
            ) { "Detail tile LUT rendering program is unavailable" }
            check(bitmap.width.toLong() * bitmap.height * 4L <= Int.MAX_VALUE) {
                "Detail tile LUT readback exceeds the maximum buffer size"
            }
        }

        val width = bitmap.width
        val height = bitmap.height

        // 创建/更新帧缓冲
        setupFramebuffer(width, height, forDetailTiles)
        currentCoroutineContext().ensureActive()

        // 上传图片纹理
        uploadImageTexture(bitmap)
        if (forDetailTiles) checkGlError("upload detail tile bitmap", forDetailTiles = true)
        currentCoroutineContext().ensureActive()


        // 上传 LUT 纹理
        if (lutConfig != null) {
            uploadLutTexture(lutConfig)
            if (forDetailTiles) checkGlError("upload detail tile LUT", forDetailTiles = true)
        }

        val inputTexId = imageTextureId
        val renderColorSpace = bitmap.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB)

        // HDF 光晕效果预处理
        if (halation > 0f) {
            renderHDFBlur(inputTexId, width, height, halation)
            currentCoroutineContext().ensureActive()
        }
        if (softLight > 0f) {
            renderSoftLightBlur(inputTexId, width, height, forDetailTiles)
            currentCoroutineContext().ensureActive()
        }

        // 执行渲染
        return performRender(
            width, height,
            inputTexId,
            renderColorSpace,
            lutConfig,
            colorRecipeParams,
            sharpening,
            lutMaskType,
            forDetailTiles = forDetailTiles,
        )
    }

    suspend fun applyLutStack(
        bitmap: Bitmap,
        baselineLayer: LutRenderLayer?,
        creativeLayer: LutRenderLayer?,
        forDetailTiles: Boolean = false,
    ): Bitmap {
        val activeBaseline = baselineLayer?.takeIf {
            it.lutConfig != null || hasVisualAdjustments(it.colorRecipeParams)
        }
        val activeCreative = creativeLayer?.takeIf {
            it.lutConfig != null || hasVisualAdjustments(it.colorRecipeParams)
        }
        if (activeBaseline == null && activeCreative == null) return bitmap
        return when {
            activeBaseline != null && activeCreative != null -> {
                val baseBitmap = applyLut(
                    bitmap = bitmap,
                    lutConfig = activeBaseline.lutConfig,
                    colorRecipeParams = activeBaseline.colorRecipeParams,
                    forDetailTiles = forDetailTiles,
                )
                var result: Bitmap? = null
                try {
                    applyLut(
                        bitmap = baseBitmap,
                        lutConfig = activeCreative.lutConfig,
                        colorRecipeParams = activeCreative.colorRecipeParams,
                        forDetailTiles = forDetailTiles,
                    ).also { result = it }
                } finally {
                    if (forDetailTiles && baseBitmap !== bitmap && baseBitmap !== result) baseBitmap.recycle()
                }
            }
            activeBaseline != null -> applyLut(
                bitmap = bitmap,
                lutConfig = activeBaseline.lutConfig,
                colorRecipeParams = activeBaseline.colorRecipeParams,
                forDetailTiles = forDetailTiles,
            )
            else -> applyLut(
                bitmap = bitmap,
                lutConfig = activeCreative!!.lutConfig,
                colorRecipeParams = activeCreative.colorRecipeParams,
                forDetailTiles = forDetailTiles,
            )
        }
    }

    /** HDR looks take and return linear extended sRGB. The caller retains ownership of [bitmap]. */
    internal suspend fun applyHdrLutStack(
        bitmap: Bitmap,
        baselineLayer: LutRenderLayer?,
        creativeLayer: LutRenderLayer?,
    ): Bitmap {
        val layers = hdrLutLayers(baselineLayer, creativeLayer)
        if (layers.isEmpty()) return bitmap
        val linearSrgb = ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB)
        var output: Bitmap? = null
        try {
            return withHdrLutStackTexture(bitmap, layers) { texture ->
                hdrLutPass.read(texture, bitmap.width, bitmap.height, linearSrgb).also { output = it }
            }
        } catch (failure: Throwable) {
            output?.recycle()
            throw failure
        }
    }

    internal fun prepareHdrLutStack(
        baselineLayer: LutRenderLayer?,
        creativeLayer: LutRenderLayer?,
    ): HdrLutStack? {
        val layers = hdrLutLayers(baselineLayer, creativeLayer)
        return if (layers.isEmpty()) null else HdrLutStack(this, layers)
    }

    private fun hdrLutLayers(baselineLayer: LutRenderLayer?, creativeLayer: LutRenderLayer?): List<LutRenderLayer> =
        listOfNotNull(baselineLayer, creativeLayer).filter { HdrLutRenderPass.hasEffect(it) }

    /** Runs [consume] with a linear extended sRGB texture valid only during the callback. */
    internal suspend fun <T> withHdrLutStackTexture(
        bitmap: Bitmap,
        layers: List<LutRenderLayer>,
        consume: (Int) -> T,
    ): T {
        val linearSrgb = ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB)
        require(!bitmap.isRecycled && bitmap.config == Bitmap.Config.RGBA_F16 &&
            bitmap.colorSpace?.id == linearSrgb.id) { "HDR LUT requires linear extended sRGB RGBA_F16" }

        return withContext(glDispatcher) {
            currentCoroutineContext().ensureActive()
            check(!isReleased && initialize()) { "Cannot initialize HDR LUT renderer" }
            check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                "Cannot activate HDR LUT renderer"
            }
            var source = hdrLutPass.upload(bitmap)
            var sourcePeak = 0
            val output = try {
                sourcePeak = hdrLutPass.reducePeak(source, bitmap.width, bitmap.height)
                for (layer in layers) {
                    currentCoroutineContext().ensureActive()
                    val next = hdrLutPass.render(
                        source, bitmap.width, bitmap.height, layer,
                        bindLut = { config ->
                            uploadLutTexture(config)
                            lutTextureId
                        },
                    ) { anchor, recipe ->
                        setupFramebuffer(bitmap.width, bitmap.height, forDetailTiles = true)
                        if (recipe.softLight > 0f) renderSoftLightBlur(anchor, bitmap.width, bitmap.height, true)
                        performRenderToTexture(
                            bitmap.width, bitmap.height, anchor,
                            ColorSpace.get(ColorSpace.Named.SRGB), null, recipe,
                            recipe.sharpness.coerceIn(-1f, 1f), 0,
                            forDetailTiles = true,
                        ).textureId
                    }
                    MgcGlesSurfaces.deleteTextures(source)
                    source = next
                }
                currentCoroutineContext().ensureActive()
                hdrLutPass.compressChroma(source, sourcePeak, bitmap.width, bitmap.height)
            } finally {
                MgcGlesSurfaces.deleteTextures(sourcePeak, source)
            }
            try {
                currentCoroutineContext().ensureActive()
                consume(output)
            } finally {
                MgcGlesSurfaces.deleteTextures(output)
            }
        }
    }

    /**
     * Applies the complete LUT stack and emits its pixel-aligned linear-light luminance ratio as
     * an RGBA_F16 sidecar. The sidecar is context-independent and can be consumed by the later HDR
     * gainmap EGL context without retaining the full pre-LUT SDR bitmap.
     */
    suspend fun applyLutStackWithLuminanceGain(
        bitmap: Bitmap,
        baselineLayer: LutRenderLayer?,
        creativeLayer: LutRenderLayer?,
        luminanceGainDownsample: Int = 1,
        forDetailTiles: Boolean = false,
    ): LutStackRenderResult {
        var ownedRender: Bitmap? = null
        var ownedGainMap: Bitmap? = null
        try {
            return withContext(glDispatcher) {
                val startNs = System.nanoTime()
                val rendered = applyLutStack(bitmap, baselineLayer, creativeLayer, forDetailTiles)
                if (rendered !== bitmap) ownedRender = rendered
                val stackMs = (System.nanoTime() - startNs) / 1_000_000L
                val luminanceGainMap = if (!bitmap.colorSpace.isEncodedSrgbFamily() ||
                    !rendered.colorSpace.isEncodedSrgbFamily()
                ) {
                    PLog.e(
                        TAG,
                        "LUT luminance sidecar requires encoded sRGB input/output: " +
                            "before=${bitmap.colorSpace}, after=${rendered.colorSpace}"
                    )
                    null
                } else {
                    currentCoroutineContext().ensureActive()
                    if (!isInitialized || lutLuminanceGainProgram == 0) {
                        check(!forDetailTiles) { "LUT luminance sidecar program is unavailable" }
                        PLog.e(TAG, "Cannot create LUT luminance sidecar: GL program unavailable")
                        null
                    } else {
                        // A second layer replaces imageTextureId with the first layer's output.
                        val hasBaseline = baselineLayer?.lutConfig != null || baselineLayer?.colorRecipeParams != null
                        val hasCreative = creativeLayer?.lutConfig != null || creativeLayer?.colorRecipeParams != null
                        val preLutTexture = if (rendered !== bitmap && !(hasBaseline && hasCreative)) {
                            imageTextureId
                        } else {
                            0
                        }
                        createLutLuminanceGainMap(bitmap, rendered, luminanceGainDownsample, preLutTexture, forDetailTiles)
                            .also { check(!forDetailTiles || it != null) { "Unable to create detail tile luminance sidecar" } }
                    }
                }
                ownedGainMap = luminanceGainMap
                PLog.d(TAG, "LUT stack with luminance gain size=${bitmap.width}x${bitmap.height} " +
                    "stackMs=$stackMs totalMs=${(System.nanoTime() - startNs) / 1_000_000L}")
                LutStackRenderResult(rendered, luminanceGainMap)
            }
        } catch (failure: Throwable) {
            if (forDetailTiles) {
                ownedRender?.recycle()
                ownedGainMap?.recycle()
            }
            throw failure
        }
    }

    private fun createLutLuminanceGainMap(
        beforeLut: Bitmap,
        afterLut: Bitmap,
        downsample: Int,
        preLutTexture: Int,
        forDetailTiles: Boolean,
    ): Bitmap? {
        if (beforeLut.width != afterLut.width || beforeLut.height != afterLut.height ||
            beforeLut.width <= 0 || beforeLut.height <= 0
        ) {
            PLog.e(
                TAG,
                "LUT luminance sidecar inputs are not aligned: " +
                    "before=${beforeLut.width}x${beforeLut.height}, " +
                    "after=${afterLut.width}x${afterLut.height}"
            )
            return null
        }
        val madeCurrent = EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
        if (forDetailTiles) {
            check(madeCurrent) { "Unable to activate tile luminance EGL context: ${EGL14.eglGetError()}" }
        }
        val safeDownsample = downsample.coerceAtLeast(1)
        val outputWidth = ((beforeLut.width + safeDownsample - 1) / safeDownsample).coerceAtLeast(1)
        val outputHeight = ((beforeLut.height + safeDownsample - 1) / safeDownsample).coerceAtLeast(1)

        val textures = IntArray(if (preLutTexture == 0) 3 else 2)
        val framebuffers = IntArray(1)
        GLES30.glGenTextures(textures.size, textures, 0)
        GLES30.glGenFramebuffers(1, framebuffers, 0)
        try {
            val uploadsStartNs = System.nanoTime()
            val beforeTexture = if (preLutTexture != 0) {
                preLutTexture
            } else {
                textures[2].also { uploadBitmapTexture(it, beforeLut) }
            }
            val afterTexture = textures[0]
            uploadBitmapTexture(afterTexture, afterLut)
            val uploadsMs = (System.nanoTime() - uploadsStartNs) / 1_000_000L

            val luminanceTexture = textures[1]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, luminanceTexture)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                GLES30.GL_RGBA16F,
                outputWidth,
                outputHeight,
                0,
                GLES30.GL_RGBA,
                GLES30.GL_HALF_FLOAT,
                null,
            )
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffers[0])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER,
                GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D,
                luminanceTexture,
                0,
            )
            val framebufferStatus = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
            if (forDetailTiles) {
                checkGlError("allocate detail tile luminance sidecar", forDetailTiles = true)
                check(framebuffers[0] != 0 && textures.none { it == 0 }) {
                    "Unable to allocate detail tile luminance sidecar targets"
                }
            }
            if (framebufferStatus != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                PLog.e(TAG, "LUT luminance sidecar framebuffer incomplete: $framebufferStatus")
                return null
            }

            GLES30.glViewport(0, 0, outputWidth, outputHeight)
            GLES30.glUseProgram(lutLuminanceGainProgram)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, beforeTexture)
            GLES30.glUniform1i(
                GLES30.glGetUniformLocation(lutLuminanceGainProgram, "uBeforeLutTexture"),
                0,
            )
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, afterTexture)
            GLES30.glUniform1i(
                GLES30.glGetUniformLocation(lutLuminanceGainProgram, "uAfterLutTexture"),
                1,
            )
            GLES30.glUniform1f(
                GLES30.glGetUniformLocation(lutLuminanceGainProgram, "uOffset"),
                LUT_LUMINANCE_OFFSET,
            )
            drawQuad(lutLuminanceGainProgram)
            checkGlError("renderLutLuminanceGainMap", forDetailTiles)

            val byteCount = outputWidth.toLong() * outputHeight.toLong() * 8L
            val readback = LargeDirectBuffer.allocate(byteCount, "LUT luminance gain RGBA16F")
                ?: return null
            try {
                val readStartNs = System.nanoTime()
                GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 4)
                GLES30.glReadPixels(
                    0,
                    0,
                    outputWidth,
                    outputHeight,
                    GLES30.GL_RGBA,
                    GLES30.GL_HALF_FLOAT,
                    readback,
                )
                checkGlError("readLutLuminanceGainMap", forDetailTiles)
                val readSyncMs = (System.nanoTime() - readStartNs) / 1_000_000L
                readback.position(0)
                return Bitmap.createBitmap(
                    outputWidth,
                    outputHeight,
                    Bitmap.Config.RGBA_F16,
                    true,
                    ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB),
                ).also {
                    it.copyPixelsFromBuffer(readback)
                    PLog.d(TAG, "LUT luminance gain timing size=${outputWidth}x$outputHeight " +
                        "reusedInput=${preLutTexture != 0} uploadsMs=$uploadsMs readSyncMs=$readSyncMs " +
                        "readAndBitmapMs=${(System.nanoTime() - readStartNs) / 1_000_000L}")
                }
            } finally {
                LargeDirectBuffer.free(readback)
            }
        } finally {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glDeleteFramebuffers(1, framebuffers, 0)
            GLES30.glDeleteTextures(textures.size, textures, 0)
        }
    }

    private fun uploadBitmapTexture(textureId: Int, bitmap: Bitmap) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        val uploadBitmap = bitmap.asGlUploadCompatibleBitmap()
        try {
            android.opengl.GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, uploadBitmap, 0)
        } finally {
            if (uploadBitmap !== bitmap) uploadBitmap.recycle()
        }
    }

    suspend fun applyChromaDenoise(bitmap: Bitmap, strength: Float, sensorIso: Int?): Bitmap =
        applyBitmapDenoise(bitmap, 0f, strength, sensorIso)

    /**
     * Bitmap 降噪（不含 LUT/配方）：MGC 亮度/色度降噪，两个强度都为 0 时原样返回。
     * [sensorIso] 为拍摄 ISO（元数据/EXIF），选择对应的噪声模型；未知时为 null。
     */
    suspend fun applyBitmapDenoise(
        bitmap: Bitmap,
        lumaStrength: Float,
        chromaStrength: Float,
        sensorIso: Int?,
    ): Bitmap = withContext(glDispatcher) {
        currentCoroutineContext().ensureActive()
        val luma = DenoiseStrength.clamp(lumaStrength)
        val chroma = DenoiseStrength.clamp(chromaStrength)
        if (luma <= 0f && chroma <= 0f) return@withContext bitmap
        if (!isInitialized) {
            if (!initialize()) {
                return@withContext bitmap
            }
        }

        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
        val width = bitmap.width
        val height = bitmap.height

        setupFramebuffer(width, height)
        uploadImageTexture(bitmap)

        val denoisedTexId = renderBitmapDenoise(width, height, luma, chroma, sensorIso)
        performRender(
            width = width,
            height = height,
            inputTextureId = denoisedTexId,
            inputColorSpace = bitmap.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB),
            lutConfig = null,
            colorRecipeParams = null,
            sharpening = 0f,
            lutMaskType = 0
        )
    }

    /**
     * 释放当前编辑页实时预览占用的 EGLWindowSurface（TextureView 销毁时调用）
     */
    suspend fun detachLivePreviewSurface(surfaceTexture: SurfaceTexture? = null) {
        if (isReleased) return
        withContext(glDispatcher) {
            if (!isInitialized) return@withContext
            if (surfaceTexture != null && liveSurfaceTexture !== surfaceTexture) return@withContext
            releaseLiveWindowSurface()
        }
    }

    /**
     * 释放编辑页实时预览缓存的源纹理与基准层显存纹理（退出编辑页时调用）
     */
    suspend fun releaseLivePreviewResources() {
        if (isReleased) return
        withContext(glDispatcher) {
            if (!isInitialized) return@withContext
            EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
            releaseLiveWindowSurface()
            releaseLivePreviewTextures()
        }
    }

    /**
     * 将编辑底图上传到常驻 GPU 纹理；相同 [sourceKey] 直接命中显存，零重复上传。
     */
    suspend fun uploadLivePreviewSource(
        sourceKey: String,
        bitmap: Bitmap,
    ): Boolean {
        if (isReleased || bitmap.isRecycled) return false
        return withContext(glDispatcher) {
            if (!isInitialized && !initialize()) return@withContext false
            if (!supportsWindowSurface) return@withContext false
            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                return@withContext false
            }
            if (liveSourceTextureId != 0 &&
                liveSourceKey == sourceKey &&
                liveSourceWidth == bitmap.width &&
                liveSourceHeight == bitmap.height
            ) {
                return@withContext true
            }
            if (liveSourceTextureId == 0) {
                val ids = IntArray(1)
                GLES30.glGenTextures(1, ids, 0)
                liveSourceTextureId = ids[0]
            }
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            uploadBitmapTexture(liveSourceTextureId, bitmap)
            liveSourceWidth = bitmap.width
            liveSourceHeight = bitmap.height
            liveSourceColorSpace = bitmap.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB)
            liveSourceKey = sourceKey
            liveBaselineCacheKey = null
            true
        }
    }

    /**
     * 检查当前常驻 GPU 边框层是否已匹配目标 [overlayKey]，命中时可直接跳过重复渲染与上传。
     */
    suspend fun hasLivePreviewFrameOverlay(overlayKey: String): Boolean {
        if (isReleased) return false
        return withContext(glDispatcher) {
            liveFrameOverlayTextureId != 0 &&
                liveFrameOverlayKey == overlayKey &&
                liveFrameOverlayWidth > 0 &&
                liveFrameOverlayHeight > 0
        }
    }

    /**
     * 将带透明照片窗口的边框层上传到常驻 GPU 纹理，供实时直出单 Pass 合成。
     */
    suspend fun uploadLivePreviewFrameOverlay(
        overlayKey: String,
        overlayBitmap: Bitmap,
        photoRectNormalized: RectF,
    ): Boolean {
        if (isReleased || overlayBitmap.isRecycled) return false
        val rectCopy = RectF(photoRectNormalized)
        return withContext(glDispatcher) {
            if (!isInitialized && !initialize()) return@withContext false
            if (!supportsWindowSurface) return@withContext false
            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                return@withContext false
            }
            if (liveFrameOverlayTextureId != 0 &&
                liveFrameOverlayKey == overlayKey &&
                liveFrameOverlayWidth == overlayBitmap.width &&
                liveFrameOverlayHeight == overlayBitmap.height
            ) {
                liveFramePhotoRect = rectCopy
                return@withContext true
            }
            if (liveFrameOverlayTextureId == 0) {
                val ids = IntArray(1)
                GLES30.glGenTextures(1, ids, 0)
                liveFrameOverlayTextureId = ids[0]
            }
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            uploadBitmapTexture(liveFrameOverlayTextureId, overlayBitmap)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            liveFrameOverlayWidth = overlayBitmap.width
            liveFrameOverlayHeight = overlayBitmap.height
            liveFramePhotoRect = rectCopy
            liveFrameOverlayKey = overlayKey
            true
        }
    }

    /**
     * 清除当前编辑页实时预览的边框层纹理状态。
     */
    suspend fun clearLivePreviewFrameOverlay() {
        if (isReleased) return
        withContext(glDispatcher) {
            if (!isInitialized) return@withContext
            EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
            releaseLiveFrameOverlayTarget()
        }
    }

    /**
     * 编辑页 60fps GPU 实时直出渲染：
     * - 零磁盘解码、零源图重传、零 3D LUT 重传、零 glReadPixels
     * - 直接通过 EGLWindowSurface + eglSwapBuffers 上屏到 TextureView
     * - 支持带边框透明窗口层的单 Pass 实时合成
     */
    suspend fun renderLivePreviewToSurface(
        surfaceTexture: SurfaceTexture,
        surfaceWidth: Int,
        surfaceHeight: Int,
        sourceKey: String,
        baselineLayer: LutRenderLayer?,
        creativeLayer: LutRenderLayer?,
        geometry: LivePreviewGeometry,
        frameOverlayKey: String? = null,
        showOrigin: Boolean = false,
    ): Boolean {
        if (isReleased || surfaceWidth <= 0 || surfaceHeight <= 0) return false
        return withContext(glDispatcher) {
            currentCoroutineContext().ensureActive()
            if (!isInitialized && !initialize()) return@withContext false
            if (!supportsWindowSurface) return@withContext false
            if (liveSourceTextureId == 0 || liveSourceKey != sourceKey || liveSourceWidth <= 0 || liveSourceHeight <= 0) {
                return@withContext false
            }
            val hasFrameOverlay = frameOverlayKey != null
            if (hasFrameOverlay && (
                    liveFrameOverlayTextureId == 0 ||
                        liveFrameOverlayKey != frameOverlayKey ||
                        liveFrameOverlayWidth <= 0 ||
                        liveFrameOverlayHeight <= 0
                    )
            ) {
                return@withContext false
            }
            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                return@withContext false
            }
            if (!ensureLiveWindowSurface(surfaceTexture)) return@withContext false
            if (!ensureLiveBlitProgram()) return@withContext false

            val srcW = liveSourceWidth
            val srcH = liveSourceHeight
            val colorSpace = liveSourceColorSpace

            val finalTextureId = if (showOrigin) {
                liveSourceTextureId
            } else {
                renderLiveLutStackToTexture(
                    srcW = srcW,
                    srcH = srcH,
                    colorSpace = colorSpace,
                    baselineLayer = baselineLayer,
                    creativeLayer = creativeLayer,
                )
            }

            val windowMadeCurrent = EGL14.eglMakeCurrent(
                eglDisplay,
                liveWindowSurface,
                liveWindowSurface,
                eglContext
            )
            if (!windowMadeCurrent) {
                PLog.w(TAG, "Failed to bind live preview window surface: ${EGL14.eglGetError()}")
                releaseLiveWindowSurface()
                EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
                return@withContext false
            }

            try {
                blitTextureToWindowSurface(
                    textureId = finalTextureId,
                    srcWidth = srcW,
                    srcHeight = srcH,
                    surfaceWidth = surfaceWidth,
                    surfaceHeight = surfaceHeight,
                    geometry = geometry,
                    hasFrameOverlay = hasFrameOverlay,
                )
                val swapped = EGL14.eglSwapBuffers(eglDisplay, liveWindowSurface)
                if (!swapped) {
                    PLog.w(TAG, "Live preview eglSwapBuffers failed: ${EGL14.eglGetError()}")
                    releaseLiveWindowSurface()
                    return@withContext false
                }
                true
            } finally {
                EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
            }
        }
    }

    private fun renderLiveLutStackToTexture(
        srcW: Int,
        srcH: Int,
        colorSpace: ColorSpace,
        baselineLayer: LutRenderLayer?,
        creativeLayer: LutRenderLayer?,
    ): Int {
        val hasBaseline = baselineLayer != null &&
            (baselineLayer.lutConfig != null || (baselineLayer.colorRecipeParams != null && !baselineLayer.colorRecipeParams.isDefault()))
        val hasCreative = creativeLayer != null &&
            (creativeLayer.lutConfig != null || (creativeLayer.colorRecipeParams != null && !creativeLayer.colorRecipeParams.isDefault()))

        if (!hasBaseline && !hasCreative) {
            return liveSourceTextureId
        }

        setupFramebuffer(srcW, srcH, forDetailTiles = false)

        if (hasBaseline && hasCreative) {
            val baseKey = Triple(liveSourceKey, baselineLayer.lutConfig, baselineLayer.colorRecipeParams)
            if (liveBaselineTextureId == 0 ||
                liveBaselineWidth != srcW ||
                liveBaselineHeight != srcH ||
                liveBaselineCacheKey != baseKey
            ) {
                val baseOut = renderLayerToTexture(
                    inputTexId = liveSourceTextureId,
                    width = srcW,
                    height = srcH,
                    colorSpace = colorSpace,
                    layer = baselineLayer,
                )
                ensureLiveBaselineTarget(srcW, srcH)
                GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, baseOut.framebufferId)
                GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, liveBaselineFboId)
                GLES30.glBlitFramebuffer(
                    0, 0, srcW, srcH,
                    0, 0, srcW, srcH,
                    GLES30.GL_COLOR_BUFFER_BIT,
                    GLES30.GL_NEAREST,
                )
                GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0)
                GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, 0)
                liveBaselineCacheKey = baseKey
            }
            return renderLayerToTexture(
                inputTexId = liveBaselineTextureId,
                width = srcW,
                height = srcH,
                colorSpace = colorSpace,
                layer = creativeLayer,
            ).textureId
        }

        val activeLayer = if (hasBaseline) baselineLayer else creativeLayer!!
        return renderLayerToTexture(
            inputTexId = liveSourceTextureId,
            width = srcW,
            height = srcH,
            colorSpace = colorSpace,
            layer = activeLayer,
        ).textureId
    }

    private fun renderLayerToTexture(
        inputTexId: Int,
        width: Int,
        height: Int,
        colorSpace: ColorSpace,
        layer: LutRenderLayer,
    ): RenderedTextureTarget {
        val lutConfig = layer.lutConfig
        val recipe = layer.colorRecipeParams
        if (lutConfig != null) {
            uploadLutTexture(lutConfig)
        }
        val softLight = recipe?.softLight ?: 0f
        if (softLight > 0f) {
            renderSoftLightBlur(inputTexId, width, height, forDetailTiles = false)
        }
        val sharpening = recipe?.sharpness?.coerceIn(-1f, 1f) ?: 0f
        return performRenderToTexture(
            width = width,
            height = height,
            inputTextureId = inputTexId,
            inputColorSpace = colorSpace,
            lutConfig = lutConfig,
            colorRecipeParams = recipe,
            sharpening = sharpening,
            lutMaskType = 0,
            toneBaseOnly = false,
            forDetailTiles = false,
        )
    }

    private fun ensureLiveWindowSurface(surfaceTexture: SurfaceTexture): Boolean {
        if (liveWindowSurface != EGL14.EGL_NO_SURFACE && liveSurfaceTexture === surfaceTexture) {
            return true
        }
        releaseLiveWindowSurface()
        val config = eglConfig ?: return false
        val surface = EGL14.eglCreateWindowSurface(
            eglDisplay,
            config,
            surfaceTexture,
            intArrayOf(EGL14.EGL_NONE),
            0,
        )
        if (surface == EGL14.EGL_NO_SURFACE) {
            PLog.e(TAG, "Unable to create live preview EGLWindowSurface: ${EGL14.eglGetError()}")
            return false
        }
        liveWindowSurface = surface
        liveSurfaceTexture = surfaceTexture
        return true
    }

    private fun ensureLiveBaselineTarget(width: Int, height: Int) {
        if (liveBaselineTextureId != 0 &&
            liveBaselineFboId != 0 &&
            liveBaselineWidth == width &&
            liveBaselineHeight == height
        ) {
            return
        }
        releaseLiveBaselineTarget()
        val texIds = IntArray(1)
        val fboIds = IntArray(1)
        GLES30.glGenTextures(1, texIds, 0)
        GLES30.glGenFramebuffers(1, fboIds, 0)
        liveBaselineTextureId = texIds[0]
        liveBaselineFboId = fboIds[0]

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, liveBaselineTextureId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, width, height, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, liveBaselineFboId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, liveBaselineTextureId, 0
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        liveBaselineWidth = width
        liveBaselineHeight = height
    }

    private fun ensureLiveBlitProgram(): Boolean {
        if (liveBlitProgram != 0) return true
        val vs = """#version 300 es
in vec4 aPosition;
uniform vec2 uSurfaceSize;
uniform vec2 uBoundsOrigin;
uniform vec2 uBoundsSize;
out vec2 vOutUv;
void main() {
    gl_Position = vec4(aPosition.xy, 0.0, 1.0);
    vec2 screenPos = vec2(
        (aPosition.x + 1.0) * 0.5 * uSurfaceSize.x,
        (1.0 - aPosition.y) * 0.5 * uSurfaceSize.y
    );
    vOutUv = (screenPos - uBoundsOrigin) / uBoundsSize;
}
"""
        val fs = """#version 300 es
precision highp float;
precision highp int;
in vec2 vOutUv;
out vec4 fragColor;
uniform highp sampler2D uTexture;
uniform highp sampler2D uFrameOverlayTexture;
uniform vec2 uPhotoRectOrigin;
uniform vec2 uPhotoRectSize;
uniform int uHasFrameOverlay;
uniform vec2 uCropOrigin;
uniform vec2 uCropSize;
uniform vec2 uExpSize;
uniform vec2 uSrcSize;
uniform vec2 uStraightenCosSin;
uniform float uMirrorX;
uniform int uRotStep;
void main() {
    if (vOutUv.x < 0.0 || vOutUv.x > 1.0 || vOutUv.y < 0.0 || vOutUv.y > 1.0) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }
    vec2 photoUv = (vOutUv - uPhotoRectOrigin) / uPhotoRectSize;
    vec4 photoColor = vec4(0.0, 0.0, 0.0, 1.0);
    if (photoUv.x >= 0.0 && photoUv.x <= 1.0 && photoUv.y >= 0.0 && photoUv.y <= 1.0) {
        vec2 expCoord = (uCropOrigin + photoUv * uCropSize - 0.5) * uExpSize;
        vec2 mirrored = vec2(
            expCoord.x * uStraightenCosSin.x + expCoord.y * uStraightenCosSin.y,
            -expCoord.x * uStraightenCosSin.y + expCoord.y * uStraightenCosSin.x
        );
        vec2 rotated = vec2(mirrored.x * uMirrorX, mirrored.y);
        vec2 srcCentered;
        if (uRotStep == 1) {
            srcCentered = vec2(rotated.y, -rotated.x);
        } else if (uRotStep == 2) {
            srcCentered = vec2(-rotated.x, -rotated.y);
        } else if (uRotStep == 3) {
            srcCentered = vec2(-rotated.y, rotated.x);
        } else {
            srcCentered = rotated;
        }
        vec2 srcUv = srcCentered / uSrcSize + 0.5;
        if (srcUv.x >= 0.0 && srcUv.x <= 1.0 && srcUv.y >= 0.0 && srcUv.y <= 1.0) {
            photoColor = texture(uTexture, srcUv);
        }
    }
    if (uHasFrameOverlay != 0) {
        vec4 overlay = texture(uFrameOverlayTexture, vOutUv);
        fragColor = vec4(overlay.rgb + photoColor.rgb * (1.0 - overlay.a), 1.0);
    } else {
        fragColor = photoColor;
    }
}
"""
        liveBlitProgram = createFragmentProgram(vs, fs, "livePreviewBlit")
        return liveBlitProgram != 0
    }

    private fun ensureLiveFramePlaceholderTexture(): Int {
        if (liveFramePlaceholderTextureId != 0) return liveFramePlaceholderTextureId
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        liveFramePlaceholderTextureId = ids[0]
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, liveFramePlaceholderTextureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        val transparentPixel = ByteBuffer.allocateDirect(4).apply {
            put(0)
            put(0)
            put(0)
            put(0)
            position(0)
        }
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA,
            1,
            1,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            transparentPixel,
        )
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        return liveFramePlaceholderTextureId
    }

    private fun blitTextureToWindowSurface(
        textureId: Int,
        srcWidth: Int,
        srcHeight: Int,
        surfaceWidth: Int,
        surfaceHeight: Int,
        geometry: LivePreviewGeometry,
        hasFrameOverlay: Boolean,
    ) {
        val queriedSize = IntArray(2)
        val eglW = if (EGL14.eglQuerySurface(eglDisplay, liveWindowSurface, EGL14.EGL_WIDTH, queriedSize, 0) &&
            queriedSize[0] > 0
        ) queriedSize[0] else surfaceWidth
        val eglH = if (EGL14.eglQuerySurface(eglDisplay, liveWindowSurface, EGL14.EGL_HEIGHT, queriedSize, 1) &&
            queriedSize[1] > 0
        ) queriedSize[1] else surfaceHeight

        val rot = PostEditGeometry.normalizeRotation(geometry.rotationDegrees)
        val rotStep = (rot / 90) % 4
        val (rotW, rotH) = PostEditGeometry.rotatedDimensions(srcWidth, srcHeight, rot)
        val straighten = PostEditGeometry.normalizeStraightenDegrees(geometry.straightenDegrees)
        val (expW, expH) = PostEditGeometry.straightenedDimensions(rotW, rotH, straighten)

        val cropL = geometry.cropLeft.coerceIn(0f, 1f)
        val cropT = geometry.cropTop.coerceIn(0f, 1f)
        val cropR = geometry.cropRight.coerceIn((cropL + 0.001f).coerceAtMost(1f), 1f)
        val cropB = geometry.cropBottom.coerceIn((cropT + 0.001f).coerceAtMost(1f), 1f)
        val cropW = ((cropR - cropL) * expW).coerceAtLeast(1f)
        val cropH = ((cropB - cropT) * expH).coerceAtLeast(1f)

        val displayAspect = if (hasFrameOverlay && liveFrameOverlayWidth > 0 && liveFrameOverlayHeight > 0) {
            liveFrameOverlayWidth.toFloat() / liveFrameOverlayHeight.toFloat()
        } else {
            cropW / cropH
        }
        val targetWf = eglW.toFloat().coerceAtLeast(1f)
        val targetHf = eglH.toFloat().coerceAtLeast(1f)
        val viewAspect = targetWf / targetHf
        val hasValidBounds = geometry.viewportLeft.isFinite() &&
            geometry.viewportTop.isFinite() &&
            geometry.viewportRight.isFinite() &&
            geometry.viewportBottom.isFinite() &&
            geometry.viewportRight > geometry.viewportLeft + 1f &&
            geometry.viewportBottom > geometry.viewportTop + 1f
        val boundsMatchAspect = if (hasValidBounds) {
            val boundsAspect = (geometry.viewportRight - geometry.viewportLeft) /
                (geometry.viewportBottom - geometry.viewportTop)
            kotlin.math.abs(boundsAspect - displayAspect) / displayAspect.coerceAtLeast(0.01f) < 0.05f
        } else {
            false
        }

        val boundsOriginX: Float
        val boundsOriginY: Float
        val boundsSizeX: Float
        val boundsSizeY: Float
        if (boundsMatchAspect) {
            val refW = geometry.viewportWidth.takeIf { it.isFinite() && it > 1f }
                ?: surfaceWidth.toFloat().coerceAtLeast(1f)
            val refH = geometry.viewportHeight.takeIf { it.isFinite() && it > 1f }
                ?: surfaceHeight.toFloat().coerceAtLeast(1f)
            val scaleX = targetWf / refW
            val scaleY = targetHf / refH
            boundsOriginX = geometry.viewportLeft * scaleX
            boundsOriginY = geometry.viewportTop * scaleY
            boundsSizeX = ((geometry.viewportRight - geometry.viewportLeft) * scaleX).coerceAtLeast(1f)
            boundsSizeY = ((geometry.viewportBottom - geometry.viewportTop) * scaleY).coerceAtLeast(1f)
        } else if (displayAspect > viewAspect) {
            val fitH = (targetWf / displayAspect).coerceAtLeast(1f)
            boundsOriginX = 0f
            boundsOriginY = (targetHf - fitH) * 0.5f
            boundsSizeX = targetWf
            boundsSizeY = fitH
        } else {
            val fitW = (targetHf * displayAspect).coerceAtLeast(1f)
            boundsOriginX = (targetWf - fitW) * 0.5f
            boundsOriginY = 0f
            boundsSizeX = fitW
            boundsSizeY = targetHf
        }

        val rad = Math.toRadians(straighten.toDouble())
        val cosS = cos(rad).toFloat()
        val sinS = sin(rad).toFloat()
        val photoRectOriginX = if (hasFrameOverlay) liveFramePhotoRect.left else 0f
        val photoRectOriginY = if (hasFrameOverlay) liveFramePhotoRect.top else 0f
        val photoRectSizeX = if (hasFrameOverlay) liveFramePhotoRect.width().coerceAtLeast(0.0001f) else 1f
        val photoRectSizeY = if (hasFrameOverlay) liveFramePhotoRect.height().coerceAtLeast(0.0001f) else 1f

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, eglW, eglH)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)

        GLES30.glUseProgram(liveBlitProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(liveBlitProgram, "uTexture"), 0)

        val overlayTextureId = if (hasFrameOverlay) {
            liveFrameOverlayTextureId
        } else {
            ensureLiveFramePlaceholderTexture()
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, overlayTextureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(liveBlitProgram, "uFrameOverlayTexture"), 1)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(liveBlitProgram, "uPhotoRectOrigin"), photoRectOriginX, photoRectOriginY)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(liveBlitProgram, "uPhotoRectSize"), photoRectSizeX, photoRectSizeY)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(liveBlitProgram, "uHasFrameOverlay"), if (hasFrameOverlay) 1 else 0)

        GLES30.glUniform2f(GLES30.glGetUniformLocation(liveBlitProgram, "uSurfaceSize"), targetWf, targetHf)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(liveBlitProgram, "uBoundsOrigin"), boundsOriginX, boundsOriginY)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(liveBlitProgram, "uBoundsSize"), boundsSizeX, boundsSizeY)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(liveBlitProgram, "uCropOrigin"), cropL, cropT)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(liveBlitProgram, "uCropSize"), cropR - cropL, cropB - cropT)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(liveBlitProgram, "uExpSize"), expW.toFloat(), expH.toFloat())
        GLES30.glUniform2f(GLES30.glGetUniformLocation(liveBlitProgram, "uSrcSize"), srcWidth.toFloat(), srcHeight.toFloat())
        GLES30.glUniform2f(GLES30.glGetUniformLocation(liveBlitProgram, "uStraightenCosSin"), cosS, sinS)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(liveBlitProgram, "uMirrorX"), if (geometry.mirrorHorizontal) -1f else 1f)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(liveBlitProgram, "uRotStep"), rotStep)

        val positionHandle = GLES30.glGetAttribLocation(liveBlitProgram, "aPosition")
        if (positionHandle >= 0) {
            vertexBuffer?.let {
                GLES30.glEnableVertexAttribArray(positionHandle)
                it.position(0)
                GLES30.glVertexAttribPointer(positionHandle, 2, GLES30.GL_FLOAT, false, 0, it)
            }
        }
        indexBuffer?.let {
            it.position(0)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, 6, GLES30.GL_UNSIGNED_SHORT, it)
        }
        if (positionHandle >= 0) GLES30.glDisableVertexAttribArray(positionHandle)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    private fun releaseLiveWindowSurface() {
        if (liveWindowSurface != EGL14.EGL_NO_SURFACE) {
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                if (eglSurface != EGL14.EGL_NO_SURFACE && eglContext != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
                }
                EGL14.eglDestroySurface(eglDisplay, liveWindowSurface)
            }
            liveWindowSurface = EGL14.EGL_NO_SURFACE
        }
        liveSurfaceTexture = null
    }

    private fun releaseLiveBaselineTarget() {
        if (liveBaselineFboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(liveBaselineFboId), 0)
            liveBaselineFboId = 0
        }
        if (liveBaselineTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(liveBaselineTextureId), 0)
            liveBaselineTextureId = 0
        }
        liveBaselineWidth = 0
        liveBaselineHeight = 0
        liveBaselineCacheKey = null
    }

    private fun releaseLiveFrameOverlayTarget() {
        if (liveFrameOverlayTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(liveFrameOverlayTextureId), 0)
            liveFrameOverlayTextureId = 0
        }
        liveFrameOverlayWidth = 0
        liveFrameOverlayHeight = 0
        liveFramePhotoRect = RectF(0f, 0f, 1f, 1f)
        liveFrameOverlayKey = null
    }

    private fun releaseLivePreviewTextures() {
        releaseLiveBaselineTarget()
        releaseLiveFrameOverlayTarget()
        if (liveFramePlaceholderTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(liveFramePlaceholderTextureId), 0)
            liveFramePlaceholderTextureId = 0
        }
        if (liveSourceTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(liveSourceTextureId), 0)
            liveSourceTextureId = 0
        }
        liveSourceWidth = 0
        liveSourceHeight = 0
        liveSourceKey = null
    }

    /**
     * 执行渲染操作（共享的渲染逻辑）
     */
    private fun performRender(
        width: Int,
        height: Int,
        inputTextureId: Int,
        inputColorSpace: ColorSpace,
        lutConfig: LutConfig?,
        colorRecipeParams: ColorRecipeParams?,
        sharpening: Float,
        lutMaskType: Int,
        toneBaseOnly: Boolean = false,
        forDetailTiles: Boolean = false,
    ): Bitmap {
        val target = performRenderToTexture(
            width = width,
            height = height,
            inputTextureId = inputTextureId,
            inputColorSpace = inputColorSpace,
            lutConfig = lutConfig,
            colorRecipeParams = colorRecipeParams,
            sharpening = sharpening,
            lutMaskType = lutMaskType,
            toneBaseOnly = toneBaseOnly,
            forDetailTiles = forDetailTiles,
        )
        if (toneBaseOnly) {
            return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.framebufferId)
        val pixelSize = width * height * 4
        val pixelBuffer = obtainReadbackBuffer(pixelSize)
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 4)
        GLES30.glReadPixels(
            0,
            0,
            width,
            height,
            GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            pixelBuffer
        )
        if (forDetailTiles) checkGlError("read detail tile bitmap", forDetailTiles = true)
        pixelBuffer.position(0)

        val tempBitmap = createBitmap(width, height, colorSpace = inputColorSpace)
        tempBitmap.copyPixelsFromBuffer(pixelBuffer)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return tempBitmap
    }

    /**
     * 将单层 LUT + 色彩配方 + 后处理渲染到 GPU 纹理，供离屏回读与编辑页实时直出共享。
     */
    private fun performRenderToTexture(
        width: Int,
        height: Int,
        inputTextureId: Int,
        inputColorSpace: ColorSpace,
        lutConfig: LutConfig?,
        colorRecipeParams: ColorRecipeParams?,
        sharpening: Float,
        lutMaskType: Int,
        toneBaseOnly: Boolean = false,
        forDetailTiles: Boolean = false,
    ): RenderedTextureTarget {
        val colorRecipeEnabled = colorRecipeParams != null && !colorRecipeParams.isDefault()
        val exposure = colorRecipeParams?.exposure ?: 0f
        val contrast = colorRecipeParams?.contrast ?: 1f
        val saturation = colorRecipeParams?.saturation ?: 1f
        val temperature = colorRecipeParams?.temperature ?: 0f
        val tint = colorRecipeParams?.tint ?: 0f
        val fade = colorRecipeParams?.fade ?: 0f
        val vibrance = colorRecipeParams?.color ?: 0f
        val highlights = colorRecipeParams?.highlights ?: 0f
        val shadows = colorRecipeParams?.shadows ?: 0f
        val filmGrain = colorRecipeParams?.filmGrain ?: 0f
        val vignette = colorRecipeParams?.vignette ?: 0f
        val flash = colorRecipeParams?.flash ?: 0f
        val bleachBypass = colorRecipeParams?.bleachBypass ?: 0f
        val clarity = colorRecipeParams?.clarity ?: 0f
        val bloom = colorRecipeParams?.bloom ?: 0f
        val halation = 0f
        val softLight = colorRecipeParams?.softLight ?: 0f
        val redHalation = colorRecipeParams?.redHalation ?: 0f
        val chromaticAberration = colorRecipeParams?.chromaticAberration ?: 0f
        val noise = colorRecipeParams?.noise ?: 0f
        val lowRes = colorRecipeParams?.lowRes ?: 0f
        val intensity = colorRecipeParams?.lutIntensity ?: 1f
        val lchAdjustments = ColorRecipeGl.lchAdjustments(colorRecipeParams)
        val primaryCalibrationMatrix = CameraRawCalibrationMatrix.build(colorRecipeParams)
        val program = shaderProgram
        val shadowsHighlightsActive = ShadowsHighlightsShader.isActive(highlights, shadows)
        val needsToneBase = !toneBaseOnly && shadowsHighlightsActive
        val toneBaseReady = needsToneBase && toneBase.prepare(width, height) && toneBase.bindLevel0()
        if (forDetailTiles && needsToneBase) {
            checkGlError("allocate detail tile tone base", forDetailTiles = true)
            check(toneBaseReady) { "Detail tile tone base targets are unavailable" }
        }
        if (toneBaseReady) {
            performRenderToTexture(
                width = width,
                height = height,
                inputTextureId = inputTextureId,
                inputColorSpace = inputColorSpace,
                lutConfig = lutConfig,
                colorRecipeParams = colorRecipeParams,
                sharpening = sharpening,
                lutMaskType = lutMaskType,
                toneBaseOnly = true,
                forDetailTiles = forDetailTiles,
            )
            if (forDetailTiles) {
                var draws = 0
                toneBase.buildLevels { levelProgram ->
                    drawQuad(levelProgram)
                    checkGlError("draw detail tile tone base", forDetailTiles = true)
                    draws++
                }
                // The base has one draw per reduction plus one for the luminance statistics.
                check(draws == ShadowsHighlightsShader.TONE_BASE_TEXTURE_UNITS.size) {
                    "Detail tile tone base did not produce its reductions and statistics"
                }
            } else {
                toneBase.buildLevels(::drawQuad)
            }
        }
        if (!toneBaseOnly) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebufferId)
            GLES30.glViewport(0, 0, width, height)
            // 绘制
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        }
        GLES30.glUseProgram(program)
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, "uToneBaseOnly"),
            if (toneBaseOnly) 1 else 0,
        )
        if (shadowsHighlightsActive) {
            if (toneBaseOnly) {
                toneBase.bindPlaceholders(program)
            } else {
                toneBase.bind(program)
            }
        }
        logInput.bind(GLES30.glGetUniformLocation(program, "uInverseAcr3Texture"), textureUnit = 7)

        // 设置纹理 uniform
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTextureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uImageTexture"), 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uLutTexture"), 1)

        // 设置 LUT 参数
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uLutSize"), lutConfig?.size?.toFloat() ?: 0f)
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(program, "uLutIntensity"),
            if (lutConfig != null) intensity else 0f
        )
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uLutEnabled"), if (lutConfig != null) 1 else 0)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uLutMaskType"), lutMaskType)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uLutCurve"), LutShaderMappings.transferCurveId(lutConfig?.curve))
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, "uLutColorSpace"),
            lutConfig?.colorSpace?.let(LutShaderMappings::colorSpaceId) ?: 0
        )

        val inputColorSpaceId = if (inputColorSpace == ColorSpace.get(ColorSpace.Named.DISPLAY_P3)) 1 else 0
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uInputColorSpace"), inputColorSpaceId)

        // 设置色彩配方参数
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, "uColorRecipeEnabled"),
            if (colorRecipeEnabled) 1 else 0
        )
        if (colorRecipeEnabled) {
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uExposure"), exposure)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uContrast"), contrast)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uSaturation"), saturation)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uTemperature"), temperature)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uTint"), tint)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uFade"), fade)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uVibrance"), vibrance)
            ShadowsHighlightsShader.bindUniforms(program, highlights, shadows)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uVignette"), vignette)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uFlash"), flash)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uBleachBypass"), bleachBypass)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uNoise"), noise)
            GLES30.glUniform1f(
                GLES30.glGetUniformLocation(program, "uNoiseSeed"),
                (System.currentTimeMillis() % 10000) / 1000f
            )
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uLowRes"), lowRes)
            GLES30.glUniform1f(
                GLES30.glGetUniformLocation(program, "uAspectRatio"),
                width.toFloat() / Math.max(1, height).toFloat()
            )
            GLES30.glUniform3f(
                GLES30.glGetUniformLocation(program, "uGradingHues"),
                colorRecipeParams.gradingShadowHue,
                colorRecipeParams.gradingMidtoneHue,
                colorRecipeParams.gradingHighlightHue
            )
            GLES30.glUniform3f(
                GLES30.glGetUniformLocation(program, "uGradingAmounts"),
                colorRecipeParams.gradingShadowAmount,
                colorRecipeParams.gradingMidtoneAmount,
                colorRecipeParams.gradingHighlightAmount
            )
            GLES30.glUniform3f(
                GLES30.glGetUniformLocation(program, "uGradingLuminances"),
                colorRecipeParams.gradingShadowLuminance,
                colorRecipeParams.gradingMidtoneLuminance,
                colorRecipeParams.gradingHighlightLuminance,
            )
            GLES30.glUniform1f(
                GLES30.glGetUniformLocation(program, "uGradingBalance"),
                colorRecipeParams.gradingBalance
            )
            GLES30.glUniform1f(
                GLES30.glGetUniformLocation(program, "uGradingBlending"),
                colorRecipeParams.gradingBlending
            )
            ColorRecipeGl.bindLchAdjustments(
                uLchHueAdjustmentsLoc,
                uLchChromaAdjustmentsLoc,
                uLchLightnessAdjustmentsLoc,
                lchAdjustments
            )
            GLES30.glUniformMatrix3fv(uPrimaryCalibrationMatrixLoc, 1, false, primaryCalibrationMatrix, 0)
        }

        // 设置曲线纹理（Unit 3）
        val masterPts = colorRecipeParams?.masterCurvePoints
        val redPts = colorRecipeParams?.redCurvePoints
        val greenPts = colorRecipeParams?.greenCurvePoints
        val bluePts = colorRecipeParams?.blueCurvePoints
        val curveActive = !CurveUtils.isIdentity(masterPts, redPts, greenPts, bluePts)
        if (curveActive) {
            val curveBuffer = CurveUtils.buildCurveTextureBuffer(masterPts, redPts, greenPts, bluePts)
            curveTextureId = ColorRecipeGl.ensureCurveTextureUploaded(curveTextureId, curveBuffer)
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (curveActive) curveTextureId else 0)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uCurveTexture"), 3)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uCurveEnabled"), if (curveActive) 1 else 0)

        basicToneTextures.bind(
            context = appContext,
            textureUnit = 6,
            samplerLocation = GLES30.glGetUniformLocation(program, "uBasicToneLut"),
            intensityLocation = GLES30.glGetUniformLocation(program, "uBasicToneIntensity"),
            amount = colorRecipeParams?.tonality ?: 0f,
        )

        // 设置 HDF 参数
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uHalation"), halation)
        if (halation > 0f) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, hdfTexId[1])
            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uHdfTexture"), 2)
        }
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uSoftLight"), softLight)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE5)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (softLight > 0f) softLightTexId[1] else 0)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uSoftLightTexture"), 5)

        // 设置色散参数
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uChromaticAberration"), chromaticAberration)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(program, "uTexelSize"), 1.0f / width, 1.0f / height)

        // 设置 MVP 矩阵
        val mvpMatrix = FloatArray(16)
        android.opengl.Matrix.setIdentityM(mvpMatrix, 0)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(program, "uMVPMatrix"), 1, false, mvpMatrix, 0)

        // 绘制四边形
        val positionHandle = GLES30.glGetAttribLocation(program, "aPosition")
        val texCoordHandle = GLES30.glGetAttribLocation(program, "aTexCoord")

        if (positionHandle >= 0) {
            vertexBuffer?.let {
                GLES30.glEnableVertexAttribArray(positionHandle)
                it.position(0)
                GLES30.glVertexAttribPointer(positionHandle, 2, GLES30.GL_FLOAT, false, 0, it)
            }
        }
        if (texCoordHandle >= 0) {
            texCoordBuffer?.let {
                GLES30.glEnableVertexAttribArray(texCoordHandle)
                it.position(0)
                GLES30.glVertexAttribPointer(texCoordHandle, 2, GLES30.GL_FLOAT, false, 0, it)
            }
        }

        indexBuffer?.let {
            it.position(0)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, 6, GLES30.GL_UNSIGNED_SHORT, it)
        }

        if (positionHandle >= 0) GLES30.glDisableVertexAttribArray(positionHandle)
        if (texCoordHandle >= 0) GLES30.glDisableVertexAttribArray(texCoordHandle)
        if (forDetailTiles) checkGlError("draw detail tile color pass", forDetailTiles = true)

        if (toneBaseOnly) {
            // Recursive call from the tone-base prepass: the base pyramid already holds the
            // pre-adjustment log luminance, so post-processing and readback are not run.
            return RenderedTextureTarget(0, 0)
        }

        val needsClarity = kotlin.math.abs(clarity) > 0.001f
        val clarityApplied = needsClarity && renderClarity(outputTextureId, width, height, clarity)
        check(!forDetailTiles || !needsClarity || clarityApplied) { "Unable to render detail tile clarity" }
        val postClarityTextureId = if (clarityApplied) clarityOutputTextureId else outputTextureId
        val postClarityFramebufferId = if (clarityApplied) clarityOutputFboId else framebufferId

        val needsSharpening = kotlin.math.abs(sharpening) > 0.0001f
        val sharpened = needsSharpening && renderLutSharpenPass(postClarityTextureId, width, height, sharpening)
        check(!forDetailTiles || !needsSharpening || sharpened) { "Unable to sharpen detail tile output" }
        val postSharpenTextureId = if (sharpened) lutSharpenTextureId else postClarityTextureId
        val postSharpenFramebufferId = if (sharpened) lutSharpenFboId else postClarityFramebufferId

        val diffusionOutput = highlightDiffusionGl.renderToTexture(
            postSharpenTextureId, width, height, bloom, redHalation, ::drawQuad,
        )
        check(!forDetailTiles || (bloom <= 0.001f && redHalation <= 0.001f) || diffusionOutput != null) {
            "Unable to render detail tile highlight diffusion"
        }
        val postDiffusionTextureId = diffusionOutput?.textureId ?: postSharpenTextureId
        val postDiffusionFramebufferId = diffusionOutput?.framebufferId ?: postSharpenFramebufferId
        val filmGrainOutput = if (filmGrain > 0.001f) {
            filmGrainGl.renderToTexture(
                sourceTextureId = postDiffusionTextureId,
                width = width,
                height = height,
                amount = filmGrain,
                frameSeed = 0f,
                drawQuad = ::drawQuad,
            )
        } else {
            null
        }
        check(!forDetailTiles || filmGrain <= 0.001f || filmGrainOutput != null) {
            "Unable to render detail tile film grain"
        }
        val readFramebufferId = filmGrainOutput?.framebufferId ?: postDiffusionFramebufferId
        val resultTextureId = filmGrainOutput?.textureId ?: postDiffusionTextureId
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return RenderedTextureTarget(textureId = resultTextureId, framebufferId = readFramebufferId)
    }

    private fun setupFramebuffer(width: Int, height: Int, forDetailTiles: Boolean = false) {
        if (framebufferId != 0 &&
            outputTextureId != 0 &&
            outputFramebufferWidth == width &&
            outputFramebufferHeight == height
        ) {
            return
        }

        releaseOutputFramebuffer()

        // 创建输出纹理
        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        outputTextureId = textures[0]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, outputTextureId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, width, height, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        // 创建帧缓冲
        val fbos = IntArray(1)
        GLES30.glGenFramebuffers(1, fbos, 0)
        framebufferId = fbos[0]

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebufferId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, outputTextureId, 0
        )

        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (forDetailTiles) {
            checkGlError("allocate detail tile framebuffer", forDetailTiles = true)
            check(status == GLES30.GL_FRAMEBUFFER_COMPLETE && framebufferId != 0 && outputTextureId != 0) {
                "Detail tile framebuffer is incomplete: $status"
            }
        }
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            PLog.e(TAG, "Framebuffer not complete: $status")
        }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        outputFramebufferWidth = width
        outputFramebufferHeight = height
    }

    private fun releaseOutputFramebuffer() {
        if (framebufferId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(framebufferId), 0)
            framebufferId = 0
        }
        if (outputTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(outputTextureId), 0)
            outputTextureId = 0
        }
        outputFramebufferWidth = 0
        outputFramebufferHeight = 0
        releaseLutSharpenFramebuffer()
    }

    private fun setUniform1i(program: Int, name: String, value: Int) {
        val location = GLES30.glGetUniformLocation(program, name)
        if (location >= 0) GLES30.glUniform1i(location, value)
    }

    private fun setUniform1f(program: Int, name: String, value: Float) {
        val location = GLES30.glGetUniformLocation(program, name)
        if (location >= 0) GLES30.glUniform1f(location, value)
    }

    private fun obtainReadbackBuffer(pixelSize: Int): ByteBuffer {
        val current = readbackBuffer
        if (current != null && readbackBufferSize >= pixelSize) {
            current.clear()
            current.limit(pixelSize)
            return current
        }
        releaseReadbackBuffer()
        return (com.hinnka.mycamera.utils.DirectBufferAllocator.allocateNative(pixelSize.toLong())
            ?.order(ByteOrder.nativeOrder())
            ?: throw OutOfMemoryError("Failed to allocate native direct buffer")).also {
            readbackBuffer = it
            readbackBufferSize = pixelSize
        }
    }

    private fun releaseReadbackBuffer() {
        readbackBuffer?.let { com.hinnka.mycamera.utils.DirectBufferAllocator.freeNative(it) }
        readbackBuffer = null
        readbackBufferSize = 0
    }

    private fun releaseImageRenderTargets() {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (imageTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(imageTextureId), 0)
            imageTextureId = 0
        }
        releaseOutputFramebuffer()
        releaseClarityFramebuffers()
        filmGrainGl.release()
        highlightDiffusionGl.release()
        toneBase.release()
        GLES30.glDeleteFramebuffers(hdfFboId.size, hdfFboId, 0)
        GLES30.glDeleteFramebuffers(softLightFboId.size, softLightFboId, 0)
        GLES30.glDeleteTextures(hdfTexId.size, hdfTexId, 0)
        GLES30.glDeleteTextures(softLightTexId.size, softLightTexId, 0)
        hdfFboId.fill(0)
        softLightFboId.fill(0)
        hdfTexId.fill(0)
        softLightTexId.fill(0)
        hdfWidth = 0
        hdfHeight = 0
        softLightWidth = 0
        softLightHeight = 0
    }

    private fun uploadImageTexture(bitmap: Bitmap) {
        if (imageTextureId == 0) {
            val textures = IntArray(1)
            GLES30.glGenTextures(1, textures, 0)
            imageTextureId = textures[0]
        }

        uploadBitmapTexture(imageTextureId, bitmap)
    }

    private fun Bitmap.asGlUploadCompatibleBitmap(): Bitmap {
        if (config == Bitmap.Config.ARGB_8888 || config == Bitmap.Config.RGB_565) return this
        return runCatching { copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
            ?: runCatching {
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { converted ->
                    android.graphics.Canvas(converted).drawBitmap(this, 0f, 0f, null)
                }
            }.getOrNull()
            ?: this
    }

    private fun uploadImageTextureFromArgb(argbData: ShortBuffer, width: Int, height: Int) {
        if (imageTextureId == 0) {
            val textures = IntArray(1)
            GLES30.glGenTextures(1, textures, 0)
            imageTextureId = textures[0]
        }

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, imageTextureId)
        // 内部高质量源导出路径希望保持与源像素 1:1 对应，避免在首个 pass 之前先发生隐式重采样。
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        // GL_RGBA16F: 半精度浮点格式，支持线性滤波。
        // 数据类型使用 GL_HALF_FLOAT，数据源是包含 half float bits 的 short buffer
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F,
            width, height, 0,
            GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, argbData
        )

        val error = GLES30.glGetError()
        if (error != GLES30.GL_NO_ERROR) {
            PLog.e(TAG, "glTexImage2D error: $error")
        }
    }

    private fun uploadLutTexture(lutConfig: LutConfig) {
        if (lutTextureId != 0 && uploadedLutConfig === lutConfig) {
            return
        }
        if (lutTextureId == 0) {
            val textures = IntArray(1)
            GLES30.glGenTextures(1, textures, 0)
            lutTextureId = textures[0]
        }

        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)

        // 设置像素对齐为 1 字节（支持非 4 字节对齐的尺寸，如 33）
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)

        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)

        val buffer: java.nio.Buffer
        val internalFormat: Int
        val format: Int
        val type: Int

        if (lutConfig.configDataType == LutConfig.CONFIG_DATA_TYPE_UINT16) {
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 2)
            buffer = lutConfig.toHalfFloatBuffer()
            internalFormat = GLES30.GL_RGB16F
            format = GLES30.GL_RGB
            type = GLES30.GL_HALF_FLOAT
        } else {
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            buffer = lutConfig.toByteBuffer()
            internalFormat = GLES30.GL_RGB8
            format = GLES30.GL_RGB
            type = GLES30.GL_UNSIGNED_BYTE
        }
        uploadedLutConfig = lutConfig

        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, internalFormat,
            lutConfig.size, lutConfig.size, lutConfig.size,
            0, format, type, buffer
        )

        // 恢复默认对齐
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
    }

    private fun initShaderProgram() {
        val vertexShader = compileShader(GLES30.GL_VERTEX_SHADER, IMAGE_VERTEX_SHADER)
        val fragmentShader = compileShader(GLES30.GL_FRAGMENT_SHADER, IMAGE_FRAGMENT_SHADER_COLOR_RECIPE)

        shaderProgram = GLES30.glCreateProgram()
        GLES30.glAttachShader(shaderProgram, vertexShader)
        GLES30.glAttachShader(shaderProgram, fragmentShader)
        GLES30.glLinkProgram(shaderProgram)

        // 获取 uniform 位置
        uImageTextureLoc = GLES30.glGetUniformLocation(shaderProgram, "uImageTexture")
        uLutTextureLoc = GLES30.glGetUniformLocation(shaderProgram, "uLutTexture")
        uLutSizeLoc = GLES30.glGetUniformLocation(shaderProgram, "uLutSize")
        uLutIntensityLoc = GLES30.glGetUniformLocation(shaderProgram, "uLutIntensity")
        uLutEnabledLoc = GLES30.glGetUniformLocation(shaderProgram, "uLutEnabled")
        uLutCurveLoc = GLES30.glGetUniformLocation(shaderProgram, "uLutCurve")
        uLutColorSpaceLoc = GLES30.glGetUniformLocation(shaderProgram, "uLutColorSpace")
        uInputColorSpaceLoc = GLES30.glGetUniformLocation(shaderProgram, "uInputColorSpace")
        uMVPMatrixLoc = GLES30.glGetUniformLocation(shaderProgram, "uMVPMatrix")

        // 获取色彩配方 uniform 位置
        uColorRecipeEnabledLoc = GLES30.glGetUniformLocation(shaderProgram, "uColorRecipeEnabled")
        uExposureLoc = GLES30.glGetUniformLocation(shaderProgram, "uExposure")
        uContrastLoc = GLES30.glGetUniformLocation(shaderProgram, "uContrast")
        uSaturationLoc = GLES30.glGetUniformLocation(shaderProgram, "uSaturation")
        uTemperatureLoc = GLES30.glGetUniformLocation(shaderProgram, "uTemperature")
        uTintLoc = GLES30.glGetUniformLocation(shaderProgram, "uTint")
        uFadeLoc = GLES30.glGetUniformLocation(shaderProgram, "uFade")
        uVibranceLoc = GLES30.glGetUniformLocation(shaderProgram, "uVibrance")
        uHighlightsLoc = GLES30.glGetUniformLocation(shaderProgram, "uHighlights")
        uShadowsLoc = GLES30.glGetUniformLocation(shaderProgram, "uShadows")
        uVignetteLoc = GLES30.glGetUniformLocation(shaderProgram, "uVignette")
        uBleachBypassLoc = GLES30.glGetUniformLocation(shaderProgram, "uBleachBypass")
        uNoiseLoc = GLES30.glGetUniformLocation(shaderProgram, "uNoise")
        uNoiseSeedLoc = GLES30.glGetUniformLocation(shaderProgram, "uNoiseSeed")
        uLowResLoc = GLES30.glGetUniformLocation(shaderProgram, "uLowRes")
        uAspectRatioLoc = GLES30.glGetUniformLocation(shaderProgram, "uAspectRatio")
        uLchHueAdjustmentsLoc = GLES30.glGetUniformLocation(shaderProgram, "uLchHueAdjustments")
        uLchChromaAdjustmentsLoc = GLES30.glGetUniformLocation(shaderProgram, "uLchChromaAdjustments")
        uLchLightnessAdjustmentsLoc = GLES30.glGetUniformLocation(shaderProgram, "uLchLightnessAdjustments")
        uPrimaryCalibrationMatrixLoc = GLES30.glGetUniformLocation(shaderProgram, "uPrimaryCalibrationMatrix")
        lutLuminanceGainProgram = createFragmentProgram(
            Shaders.SIMPLE_VERTEX_SHADER,
            LUT_LUMINANCE_GAIN_SHADER,
            "LutLuminanceGain",
        )
    }

    /**
     * MGC luma/chroma denoise of the uploaded image ([imageTextureId]); returns the texture the
     * render consumes: the denoiser's output, or [imageTextureId] when both strengths are zero.
     */
    private fun renderBitmapDenoise(
        width: Int,
        height: Int,
        lumaStrength: Float,
        chromaStrength: Float,
        sensorIso: Int?,
    ): Int {
        if (DenoiseStrength.clamp(lumaStrength) <= 0f && DenoiseStrength.clamp(chromaStrength) <= 0f) {
            return imageTextureId
        }
        return bitmapMgcDenoiser.denoise(
            sourceTextureId = imageTextureId,
            width = width,
            height = height,
            lumaStrength = lumaStrength,
            chromaStrength = chromaStrength,
            sensorIso = sensorIso,
        )
    }

    private fun ensureLutSharpenProgram() {
        if (lutSharpenProgram == 0) {
            lutSharpenProgram = createFragmentProgram(
                IMAGE_VERTEX_SHADER,
                SrgbSharpnessShader.FRAGMENT_SHADER,
                "SrgbSharpness",
            )
        }
    }

    private fun ensureHdfPrograms() {
        if (hdfExtractBlurHProgram == 0) {
            hdfExtractBlurHProgram = createFragmentProgram(
                IMAGE_VERTEX_SHADER,
                HDF_EXTRACT_BLUR_H_SHADER,
                "HdfExtractBlurH",
            )
        }
        ensureHdfBlurVProgram()
    }

    private fun ensureSoftLightPrograms() {
        if (softLightBlurHProgram == 0) {
            softLightBlurHProgram = createFragmentProgram(
                IMAGE_VERTEX_SHADER,
                Shaders.SOFT_LIGHT_PREVIEW_BLUR_H,
                "SoftLightBlurH",
            )
        }
        ensureHdfBlurVProgram()
    }

    private fun ensureHdfBlurVProgram() {
        if (hdfBlurVProgram == 0) {
            hdfBlurVProgram = createFragmentProgram(
                IMAGE_VERTEX_SHADER,
                HDF_BLUR_V_SHADER,
                "HdfBlurV",
            )
        }
    }

    private fun ensureClarityPrograms() {
        if (clarityDownsampleProgram == 0) {
            clarityDownsampleProgram = createFragmentProgram(
                IMAGE_VERTEX_SHADER,
                ClarityShaders.DOWNSAMPLE,
                "ClarityDownsample",
            )
        }
        if (clarityCompositeProgram == 0) {
            clarityCompositeProgram = createFragmentProgram(
                IMAGE_VERTEX_SHADER,
                ClarityShaders.COMPOSITE,
                "ClarityComposite",
            )
        }
        PLog.d(
            TAG,
            "Static clarity programs initialized: " +
                "downsample=$clarityDownsampleProgram composite=$clarityCompositeProgram",
        )
    }

    private fun setupLutSharpenFramebuffer(width: Int, height: Int): Boolean {
        if (lutSharpenFboId != 0 &&
            lutSharpenTextureId != 0 &&
            lutSharpenWidth == width &&
            lutSharpenHeight == height
        ) {
            return true
        }

        releaseLutSharpenFramebuffer()

        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        lutSharpenTextureId = textures[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, lutSharpenTextureId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA,
            width,
            height,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val framebuffers = IntArray(1)
        GLES30.glGenFramebuffers(1, framebuffers, 0)
        lutSharpenFboId = framebuffers[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, lutSharpenFboId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            lutSharpenTextureId,
            0
        )

        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            PLog.e(TAG, "LUT sharpen FBO incomplete: $status")
            releaseLutSharpenFramebuffer()
            return false
        }

        lutSharpenWidth = width
        lutSharpenHeight = height
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return true
    }

    private fun renderLutSharpenPass(
        sourceTextureId: Int,
        width: Int,
        height: Int,
        sharpening: Float
    ): Boolean {
        if (kotlin.math.abs(sharpening) <= 0.0001f) return false
        ensureLutSharpenProgram()
        if (lutSharpenProgram == 0 || !setupLutSharpenFramebuffer(width, height)) {
            return false
        }

        val identityMatrix = FloatArray(16)
        android.opengl.Matrix.setIdentityM(identityMatrix, 0)

        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glUseProgram(lutSharpenProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, lutSharpenFboId)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceTextureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(lutSharpenProgram, "uInputTexture"), 0)
        GLES30.glUniform2f(
            GLES30.glGetUniformLocation(lutSharpenProgram, "uTexelSize"),
            1.0f / width,
            1.0f / height
        )
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(lutSharpenProgram, "uSharpening"),
            sharpening
        )
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(lutSharpenProgram, "uRadius"),
            SrgbSharpnessShader.DEFAULT_RADIUS
        )
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(lutSharpenProgram, "uThreshold"),
            SrgbSharpnessShader.DEFAULT_THRESHOLD
        )
        GLES30.glUniformMatrix4fv(
            GLES30.glGetUniformLocation(lutSharpenProgram, "uMVPMatrix"),
            1,
            false,
            identityMatrix,
            0
        )
        drawQuad(lutSharpenProgram)

        val error = GLES30.glGetError()
        if (error != GLES30.GL_NO_ERROR) {
            PLog.e(TAG, "renderLutSharpenPass: glError $error")
            return false
        }
        return true
    }

    private fun releaseLutSharpenFramebuffer() {
        if (lutSharpenFboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(lutSharpenFboId), 0)
            lutSharpenFboId = 0
        }
        if (lutSharpenTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(lutSharpenTextureId), 0)
            lutSharpenTextureId = 0
        }
        lutSharpenWidth = 0
        lutSharpenHeight = 0
    }

    /**
     * 设置 HDF 光晕效果 FBO
     * 使用 1/4 分辨率进行模糊，然后在全分辨率合成
     */
    private fun setupHDFFramebuffers(width: Int, height: Int) {
        val dsW = width / 4
        val dsH = height / 4
        if (hdfWidth == dsW && hdfHeight == dsH && hdfTexId[0] != 0) return
        hdfWidth = dsW
        hdfHeight = dsH

        // 清理旧资源
        for (i in 0..1) {
            if (hdfTexId[i] != 0) GLES30.glDeleteTextures(1, intArrayOf(hdfTexId[i]), 0)
            if (hdfFboId[i] != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(hdfFboId[i]), 0)
        }

        // 创建 1/4 分辨率 ping-pong FBO
        for (i in 0..1) {
            val t = IntArray(1)
            val f = IntArray(1)
            GLES30.glGenTextures(1, t, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F,
                dsW, dsH, 0,
                GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null
            )
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glGenFramebuffers(1, f, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f[0])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, t[0], 0
            )
            hdfTexId[i] = t[0]
            hdfFboId[i] = f[0]
        }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun setupSoftLightFramebuffers(width: Int, height: Int) {
        val dsW = max(1, width / 4)
        val dsH = max(1, height / 4)
        if (softLightWidth == dsW && softLightHeight == dsH && softLightTexId[0] != 0) return
        softLightWidth = dsW
        softLightHeight = dsH

        for (i in 0..1) {
            if (softLightTexId[i] != 0) GLES30.glDeleteTextures(1, intArrayOf(softLightTexId[i]), 0)
            if (softLightFboId[i] != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(softLightFboId[i]), 0)
        }

        for (i in 0..1) {
            val t = IntArray(1)
            val f = IntArray(1)
            GLES30.glGenTextures(1, t, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F,
                dsW, dsH, 0,
                GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null
            )
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glGenFramebuffers(1, f, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f[0])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, t[0], 0
            )
            softLightTexId[i] = t[0]
            softLightFboId[i] = f[0]
        }

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun setupClarityFramebuffers(width: Int, height: Int): Boolean {
        if (
            clarityOutputWidth == width &&
            clarityOutputHeight == height &&
            clarityOutputTextureId != 0 &&
            clarityPyramidTexId.all { it != 0 }
        ) {
            return true
        }

        val maxTextureSize = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, maxTextureSize, 0)
        if (width <= 0 || height <= 0 || width > maxTextureSize[0] || height > maxTextureSize[0]) {
            PLog.e(
                TAG,
                "Clarity target ${width}x$height exceeds GL_MAX_TEXTURE_SIZE=${maxTextureSize[0]}",
            )
            return false
        }

        releaseClarityFramebuffers()
        var levelWidth = width
        var levelHeight = height
        for (level in 0 until CLARITY_PYRAMID_LEVELS) {
            levelWidth = max(1, (levelWidth + 1) / 2)
            levelHeight = max(1, (levelHeight + 1) / 2)
            val target = createClarityFramebuffer(
                width = levelWidth,
                height = levelHeight,
                internalFormat = GLES30.GL_RGBA16F,
                label = "pyramid[$level]",
            ) ?: run {
                releaseClarityFramebuffers()
                return false
            }
            clarityPyramidTexId[level] = target.first
            clarityPyramidFboId[level] = target.second
            clarityPyramidWidths[level] = levelWidth
            clarityPyramidHeights[level] = levelHeight
        }

        val output = createClarityFramebuffer(
            width = width,
            height = height,
            internalFormat = GLES30.GL_RGBA8,
            label = "output",
        ) ?: run {
            releaseClarityFramebuffers()
            return false
        }
        clarityOutputTextureId = output.first
        clarityOutputFboId = output.second
        clarityOutputWidth = width
        clarityOutputHeight = height
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return true
    }

    private fun createClarityFramebuffer(
        width: Int,
        height: Int,
        internalFormat: Int,
        label: String,
    ): Pair<Int, Int>? {
        val texture = IntArray(1)
        val framebuffer = IntArray(1)
        GLES30.glGenTextures(1, texture, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture[0])
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, internalFormat, width, height)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glGenFramebuffers(1, framebuffer, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            texture[0],
            0,
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        val error = GLES30.glGetError()
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE || error != GLES30.GL_NO_ERROR) {
            PLog.e(
                TAG,
                "Clarity $label framebuffer allocation failed: status=$status glError=$error",
            )
            GLES30.glDeleteFramebuffers(1, framebuffer, 0)
            GLES30.glDeleteTextures(1, texture, 0)
            return null
        }
        return texture[0] to framebuffer[0]
    }

    private fun releaseClarityFramebuffers() {
        for (level in 0 until CLARITY_PYRAMID_LEVELS) {
            if (clarityPyramidTexId[level] != 0) {
                GLES30.glDeleteTextures(1, intArrayOf(clarityPyramidTexId[level]), 0)
                clarityPyramidTexId[level] = 0
            }
            if (clarityPyramidFboId[level] != 0) {
                GLES30.glDeleteFramebuffers(1, intArrayOf(clarityPyramidFboId[level]), 0)
                clarityPyramidFboId[level] = 0
            }
            clarityPyramidWidths[level] = 0
            clarityPyramidHeights[level] = 0
        }
        if (clarityOutputTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(clarityOutputTextureId), 0)
            clarityOutputTextureId = 0
        }
        if (clarityOutputFboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(clarityOutputFboId), 0)
            clarityOutputFboId = 0
        }
        clarityOutputWidth = 0
        clarityOutputHeight = 0
    }

    private fun renderClarity(
        sourceTextureId: Int,
        width: Int,
        height: Int,
        clarity: Float,
    ): Boolean {
        ensureClarityPrograms()
        if (clarityDownsampleProgram == 0 || clarityCompositeProgram == 0) {
            return false
        }
        val upstreamError = GLES30.glGetError()
        if (upstreamError != GLES30.GL_NO_ERROR) {
            PLog.e(TAG, "renderClarity skipped after upstream glError $upstreamError")
            return false
        }
        if (!setupClarityFramebuffers(width, height)) return false

        val identityMatrix = FloatArray(16)
        android.opengl.Matrix.setIdentityM(identityMatrix, 0)
        GLES30.glDisable(GLES30.GL_BLEND)

        var inputTextureId = sourceTextureId
        var inputWidth = width
        var inputHeight = height
        for (level in 0 until CLARITY_PYRAMID_LEVELS) {
            GLES30.glUseProgram(clarityDownsampleProgram)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, clarityPyramidFboId[level])
            GLES30.glViewport(0, 0, clarityPyramidWidths[level], clarityPyramidHeights[level])
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTextureId)
            GLES30.glUniform1i(
                GLES30.glGetUniformLocation(clarityDownsampleProgram, "uInputTexture"),
                0,
            )
            GLES30.glUniform2f(
                GLES30.glGetUniformLocation(clarityDownsampleProgram, "uInputTexelSize"),
                1f / inputWidth,
                1f / inputHeight,
            )
            GLES30.glUniform1i(
                GLES30.glGetUniformLocation(clarityDownsampleProgram, "uInputIsLuma"),
                if (level == 0) 0 else 1,
            )
            GLES30.glUniformMatrix4fv(
                GLES30.glGetUniformLocation(clarityDownsampleProgram, "uMVPMatrix"),
                1,
                false,
                identityMatrix,
                0,
            )
            drawQuad(clarityDownsampleProgram)
            val error = GLES30.glGetError()
            if (error != GLES30.GL_NO_ERROR) {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                PLog.e(TAG, "renderClarity pyramid[$level] glError $error")
                return false
            }
            inputTextureId = clarityPyramidTexId[level]
            inputWidth = clarityPyramidWidths[level]
            inputHeight = clarityPyramidHeights[level]
        }

        GLES30.glUseProgram(clarityCompositeProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, clarityOutputFboId)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceTextureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(clarityCompositeProgram, "uInputTexture"), 0)
        val lumaUniforms = arrayOf(
            "uFineLumaTexture",
            "uMediumLumaTexture",
            "uCoarseLumaTexture",
        )
        for (level in 0 until CLARITY_PYRAMID_LEVELS) {
            val textureUnit = level + 1
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + textureUnit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, clarityPyramidTexId[level])
            GLES30.glUniform1i(
                GLES30.glGetUniformLocation(clarityCompositeProgram, lumaUniforms[level]),
                textureUnit,
            )
        }
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(clarityCompositeProgram, "uClarity"),
            clarity.coerceIn(-1f, 1f),
        )
        GLES30.glUniformMatrix4fv(
            GLES30.glGetUniformLocation(clarityCompositeProgram, "uMVPMatrix"),
            1,
            false,
            identityMatrix,
            0,
        )
        drawQuad(clarityCompositeProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        val error = GLES30.glGetError()
        if (error != GLES30.GL_NO_ERROR) {
            PLog.e(TAG, "renderClarity glError $error")
            return false
        }
        return true
    }

    private fun renderSoftLightBlur(
        sourceTexId: Int,
        width: Int,
        height: Int,
        forDetailTiles: Boolean = false,
    ) {
        ensureSoftLightPrograms()
        setupSoftLightFramebuffers(width, height)
        if (softLightBlurHProgram == 0 || hdfBlurVProgram == 0) {
            check(!forDetailTiles) { "Detail tile soft light programs are unavailable" }
            return
        }

        val dsW = softLightWidth
        val dsH = softLightHeight
        val texelW = 1.0f / dsW
        val texelH = 1.0f / dsH

        val identityMatrix = FloatArray(16)
        android.opengl.Matrix.setIdentityM(identityMatrix, 0)

        GLES30.glUseProgram(softLightBlurHProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, softLightFboId[0])
        GLES30.glViewport(0, 0, dsW, dsH)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceTexId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(softLightBlurHProgram, "uInputTexture"), 0)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(softLightBlurHProgram, "uTexelSize"), texelW, texelH)
        GLES30.glUniformMatrix4fv(
            GLES30.glGetUniformLocation(softLightBlurHProgram, "uMVPMatrix"), 1, false, identityMatrix, 0
        )
        drawQuad(softLightBlurHProgram)

        GLES30.glUseProgram(hdfBlurVProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, softLightFboId[1])
        GLES30.glViewport(0, 0, dsW, dsH)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, softLightTexId[0])
        GLES30.glUniform1i(GLES30.glGetUniformLocation(hdfBlurVProgram, "uInputTexture"), 0)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(hdfBlurVProgram, "uTexelSize"), texelW, texelH)
        GLES30.glUniformMatrix4fv(
            GLES30.glGetUniformLocation(hdfBlurVProgram, "uMVPMatrix"), 1, false, identityMatrix, 0
        )
        drawQuad(hdfBlurVProgram)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        checkGlError("renderSoftLightBlur", forDetailTiles)
    }

    /**
     * 渲染 HDF 光晕效果
     * 3 pass: 高光提取+水平模糊 → 垂直模糊 → 全分辨率合成
     */
    private fun renderHDFBlur(
        sourceTextureId: Int,
        width: Int,
        height: Int,
        halation: Float
    ) {
        ensureHdfPrograms()
        setupHDFFramebuffers(width, height)
        if (hdfExtractBlurHProgram == 0 || hdfBlurVProgram == 0) return

        val dsW = width / 4
        val dsH = height / 4
        val texelW = 1.0f / dsW
        val texelH = 1.0f / dsH

        val identityMatrix = FloatArray(16)
        android.opengl.Matrix.setIdentityM(identityMatrix, 0)

        val threshold = 0.9f - halation * 0.3f

        // Pass 1: 提取高光 + 水平高斯模糊 (1/4 分辨率)
        GLES30.glUseProgram(hdfExtractBlurHProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, hdfFboId[0])
        GLES30.glViewport(0, 0, dsW, dsH)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceTextureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(hdfExtractBlurHProgram, "uInputTexture"), 0)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(hdfExtractBlurHProgram, "uTexelSize"), texelW, texelH)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(hdfExtractBlurHProgram, "uThreshold"), threshold)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(hdfExtractBlurHProgram, "uStrength"), halation)
        GLES30.glUniformMatrix4fv(
            GLES30.glGetUniformLocation(hdfExtractBlurHProgram, "uMVPMatrix"), 1, false, identityMatrix, 0
        )
        drawQuad(hdfExtractBlurHProgram)

        // Pass 2: 垂直高斯模糊 (1/4 分辨率)
        GLES30.glUseProgram(hdfBlurVProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, hdfFboId[1])
        GLES30.glViewport(0, 0, dsW, dsH)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, hdfTexId[0])
        GLES30.glUniform1i(GLES30.glGetUniformLocation(hdfBlurVProgram, "uInputTexture"), 0)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(hdfBlurVProgram, "uTexelSize"), texelW, texelH)
        GLES30.glUniformMatrix4fv(
            GLES30.glGetUniformLocation(hdfBlurVProgram, "uMVPMatrix"), 1, false, identityMatrix, 0
        )
        drawQuad(hdfBlurVProgram)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        checkGlError("renderHDFBlur")
    }

    private fun clearGlErrors() {
        repeat(16) {
            if (GLES30.glGetError() == GLES30.GL_NO_ERROR) return
        }
        error("Unable to clear pending GLES errors before rendering detail tiles")
    }

    private fun checkGlError(op: String, forDetailTiles: Boolean = false) {
        val error = GLES30.glGetError()
        if (error != GLES30.GL_NO_ERROR) {
            check(!forDetailTiles) { "$op: glError $error" }
            PLog.e(TAG, "$op: glError $error")
        }
    }

    private fun drawQuad(program: Int) {
        val positionHandle = GLES30.glGetAttribLocation(program, "aPosition")
        val texCoordHandle = GLES30.glGetAttribLocation(program, "aTexCoord")

        if (positionHandle >= 0) {
            vertexBuffer?.let {
                GLES30.glEnableVertexAttribArray(positionHandle)
                it.position(0)
                GLES30.glVertexAttribPointer(positionHandle, 2, GLES30.GL_FLOAT, false, 0, it)
            }
        }
        if (texCoordHandle >= 0) {
            texCoordBuffer?.let {
                GLES30.glEnableVertexAttribArray(texCoordHandle)
                it.position(0)
                GLES30.glVertexAttribPointer(texCoordHandle, 2, GLES30.GL_FLOAT, false, 0, it)
            }
        }

        indexBuffer?.let {
            it.position(0)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, 6, GLES30.GL_UNSIGNED_SHORT, it)
        }

        if (positionHandle >= 0) GLES30.glDisableVertexAttribArray(positionHandle)
        if (texCoordHandle >= 0) GLES30.glDisableVertexAttribArray(texCoordHandle)
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)

        val compiled = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            val error = GLES30.glGetShaderInfoLog(shader)
            PLog.e(TAG, "Shader compilation failed: $error")
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun createFragmentProgram(vSource: String, fSource: String, name: String): Int {
        val vShader = compileShader(GLES30.GL_VERTEX_SHADER, vSource)
        val fShader = compileShader(GLES30.GL_FRAGMENT_SHADER, fSource)
        if (vShader == 0 || fShader == 0) return 0
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vShader)
        GLES30.glAttachShader(program, fShader)
        GLES30.glLinkProgram(program)
        val linked = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linked, 0)
        if (linked[0] == 0) {
            PLog.e(TAG, "Program $name linking failed: ${GLES30.glGetProgramInfoLog(program)}")
            GLES30.glDeleteProgram(program)
            GLES30.glDeleteShader(vShader)
            GLES30.glDeleteShader(fShader)
            return 0
        }
        GLES30.glDeleteShader(vShader)
        GLES30.glDeleteShader(fShader)
        return program
    }

    private fun compileComputeProgram(source: String, name: String): Int {
        GlesComputeWorkGroup.requireBaselineCompatible(source, name)
        val shader = GLES31.glCreateShader(GLES31.GL_COMPUTE_SHADER)
        GLES31.glShaderSource(shader, source)
        GLES31.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES31.glGetShaderiv(shader, GLES31.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            PLog.e(TAG, "Compute shader $name compilation failed: ${GLES31.glGetShaderInfoLog(shader)}")
            GLES31.glDeleteShader(shader)
            return 0
        }
        val program = GLES31.glCreateProgram()
        GLES31.glAttachShader(program, shader)
        GLES31.glLinkProgram(program)
        val linked = IntArray(1)
        GLES31.glGetProgramiv(program, GLES31.GL_LINK_STATUS, linked, 0)
        if (linked[0] == 0) {
            PLog.e(TAG, "Compute program $name linking failed: ${GLES31.glGetProgramInfoLog(program)}")
            GLES31.glDeleteProgram(program)
            GLES31.glDeleteShader(shader)
            return 0
        }
        GLES31.glDeleteShader(shader)
        return program
    }

    private fun logAndValidateComputeCapabilities(): Boolean {
        val vendor = GLES30.glGetString(GLES30.GL_VENDOR).orEmpty()
        val renderer = GLES30.glGetString(GLES30.GL_RENDERER).orEmpty()
        val version = GLES30.glGetString(GLES30.GL_VERSION).orEmpty()
        val shadingLanguageVersion =
            GLES30.glGetString(GLES30.GL_SHADING_LANGUAGE_VERSION).orEmpty()
        PLog.i(
            TAG,
            "GL compute device: vendor=$vendor renderer=$renderer version=$version " +
                "glsl=$shadingLanguageVersion",
        )
        if (!version.contains("OpenGL ES 3.1") && !version.contains("OpenGL ES 3.2")) {
            PLog.e(TAG, "Bitmap denoise requires OpenGL ES 3.1+, got: $version")
            return false
        }

        val value = IntArray(1)
        GLES30.glGetIntegerv(GLES31.GL_MAX_COMPUTE_WORK_GROUP_INVOCATIONS, value, 0)
        val maxInvocations = value[0]
        GLES30.glGetIntegerv(GLES31.GL_MAX_COMPUTE_SHARED_MEMORY_SIZE, value, 0)
        val maxSharedMemory = value[0]
        val maxSize = IntArray(3)
        for (axis in maxSize.indices) {
            GLES30.glGetIntegeri_v(
                GLES31.GL_MAX_COMPUTE_WORK_GROUP_SIZE,
                axis,
                value,
                0,
            )
            maxSize[axis] = value[0]
        }
        PLog.i(
            TAG,
            "GL compute limits: workGroupInvocations=$maxInvocations " +
                "workGroupSize=${maxSize.contentToString()} sharedMemory=$maxSharedMemory",
        )
        val supported =
            maxInvocations >= GlesComputeWorkGroup.BASELINE_MAX_INVOCATIONS &&
                maxSize[0] >= GlesComputeWorkGroup.LINEAR_SIZE &&
                maxSize[1] >= GlesComputeWorkGroup.IMAGE_TILE_SIZE &&
                maxSize[2] >= 1
        if (!supported) {
            PLog.e(
                TAG,
                "Bitmap denoise requires the OpenGL ES 3.1 compute baseline; " +
                    "got invocations=$maxInvocations size=${maxSize.contentToString()}",
            )
        }
        return supported
    }

    private fun initBuffers() {
        // 顶点缓冲
        vertexBuffer = ByteBuffer.allocateDirect(Shaders.FULL_QUAD_VERTICES.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(Shaders.FULL_QUAD_VERTICES)
        vertexBuffer?.position(0)

        val flippedTexCoords = floatArrayOf(
            0.0f, 0.0f,
            1.0f, 0.0f,
            0.0f, 1.0f,
            1.0f, 1.0f
        )
        texCoordBuffer = ByteBuffer.allocateDirect(flippedTexCoords.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(flippedTexCoords)
        texCoordBuffer?.position(0)

        // 索引缓冲
        indexBuffer = ByteBuffer.allocateDirect(Shaders.DRAW_ORDER.size * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
            .put(Shaders.DRAW_ORDER)
        indexBuffer?.position(0)
    }

    /**
     * 释放资源
     */
    fun release() {
        if (isReleased) return
        if (useExternalEglContext) {
            releaseInCurrentContext()
            return
        }

        if (Thread.currentThread() === glThread) {
            releaseOnGlThread()
        } else if (glDispatcherDelegate.isInitialized()) {
            runBlocking(glDispatcher) {
                releaseOnGlThread()
            }
        }

        isReleased = true
        if (glDispatcherDelegate.isInitialized()) {
            glDispatcher.close()
        }
    }

    private fun releaseOnGlThread() {
        if (!isInitialized) return
        if (isOnGlThread()) {
            releaseInternal()
            return
        }
        runBlocking(glDispatcher) {
            releaseInternal()
        }
    }

    private fun releaseInternal() {
        if (!isInitialized) return
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
        GLES30.glFinish()

        releaseGlResourcesInCurrentContext()
        releaseEgl()
        isInitialized = false
        PLog.d(TAG, "LutImageProcessor released")
    }

    private fun releaseGlResourcesInCurrentContext() {
        releaseLiveWindowSurface()
        releaseLivePreviewTextures()
        if (liveBlitProgram != 0) {
            GLES30.glDeleteProgram(liveBlitProgram)
            liveBlitProgram = 0
        }
        if (shaderProgram != 0) {
            GLES30.glDeleteProgram(shaderProgram)
            shaderProgram = 0
        }
        releaseImageRenderTargets()
        if (lutTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(lutTextureId), 0)
            lutTextureId = 0
        }
        uploadedLutConfig = null
        hdrLutPass.release()
        rawColorGainmapPrograms.release()
        previewEngine.release()
        if (rawThumbnailOutputProgram != 0) {
            GLES30.glDeleteProgram(rawThumbnailOutputProgram)
            rawThumbnailOutputProgram = 0
        }
        if (rawThumbnailEngineDelegate.isInitialized()) rawThumbnailEngine.release()
        if (thumbnailEngineProgram != 0) GLES30.glDeleteProgram(thumbnailEngineProgram)
        thumbnailEngineProgram = 0
        basicToneTextures.release()
        logInput.release()
        if (pboId != 0) {
            GLES30.glDeleteBuffers(1, intArrayOf(pboId), 0)
            pboId = 0
        }
        releaseReadbackBuffer()

        bitmapMgcDenoiser.release()
        if (lutSharpenProgram != 0) {
            GLES30.glDeleteProgram(lutSharpenProgram)
            lutSharpenProgram = 0
        }
        if (lutLuminanceGainProgram != 0) {
            GLES30.glDeleteProgram(lutLuminanceGainProgram)
            lutLuminanceGainProgram = 0
        }
        // 释放 HDF 资源
        if (hdfExtractBlurHProgram != 0) {
            GLES30.glDeleteProgram(hdfExtractBlurHProgram)
            hdfExtractBlurHProgram = 0
        }
        if (hdfBlurVProgram != 0) {
            GLES30.glDeleteProgram(hdfBlurVProgram)
            hdfBlurVProgram = 0
        }
        if (softLightBlurHProgram != 0) {
            GLES30.glDeleteProgram(softLightBlurHProgram)
            softLightBlurHProgram = 0
        }
        if (clarityDownsampleProgram != 0) {
            GLES30.glDeleteProgram(clarityDownsampleProgram)
            clarityDownsampleProgram = 0
        }
        if (clarityCompositeProgram != 0) {
            GLES30.glDeleteProgram(clarityCompositeProgram)
            clarityCompositeProgram = 0
        }
    }

    private fun releaseEgl() {
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) return
        EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
        if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
        EGL14.eglTerminate(eglDisplay)
        eglSurface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
    }

    private fun isOnGlThread(): Boolean = Thread.currentThread() === glThread

    companion object {
        private const val TAG = "LutImageProcessor"
        private const val LUT_LUMINANCE_OFFSET = 1e-4f
        private const val CLARITY_PYRAMID_LEVELS = 3
        private const val EGL_CONTEXT_PRIORITY_LEVEL_IMG = 0x3100
        private const val EGL_CONTEXT_PRIORITY_LOW_IMG = 0x3103

        // 2D 图片版本的顶点着色器
        private val IMAGE_VERTEX_SHADER = """
            #version 300 es
            
            in vec4 aPosition;
            in vec2 aTexCoord;
            
            out vec2 vTexCoord;
            
            uniform mat4 uMVPMatrix;
            
            void main() {
                gl_Position = uMVPMatrix * aPosition;
                vTexCoord = aTexCoord;
            }
        """.trimIndent()

        private val TEXTURE_PASSTHROUGH_SHADER = """
            #version 300 es
            precision mediump float;

            in vec2 vTexCoord;
            out vec4 fragColor;

            uniform sampler2D uInputTexture;

            void main() {
                fragColor = texture(uInputTexture, vTexCoord);
            }
        """.trimIndent()

        private val LUT_LUMINANCE_GAIN_SHADER = """
            #version 300 es
            precision highp float;

            in vec2 vTexCoord;
            out vec4 fragColor;
            uniform sampler2D uBeforeLutTexture;
            uniform sampler2D uAfterLutTexture;
            uniform float uOffset;

            float srgbToLinear(float value) {
                float magnitude = abs(value);
                float linearMagnitude = magnitude <= 0.04045
                    ? magnitude / 12.92
                    : pow((magnitude + 0.055) / 1.055, 2.4);
                return sign(value) * linearMagnitude;
            }

            vec3 srgbToLinear(vec3 value) {
                return vec3(
                    srgbToLinear(value.r),
                    srgbToLinear(value.g),
                    srgbToLinear(value.b)
                );
            }

            void main() {
                const vec3 LINEAR_SRGB_LUMA = vec3(0.2126, 0.7152, 0.0722);
                vec3 beforeLinear = srgbToLinear(texture(uBeforeLutTexture, vTexCoord).rgb);
                vec3 afterLinear = srgbToLinear(texture(uAfterLutTexture, vTexCoord).rgb);
                float beforeLuma = max(dot(beforeLinear, LINEAR_SRGB_LUMA), 0.0);
                float afterLuma = max(dot(afterLinear, LINEAR_SRGB_LUMA), 0.0);
                float gain = (afterLuma + uOffset) / (beforeLuma + uOffset);
                fragColor = vec4(gain, 0.0, 0.0, 1.0);
            }
        """.trimIndent()

        private val SHADER_BODY = """
            in vec2 vTexCoord;
            out vec4 fragColor;

            uniform highp sampler3D uLutTexture;
            uniform float uLutSize;
            uniform float uLutIntensity;
            uniform bool uLutEnabled;
            uniform int uLutMaskType;
            uniform int uLutCurve;
            uniform int uLutColorSpace;
            uniform int uInputColorSpace;

            // 色彩配方控制
            uniform bool uColorRecipeEnabled;

            // 色彩配方参数
            uniform float uExposure;      // -2.0 ~ +2.0 (EV)
            uniform float uContrast;      // 0.5 ~ 1.5
            uniform float uSaturation;    // 0.0 ~ 2.0
            uniform float uTemperature;   // -1.0 ~ +1.0 (暖/冷色调)
            uniform float uTint;          // -1.0 ~ +1.0 (绿/品红偏移)
            uniform float uFade;          // 0.0 ~ 1.0 (褪色效果)
            uniform float uVibrance;      // 0.0 ~ 2.0 (蓝色增强)
            uniform float uHighlights;    // -1.0 ~ +1.0 (高光调整)
            uniform float uShadows;       // -1.0 ~ +1.0 (阴影调整)
            uniform int uToneBaseOnly;
            uniform float uVignette;      // -1.0 ~ +1.0 (晕影)
            uniform float uFlash;         // 0.0 ~ 1.0 (镜头轴向直闪模拟)
            uniform float uBleachBypass;  // 0.0 ~ 1.0 (留银冲洗强度)
            uniform float uNoise;         // 0.0 ~ 1.0 (噪点)
            uniform float uNoiseSeed;     // 噪点随机种子
            uniform float uLowRes;        // 0.0 ~ 1.0 (低像素强度)
            uniform float uAspectRatio;   // 图像长宽比
            uniform vec3 uGradingHues;
            uniform vec3 uGradingAmounts;
            uniform vec3 uGradingLuminances;
            uniform float uGradingBalance;
            uniform float uGradingBlending;
            
            // Primary Calibration
            uniform mat3 uPrimaryCalibrationMatrix;
            
            uniform sampler2D uCurveTexture;
            uniform bool uCurveEnabled;

            // HDF 光晕效果
            uniform float uHalation;      // 0.0 ~ 1.0 (光晕强度)
            uniform sampler2D uHdfTexture; // 光晕合成纹理
            uniform float uSoftLight;      // 0.0 ~ 1.0 (柔光扩散强度)
            uniform sampler2D uSoftLightTexture; // 柔光扩散纹理
            
            // 色散效果
            uniform float uChromaticAberration; // 0.0 ~ 1.0 (色散强度)
            uniform vec2 uTexelSize;
            
            // 辅助函数：亮度计算
            const float PI = 3.14159265359;

            float getLuma(vec3 color) {
                vec3 weights = (uInputColorSpace == 1) ? vec3(0.2290, 0.6917, 0.0793) : vec3(0.2126, 0.7152, 0.0722);
                return dot(color, weights);
            }

            ${PreviewColorShaderModules.COLOR_TRANSFER_CORE}
            ${LogInputGl.GLSL}
            ${PreviewColorShaderModules.EXPOSURE}
            ${ContrastShader.GLSL}
            ${DirectFlashShader.GLSL}
            ${ThreeWayColorGradingShader.GLSL}
            ${PreviewColorShaderModules.SANITIZE}
            ${BasicToneLutShader.GLSL}

            ${ShadowsHighlightsShader.GLSL}

            ${PreviewColorShaderModules.OKLAB}

            ${PreviewColorShaderModules.LCH_CLASSIFIERS}

            ${PreviewColorShaderModules.LUT_MASK}
            ${PreviewColorShaderModules.OKLCH_DENSITY}

            ${PreviewColorShaderModules.LCH_MIXER}

            ${PreviewColorShaderModules.PRIMARY_CALIBRATION}
            ${PreviewColorShaderModules.EXTENDED_LUT_CURVES}
            ${PreviewColorShaderModules.LUT_COLOR_SPACE}
            
            // 辅助函数：高斯权重 (预计算 sigma^2 的倒数以提升性能)
            float gaussian(float x, float invSigmaSq2) {
                return exp(-x * invSigmaSq2);
            }
            
            // RGB 转 YCbCr
            vec3 rgb2ycbcr(vec3 rgb) {
                float y  =  0.299 * rgb.r + 0.587 * rgb.g + 0.114 * rgb.b;
                float cb = -0.169 * rgb.r - 0.331 * rgb.g + 0.500 * rgb.b + 0.5;
                float cr =  0.500 * rgb.r - 0.419 * rgb.g - 0.081 * rgb.b + 0.5;
                return vec3(y, cb, cr);
            }
            
            // YCbCr 转 RGB
            vec3 ycbcr2rgb(vec3 ycbcr) {
                float y  = ycbcr.x;
                float cb = ycbcr.y - 0.5;
                float cr = ycbcr.z - 0.5;
                float r = y + 1.402 * cr;
                float g = y - 0.344 * cb - 0.714 * cr;
                float b = y + 1.772 * cb;
                return vec3(r, g, b);
            }

            void main() {
                // === 预处理：模拟真实低分辨率效果 ===
                vec2 uvCoord = vTexCoord;
                if (uLowRes > 0.005) {
                    float blocksX = mix(512.0, 32.0, uLowRes); 
                    vec2 gridSize = vec2(1.0 / blocksX, 1.0 / (blocksX / uAspectRatio));
                    vec2 gridUV = floor(vTexCoord / gridSize) * gridSize + gridSize * 0.5;
                    uvCoord = mix(vTexCoord, gridUV, 0.95);
                }

                // 采样图像 (应用色散效果)
                vec4 color;
                if (uChromaticAberration > 0.0) {
                    vec2 center = vec2(0.5);
                    vec2 dir = uvCoord - center;
                    float dist = length(dir);
                    float offset = pow(dist, 1.5) * uChromaticAberration * 0.08;
                    vec2 rUV = uvCoord + dir * offset;
                    vec2 bUV = uvCoord - dir * offset;
                    float r = sampleImage(rUV).r;
                    float g = sampleImage(uvCoord).g;
                    float b = sampleImage(bUV).b;
                    float a = sampleImage(uvCoord).a;
                    color = vec4(r, g, b, a);
                } else {
                    color = sampleImage(uvCoord);
                }

                // === 色彩配方处理（按专业后期流程顺序） ===
                if (uColorRecipeEnabled) {
                    // 1. 曝光调整（在线性空间执行 EV 增益，再回到显示空间）
                    if (abs(uExposure) > 0.001) {
                        color.rgb = applyExposureInLinearSpace(color.rgb, uExposure);
                        color.rgb = sanitizeColor(color.rgb);
                    }

                    // 2. 高光/阴影调整：Local Laplacian 三带局部色调映射
                    if (uToneBaseOnly != 0) {
                        fragColor = vec4(
                            shLogLuminance(srgbToLinear(max(color.rgb, 0.0))),
                            0.0,
                            0.0,
                            1.0
                        );
                        return;
                    }
                    color.rgb = linearToSrgb(applyShadowsHighlightsLinear(
                        srgbToLinear(max(color.rgb, 0.0)),
                        vTexCoord
                    ));
                    color.rgb = sanitizeColor(color.rgb);

                    // 3. 对比度（固定 0.5 中点的 S 曲线）
                    color.rgb = applyContrastSCurve(color.rgb, uContrast);
                    color.rgb = sanitizeColor(color.rgb);

                    // 3.5. Oplus BasicTone 端点 LUT（符号在 CPU 侧选端点，绝对值控制强度）
                    color.rgb = applyBasicToneLut(color.rgb);
                    color.rgb = sanitizeColor(color.rgb);

                    // 4. 白平衡调整（色温 + 色调）
                    color.r += uTemperature * 0.1;
                    color.b -= uTemperature * 0.1;
                    color.g -= uTint * 0.05;
                    color.rgb = sanitizeColor(color.rgb);

                    // 5. 饱和度（基于 Luma 的快速算法）
                    float gray = getLuma(color.rgb);
                    color.rgb = mix(vec3(gray), color.rgb, uSaturation);
                    color.rgb = sanitizeColor(color.rgb);

                    // 6. 色彩密度（OkLCh density）
                    if (abs(uVibrance) > 0.001) {
                        color.rgb = applyOklchDensity(color.rgb, uVibrance);
                        color.rgb = sanitizeColor(color.rgb);
                    }

                    // 6.5. 颜色校准 (Camera Calibration)
                    color.rgb = applyPrimaryCalibration(color.rgb);
                    color.rgb = sanitizeColor(color.rgb);

                    color.rgb = applyLchColorMixer(color.rgb);
                    color.rgb = sanitizeColor(color.rgb);

                    color.rgb = applyThreeWayColorGrading(
                        color.rgb,
                        uGradingHues,
                        uGradingAmounts,
                        uGradingLuminances,
                        uGradingBalance,
                        uGradingBlending,
                        (uInputColorSpace == 1)
                            ? vec3(0.2290, 0.6917, 0.0793)
                            : vec3(0.2126, 0.7152, 0.0722)
                    );
                    color.rgb = sanitizeColor(color.rgb);

                    // 7. 褪色效果
                    if (uFade > 0.0) {
                        float fadeAmount = uFade * 0.3;
                        color.rgb = mix(color.rgb, vec3(0.5), fadeAmount);
                        color.rgb += fadeAmount * 0.1;
                        color.rgb = sanitizeColor(color.rgb);
                    }

                    // 8. 留银冲洗（Bleach Bypass - 胶片银盐保留效果）
                    if (uBleachBypass > 0.0) {
                        // 保留部分银盐：降低饱和度
                        float luma = getLuma(color.rgb);
                        vec3 desaturated = mix(color.rgb, vec3(luma), 0.6);
                        
                        // 增强对比度
                        desaturated = (desaturated - 0.5) * 1.3 + 0.5;
                        
                        // 色调偏移到冷色调（青绿色）
                        desaturated.r *= 0.95;
                        desaturated.g *= 1.02;
                        desaturated.b *= 1.05;
                        
                        // 根据强度混合
                        color.rgb = mix(color.rgb, desaturated, uBleachBypass);
                    }

                    if (uFlash > 0.001) {
                        color.rgb = applyDirectFlash(color.rgb, uvCoord, uAspectRatio, uFlash);
                        color.rgb = sanitizeColor(color.rgb);
                    }

                    // 9. 晕影（Vignette - 边缘光线衰减/增强）
                    if (abs(uVignette) > 0.0) {
                        // 计算从中心到边缘的距离
                        vec2 center = vec2(0.5, 0.5);
                        float dist = distance(uvCoord, center);
                        
                        // 使用 smoothstep 创建平滑过渡
                        float vignetteMask = smoothstep(0.8, 0.3, dist);
                        
                        // 根据 uVignette 符号决定是暗角还是亮角
                        if (uVignette < 0.0) {
                            // 暗角：边缘变暗（更强的效果：从0.01到1.0）
                            color.rgb *= mix(0.01, 1.0, vignetteMask) * abs(uVignette) + (1.0 + uVignette);
                        } else {
                            // 亮角：边缘变亮（增强效果）
                            color.rgb = mix(color.rgb, vec3(1.0), (1.0 - vignetteMask) * uVignette);
                        }
                    }

                    // 10. 随机噪点 (增强的亮度和彩色噪点，动态刷新)
                    if (uNoise > 0.001) {
                        vec2 seedOffset = vec2(fract(uNoiseSeed * 1.234), fract(uNoiseSeed * 3.456));
                        vec2 noiseCoord = uvCoord * 800.0 + seedOffset * 100.0;
                        
                        float lumNoise = fract(sin(dot(noiseCoord, vec2(12.9898, 78.233))) * 43758.5453);
                        lumNoise = (lumNoise - 0.5) * 2.0;
                        
                        float colorNoiseR = fract(sin(dot(noiseCoord + vec2(1.1, 2.2), vec2(39.346, 11.135))) * 43758.5453);
                        float colorNoiseG = fract(sin(dot(noiseCoord + vec2(3.3, 4.4), vec2(73.156, 52.235))) * 43758.5453);
                        float colorNoiseB = fract(sin(dot(noiseCoord + vec2(5.5, 6.6), vec2(27.423, 83.136))) * 43758.5453);
                        vec3 colorNoise = (vec3(colorNoiseR, colorNoiseG, colorNoiseB) - 0.5) * 2.0;

                        float luma = getLuma(color.rgb);
                        float noiseMask = mix(0.5, 1.0, 1.0 - abs(luma - 0.5) * 1.5);
                        
                        vec3 finalNoise = mix(vec3(lumNoise), mix(vec3(lumNoise), colorNoise, 0.7), 0.8);
                        
                        color.rgb += finalNoise * uNoise * max(0.0, noiseMask);
                    }

                    // Clamp 到合法范围
                    color.rgb = sanitizeColor(color.rgb);
                }

                // === 曲线调整（色彩配方之后、HDF/LUT 之前） ===
                if (uCurveEnabled) {
                    vec3 clamped = clamp(color.rgb, 0.0, 1.0);
                    float r = texture(uCurveTexture, vec2(clamped.r, 0.5)).r;
                    float g = texture(uCurveTexture, vec2(clamped.g, 0.5)).g;
                    float b = texture(uCurveTexture, vec2(clamped.b, 0.5)).b;
                    color.rgb = sanitizeColor(vec3(r, g, b));
                }

                // === HDF 光晕效果（在色彩配方之后，LUT 之前） ===
                if (uHalation > 0.0) {
                    vec3 bloom = texture(uHdfTexture, uvCoord).rgb;
                    
                    // 1. 色彩色散处理：增强饱和度同时避免过度饱和导致的伪影
                    float bLuma = dot(bloom, vec3(0.2126, 0.7152, 0.0722));
                    bloom = mix(vec3(bLuma), bloom, 1.6); 
                    
                    // 2. 模拟物理滤镜的扩散扩散感
                    // 使用更科学的系数平衡明度与扩散面积
                    vec3 bloomEffect = bloom * uHalation * 1.4;
                    
                    // 3. 混合原图：Screen 叠加
                    color.rgb = vec3(1.0) - (vec3(1.0) - color.rgb) * (vec3(1.0) - bloomEffect);
                    
                    // 4. 改良的氛围感：只在光晕周围抬升灰度，模拟镜头内部散射
                    float mist = bLuma * uHalation * 0.15;
                    color.rgb += mist;
                    
                    // 5. 稍微削减对比度以获得“电影感”
                    color.rgb = (color.rgb - 0.5) * (1.0 - uHalation * 0.08) + 0.5;
                }
                

                // === LUT 处理（在色彩配方之后） ===
                if (uLutEnabled && uLutIntensity > 0.0) {
                    bool isP3 = (uInputColorSpace == 1);
                    vec3 linearInput = srgbToLinear(color.rgb);
                    vec3 lutLinearInput = prepareLutLinearInput(linearInput, uLutCurve);
                    
                    if (isP3) {
                         linearInput = mat3(1.22486, -0.04205, -0.01974, -0.22471, 1.04192, -0.07865, 0.00000, 0.00013, 1.09837) * linearInput;
                         lutLinearInput = mat3(1.22486, -0.04205, -0.01974, -0.22471, 1.04192, -0.07865, 0.00000, 0.00013, 1.09837) * lutLinearInput;
                    }
                    float effectiveLutIntensity = uLutIntensity * lutMaskWeight(uLutMaskType, linearInput);

                    vec3 colorSpaceRGB = applyLutColorSpace(lutLinearInput, uLutColorSpace);
                    vec3 lutInColor = applyLutCurve(colorSpaceRGB, uLutCurve);
                    
                    float scale = (uLutSize - 1.0) / uLutSize;
                    float offset = 1.0 / (2.0 * uLutSize);
                    vec3 lutCoord = lutInColor * scale + offset;
                    vec4 lutColor = texture(uLutTexture, lutCoord);

                    // 在非线性 sRGB 空间混合；超过 1.0 时沿 LUT 色差外推，支持最高 200% 强度。
                    vec3 srgbColor = linearToSrgb(linearInput);
                    color.rgb = mix(srgbColor, lutColor.rgb, effectiveLutIntensity);

                    if (isP3) {
                        // 混合完成后的 sRGB 颜色转回 P3
                        vec3 linearSrgbOut = srgbToLinear(color.rgb);
	                        color.rgb = linearToSrgb(mat3(0.875905, 0.035332, 0.016382, 0.122070, 0.964542, 0.063767, 0.002025, 0.000126, 0.919851) * linearSrgbOut);
	                    }
	                }

                // === 柔光效果（LUT 之后，保持和实时预览一致） ===
                if (uSoftLight > 0.0) {
                    vec3 softBlur = texture(uSoftLightTexture, uvCoord).rgb;
                    vec3 screen = vec3(1.0) - (vec3(1.0) - color.rgb) * (vec3(1.0) - softBlur);
                    vec3 softGlow = mix(color.rgb, screen, 0.42);
                    color.rgb = mix(color.rgb, softGlow, uSoftLight * 0.75);
                    float softLuma = dot(softBlur, vec3(0.2126, 0.7152, 0.0722));
                    color.rgb += vec3(softLuma) * (uSoftLight * 0.025);
                    color.rgb = (color.rgb - 0.5) * (1.0 - uSoftLight * 0.05) + 0.5;
                }
                fragColor = clamp(color, 0.0, 1.0);
            }
        """.trimIndent()

        private val IMAGE_FRAGMENT_SHADER_COLOR_RECIPE = "#version 300 es\n" +
                "precision highp float;\n" +
                "uniform sampler2D uImageTexture;\n" +
                "vec4 sampleImage(vec2 uv) { return texture(uImageTexture, uv); }\n" +
                SHADER_BODY

        // === HDF (Highlight Diffusion Filter) Shaders ===

        /**
         * Pass 1: 提取高光区域 + 水平高斯模糊
         * 输入全分辨率图像，在 1/4 分辨率下提取并模糊
         */
        private val HDF_EXTRACT_BLUR_H_SHADER = """
            #version 300 es
            precision highp float;
            
            in vec2 vTexCoord;
            out vec4 fragColor;
            
            uniform sampler2D uInputTexture;
            uniform vec2 uTexelSize;
            uniform float uThreshold;
            uniform float uStrength;
            
            void main() {
                vec3 color = texture(uInputTexture, vTexCoord).rgb;
                
                // 1. 高度柔化的色彩分析
                float luma = dot(color, vec3(0.2126, 0.7152, 0.0722));
                float extractionVal = mix(luma, max(color.r, max(color.g, color.b)), 0.6);
                
                // 极其平滑的提取曲线，彻底消除“硬核”边缘
                float highlightMask = smoothstep(uThreshold - 0.1, uThreshold + 0.25, extractionVal);
                float midMask = smoothstep(uThreshold - 0.5, uThreshold, extractionVal) * 0.4;
                float mask = (highlightMask + midMask * uStrength);
                
                vec3 highlight = color * mask;
                
                // 改良后的 9-tap 线性采样：使用 2.0 步进而非 2.2，确保像素完美对齐
                float weights[5] = float[](0.204164, 0.304005, 0.093910, 0.010416, 0.000005);
                float offsets[5] = float[](0.0, 1.407333, 3.294215, 5.176470, 7.058823);
                
                vec3 sum = highlight * weights[0];
                for (int i = 1; i < 5; i++) {
                    float offset = offsets[i] * uTexelSize.x * 2.0; // 锁定为 2.0，消除伪影
                    sum += texture(uInputTexture, vTexCoord + vec2(offset, 0.0)).rgb * weights[i];
                    sum += texture(uInputTexture, vTexCoord - vec2(offset, 0.0)).rgb * weights[i];
                }
                
                fragColor = vec4(sum, 1.0);
            }
        """.trimIndent()

        /**
         * Pass 2: 垂直高斯模糊
         */
        private val HDF_BLUR_V_SHADER = """
            #version 300 es
            precision highp float;
            
            in vec2 vTexCoord;
            out vec4 fragColor;
            
            uniform sampler2D uInputTexture;
            uniform vec2 uTexelSize;
            
            void main() {
                // 使用严格对齐的垂直线性模糊
                float weights[5] = float[](0.204164, 0.304005, 0.093910, 0.010416, 0.000005);
                float offsets[5] = float[](0.0, 1.407333, 3.294215, 5.176470, 7.058823);
                
                vec3 sum = texture(uInputTexture, vTexCoord).rgb * weights[0];
                for (int i = 1; i < 5; i++) {
                    float offset = offsets[i] * uTexelSize.y * 2.0;
                    sum += texture(uInputTexture, vTexCoord + vec2(0.0, offset)).rgb * weights[i];
                    sum += texture(uInputTexture, vTexCoord - vec2(0.0, offset)).rgb * weights[i];
                }
                
                fragColor = vec4(sum, 1.0);
            }
        """.trimIndent()
    }
}
