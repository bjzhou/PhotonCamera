package com.hinnka.mycamera.raw

/** Selects a rendering engine and composes its shader with the shared tone pipeline. */
internal class RawEngineTonePass(
    private val quad: RawFullscreenQuad,
    private val dcpTextures: DcpTextureResources,
    private val curveTextures: RawCurveTextureResources,
) {
    data class Input(
        val textureId: Int,
        val targetFramebufferId: Int,
        val targetTextureId: Int,
        val colorEngine: RawRenderingEngine,
        val profileToEngineTransform: FloatArray,
        val outputTransform: FloatArray,
        val globalOriginX: Int,
        val globalOriginY: Int,
        val fullImageWidth: Int,
        val fullImageHeight: Int,
        val width: Int,
        val height: Int,
        /** Full-image pixel span represented by this possibly downsampled input texture. */
        val globalWidth: Int = width,
        val globalHeight: Int = height,
        val toneMappingParameters: RawToneMappingParameters,
        val profileExposure: RawProfileExposureGl.Uniforms,
        val dcpRenderPlan: DcpRenderPlan?,
        val applyDcpHueSatMap: Boolean,
        val spectralFilmLut: SpectralFilmLut?,
        val hncsRenderPlan: HncsRenderPlan?,
        val lumixRenderPlan: LumixRenderPlan? = null,
        val canonRenderPlan: CanonRenderPlan? = null,
        val leicaRenderPlan: LeicaRenderPlan? = null,
        val oppoFrame: OppoMasterFrame? = null,
        val fotufilm: FotufilmRenderRequest? = null,
        val monochromeCamToSrgb: FloatArray? = null,
        val bindProfileGainTable: (program: Int) -> Unit,
    ) {
        fun toColorResources(includeSpatialEffects: Boolean = true) = RawEngineColorResources(
            colorEngine = colorEngine,
            toneMappingParameters = toneMappingParameters,
            profileExposure = profileExposure,
            outputTransform = outputTransform,
            dcpRenderPlan = dcpRenderPlan,
            applyDcpHueSatMap = applyDcpHueSatMap,
            spectralFilmLut = spectralFilmLut,
            hncsRenderPlan = hncsRenderPlan,
            lumixRenderPlan = lumixRenderPlan,
            canonRenderPlan = canonRenderPlan,
            leicaRenderPlan = leicaRenderPlan,
            oppoScene = oppoFrame?.scene,
            oppoVignetteRect = if (
                includeSpatialEffects &&
                colorEngine == RawRenderingEngine.OppoMaster &&
                toneMappingParameters.oppoMasterVignetteEnabled
            ) {
                OppoMasterVignetteRect(
                    originX = globalOriginX.toFloat() / fullImageWidth.coerceAtLeast(1),
                    originY = globalOriginY.toFloat() / fullImageHeight.coerceAtLeast(1),
                    scaleX = globalWidth.toFloat() / fullImageWidth.coerceAtLeast(1),
                    scaleY = globalHeight.toFloat() / fullImageHeight.coerceAtLeast(1),
                    swapAxes = fullImageHeight > fullImageWidth,
                )
            } else {
                null
            },
            fotufilm = fotufilm,
            monochromeCamToSrgb = monochromeCamToSrgb,
        )
    }

    data class Output(val textureId: Int, val width: Int, val height: Int)

    /** Raw profile-domain source used when the main HDR input is already prepared engine RGB. */
    data class HdrCoordinateInput(
        val textureId: Int,
        val profileToEngineTransform: FloatArray,
        val exposureLinearGain: Float = 1f,
    )

    private val adobeCurveAlgorithm = AdobeCurveToneAlgorithm(quad, dcpTextures, curveTextures)
    private val oppoAlgorithm = OppoMasterToneAlgorithm(quad)
    private val agxAlgorithm = AgXToneAlgorithm(quad)
    private val spektrafilmAlgorithm = SpektrafilmToneAlgorithm(quad)
    private val spektrafilmScannerPass = SpektrafilmScannerPass(quad)
    private val spektrafilmGraph = SpektrafilmGraphToneStage(quad)
    private val darktableSigmoidAlgorithm = DarktableSigmoidToneAlgorithm(quad)
    private val darktableFilmicAlgorithm = DarktableFilmicToneAlgorithm(quad)
    private val hncsAlgorithm = HncsToneAlgorithm(quad)
    private val lumixAlgorithm = LumixToneAlgorithm(quad)
    private val canonAlgorithm = CanonToneAlgorithm(quad)
    private val leicaAlgorithm = LeicaToneAlgorithm(quad)
    private val monochromeAlgorithm = MonochromeToneAlgorithm(quad)
    private val fotufilmStage = FotufilmToneStage(quad)

    fun render(input: Input): Output? {
        if (input.toneMappingParameters.monochromeMode) {
            spektrafilmGraph.discardInactiveGraph()
            return monochromeAlgorithm.render(input)
        }
        if (input.colorEngine == RawRenderingEngine.Spektrafilm && input.spectralFilmLut?.graph != null) {
            return spektrafilmGraph.render(input)
        }
        spektrafilmGraph.discardInactiveGraph()
        input.oppoFrame?.let { frame ->
            if (frame.scene == null) {
                val image = fotufilmStage.meterScene(input, OppoMasterScene.METER_EDGE) ?: return null
                frame.scene = OppoMasterScene.measure(image)
            }
        }
        return when {
            input.colorEngine.isFotufilm -> fotufilmStage.render(input)
            input.colorEngine == RawRenderingEngine.Spektrafilm && input.spectralFilmLut != null ->
                spektrafilmScannerPass.render(input, spektrafilmAlgorithm)
            else -> algorithmFor(input.colorEngine).render(input)
        }
    }

    internal fun measureSpectralMaximum(input: Input, left: Int, top: Int, width: Int, height: Int): Float =
        spektrafilmGraph.measureMaximum(input, left, top, width, height)

    /** Whole-frame metering contribution of one full-resolution tile; see [FotufilmToneStage.meterTile]. */
    internal fun meterSceneTile(
        input: Input,
        coreLeft: Int,
        coreTop: Int,
        coreWidth: Int,
        coreHeight: Int,
        cellSize: Int,
    ): FotufilmMeterCells? = fotufilmStage.meterTile(input, coreLeft, coreTop, coreWidth, coreHeight, cellSize)

    internal fun bindColorResources(program: Int, resources: RawEngineColorResources) =
        if (resources.toneMappingParameters.monochromeMode) {
            monochromeAlgorithm.bindColorResources(program, resources)
        } else {
            algorithmFor(resources.colorEngine).bindColorResources(program, resources)
        }

    fun prewarm(colorEngine: RawRenderingEngine): Boolean = if (colorEngine.isFotufilm) {
        fotufilmStage.prewarm()
    } else {
        algorithmFor(colorEngine).prewarm()
    }

    fun prewarmMonochrome(): Boolean = monochromeAlgorithm.prewarm()

    fun renderHdrReference(
        input: Input,
        enableShadowMatch: Boolean,
        coordinateInput: HdrCoordinateInput?,
        shadowMatchGain: Float? = null,
    ): Output? {
        if (input.toneMappingParameters.monochromeMode) {
            return monochromeAlgorithm.renderHdrReference(
                input = input,
                enableShadowMatch = enableShadowMatch,
                coordinateInput = coordinateInput,
                shadowMatchGain = shadowMatchGain,
            )
        }
        if (!input.colorEngine.supportsHdrReference(input.toneMappingParameters)) {
            return null
        }
        return algorithmFor(input.colorEngine).renderHdrReference(
            input = input,
            enableShadowMatch = enableShadowMatch,
            coordinateInput = coordinateInput,
            shadowMatchGain = shadowMatchGain,
        )
    }

    internal fun sampleHdrShadowMatch(
        input: Input,
        coordinateInput: HdrCoordinateInput?,
        windowX: Int,
        windowY: Int,
        windowWidth: Int,
        windowHeight: Int,
        sampleWidth: Int,
        sampleHeight: Int,
        matcher: RawHdrReferenceMath.ShadowLevelMatcher,
    ): Boolean = if (input.toneMappingParameters.monochromeMode) {
        monochromeAlgorithm.sampleHdrShadowMatch(
            input = input,
            coordinateInput = coordinateInput,
            windowX = windowX,
            windowY = windowY,
            windowWidth = windowWidth,
            windowHeight = windowHeight,
            sampleWidth = sampleWidth,
            sampleHeight = sampleHeight,
            matcher = matcher,
        )
    } else {
        input.colorEngine.supportsHdrReference(input.toneMappingParameters) &&
            algorithmFor(input.colorEngine).sampleHdrShadowMatch(
                input = input,
                coordinateInput = coordinateInput,
                windowX = windowX,
                windowY = windowY,
                windowWidth = windowWidth,
                windowHeight = windowHeight,
                sampleWidth = sampleWidth,
                sampleHeight = sampleHeight,
                matcher = matcher,
            )
    }

    fun release() {
        adobeCurveAlgorithm.release()
        oppoAlgorithm.release()
        agxAlgorithm.release()
        spektrafilmAlgorithm.release()
        spektrafilmScannerPass.release()
        spektrafilmGraph.release()
        darktableSigmoidAlgorithm.release()
        darktableFilmicAlgorithm.release()
        hncsAlgorithm.release()
        lumixAlgorithm.release()
        canonAlgorithm.release()
        leicaAlgorithm.release()
        monochromeAlgorithm.release()
        fotufilmStage.release()
        dcpTextures.release()
        curveTextures.release()
    }

    private fun algorithmFor(colorEngine: RawRenderingEngine): RawRenderingEngineToneAlgorithm {
        return when (colorEngine) {
            RawRenderingEngine.Standard -> adobeCurveAlgorithm
            RawRenderingEngine.OppoMaster -> oppoAlgorithm
            RawRenderingEngine.AgX -> agxAlgorithm
            RawRenderingEngine.Spektrafilm -> spektrafilmAlgorithm
            RawRenderingEngine.DarktableSigmoid -> darktableSigmoidAlgorithm
            RawRenderingEngine.DarktableFilmic -> darktableFilmicAlgorithm
            RawRenderingEngine.Hncs -> hncsAlgorithm
            RawRenderingEngine.Lumix -> lumixAlgorithm
            RawRenderingEngine.Canon -> canonAlgorithm
            RawRenderingEngine.Leica -> leicaAlgorithm
            RawRenderingEngine.Fotufilm -> fotufilmStage.inputAlgorithm
        }
    }

    companion object {
        fun fragmentShaderFor(colorEngine: RawRenderingEngine): String {
            return fragmentShader(shaderDefinitionFor(colorEngine))
        }

        fun hdrReferenceFragmentShaderFor(colorEngine: RawRenderingEngine): String? {
            val def = shaderDefinitionFor(colorEngine)
            if (def.hdrToneFunctions == null) return null
            return hdrReferenceFragmentShader(def)
        }

        internal fun fragmentShader(shaderDefinition: RawEngineToneShaderDefinition): String {
            val source = combinedFragmentShader(shaderDefinition)
            val cutoff = source.indexOf("const vec3 BW_LUMA")
                .takeIf { it >= 0 }
                ?: source.indexOf("void main()").takeIf { it >= 0 }
                ?: error("Unable to find combined shader adjustment section")

            return source.substring(0, cutoff) + """

            ${DngProfileGainTableRenderShader.GLSL}

            void main() {
                vec3 profileColor = texture(uInputTexture, vTexCoord).rgb;
                profileColor = applyProfileGainTableMap(profileColor);
                vec3 exposedProfileColor = prepareProfileGainInput(profileColor);
                vec3 color = uProfileToEngineTransform * exposedProfileColor;
                color = applyEngineTone(color);
                fragColor = vec4(color, 1.0);
            }
            """.trimIndent()
        }

        internal fun hdrReferenceFragmentShader(
            shaderDefinition: RawEngineToneShaderDefinition,
        ): String {
            val hdrToneFunctions = requireNotNull(shaderDefinition.hdrToneFunctions) {
                "Engine does not define native HDR tone rendering"
            }
            val source = combinedFragmentShader(shaderDefinition)
            val cutoff = source.indexOf("const vec3 BW_LUMA")
                .takeIf { it >= 0 }
                ?: source.indexOf("void main()").takeIf { it >= 0 }
                ?: error("Unable to find combined shader adjustment section")
            val prepareHdrEngineInput = if (shaderDefinition.includeAdobeProfilePipeline) {
                "return uProfileToEngineTransform * applyAdobeProfilePipeline(hdrProfileColor, true);"
            } else {
                "return uProfileToEngineTransform * (hdrProfileColor * uProfileExposureLinearGain);"
            }
            return source.substring(0, cutoff) + """

            ${DngProfileGainTableRenderShader.GLSL}

            uniform highp sampler2D uHdrCoordinateTexture;
            uniform int uHdrInputIsPreparedEngineRgb;
            uniform mat3 uHdrCoordinateProfileToEngineTransform;
            uniform float uHdrCoordinateExposureGain;
            uniform int uHdrShadowMatchEnabled;
            uniform float uHdrShadowMatchGain;
            ${shaderDefinition.hdrEngineUniforms}

            const float HDR_SHADOW_ANCHOR_LOW = ${RawHdrReferenceMath.SHADOW_ANCHOR_LOW};
            const float HDR_SHADOW_ANCHOR_HIGH = ${RawHdrReferenceMath.SHADOW_ANCHOR_HIGH};

            float hdrMaxChannel(vec3 color) {
                return max(max(color.r, color.g), color.b);
            }

            vec3 applyHdrShadowMatch(vec3 rawProfileColor, vec3 mappedProfileColor) {
                if (uHdrShadowMatchEnabled == 0) {
                    return mappedProfileColor;
                }
                // Anchor deep shadows to LTM/HDRNet; outside shadows apply constant linear gain
                // with a lower bound at the SDR anchor so HDR never darkens locally lifted areas.
                vec3 linearCandidate = rawProfileColor * uHdrShadowMatchGain;
                float anchorPeak = hdrMaxChannel(mappedProfileColor);
                float linearPeak = hdrMaxChannel(linearCandidate);
                vec3 protectedLinear = (linearPeak >= anchorPeak) ? linearCandidate : mappedProfileColor;
                float anchorScenePeak = anchorPeak * max(uProfileGainBaselineGain, 1e-6);
                float nonShadowWeight = smoothstep(
                    HDR_SHADOW_ANCHOR_LOW,
                    HDR_SHADOW_ANCHOR_HIGH,
                    anchorScenePeak
                );
                return mix(mappedProfileColor, protectedLinear, nonShadowWeight);
            }

            vec3 prepareHdrEngineInput(vec3 hdrProfileColor) {
                $prepareHdrEngineInput
            }

            $hdrToneFunctions

            void main() {
                vec3 hdrEngineColor;
                if (uHdrInputIsPreparedEngineRgb != 0) {
                    vec3 sdrEngineColor = texture(uInputTexture, vTexCoord).rgb;
                    if (uHdrShadowMatchEnabled != 0) {
                        vec3 rawProfileColor = texture(uHdrCoordinateTexture, vTexCoord).rgb;
                        vec3 mappedProfileColor = applyProfileGainTableMap(rawProfileColor);
                        float anchorScenePeak = hdrMaxChannel(mappedProfileColor) *
                            max(uProfileGainBaselineGain, 1e-6);
                        float nonShadowWeight = smoothstep(
                            HDR_SHADOW_ANCHOR_LOW,
                            HDR_SHADOW_ANCHOR_HIGH,
                            anchorScenePeak
                        );
                        vec3 linearEngineColor = uHdrCoordinateProfileToEngineTransform *
                            (rawProfileColor * uHdrShadowMatchGain * uHdrCoordinateExposureGain);
                        vec3 protectedLinear = (hdrMaxChannel(linearEngineColor) >= hdrMaxChannel(sdrEngineColor))
                            ? linearEngineColor
                            : sdrEngineColor;
                        hdrEngineColor = mix(sdrEngineColor, protectedLinear, nonShadowWeight);
                    } else {
                        hdrEngineColor = sdrEngineColor;
                    }
                } else {
                    vec3 profileColor = texture(uInputTexture, vTexCoord).rgb;
                    vec3 mappedProfileColor = applyProfileGainTableMap(profileColor);
                    vec3 hdrProfileColor = applyHdrShadowMatch(profileColor, mappedProfileColor);
                    hdrEngineColor = prepareHdrEngineInput(hdrProfileColor);
                }
                vec3 hdrLinearSrgb = applyEngineHdrTone(hdrEngineColor);
                fragColor = vec4(hdrLinearSrgb, 1.0);
            }
            """.trimIndent()
        }

        internal fun hdrShadowMatchFragmentShader(): String = """
            #version 300 es
            precision highp float;
            precision highp int;
            precision highp sampler2D;

            in vec2 vTexCoord;
            out vec4 fragColor;

            uniform sampler2D uInputTexture;
            uniform sampler2D uHdrCoordinateTexture;
            uniform int uHdrInputIsPreparedEngineRgb;

            ${DngProfileGainTableRenderShader.GLSL}

            void main() {
                vec3 rawProfileColor = (uHdrInputIsPreparedEngineRgb != 0)
                    ? texture(uHdrCoordinateTexture, vTexCoord).rgb
                    : texture(uInputTexture, vTexCoord).rgb;
                vec3 mappedProfileColor = applyProfileGainTableMap(rawProfileColor);
                float baseline = max(uProfileGainBaselineGain, 1e-6);
                float anchorScenePeak = max(max(mappedProfileColor.r, mappedProfileColor.g), mappedProfileColor.b) * baseline;
                float rawScenePeak = max(max(rawProfileColor.r, rawProfileColor.g), rawProfileColor.b) * baseline;
                fragColor = vec4(max(anchorScenePeak, 0.0), max(rawScenePeak, 0.0), 0.0, 1.0);
            }
        """.trimIndent().trimStart()

        fun combinedFragmentShaderFor(colorEngine: RawRenderingEngine): String {
            return combinedFragmentShader(shaderDefinition = shaderDefinitionFor(colorEngine))
        }

        internal fun shaderDefinitionFor(
            colorEngine: RawRenderingEngine,
        ): RawEngineToneShaderDefinition {
            return when (colorEngine) {
                RawRenderingEngine.Standard -> AdobeCurveToneShader.DEFINITION
                RawRenderingEngine.OppoMaster -> OppoMasterToneShader.DEFINITION
                RawRenderingEngine.AgX -> AgXToneShader.DEFINITION
                RawRenderingEngine.Spektrafilm -> SpektrafilmToneShader.DEFINITION
                RawRenderingEngine.DarktableSigmoid -> DarktableSigmoidToneShader.DEFINITION
                RawRenderingEngine.DarktableFilmic -> DarktableFilmicToneShader.DEFINITION
                RawRenderingEngine.Hncs -> HncsToneShader.DEFINITION
                RawRenderingEngine.Lumix -> LumixToneShader.DEFINITION
                RawRenderingEngine.Canon -> CanonToneShader.DEFINITION
                RawRenderingEngine.Leica -> LeicaToneShader.DEFINITION
                RawRenderingEngine.Fotufilm -> FotufilmInputToneShader.DEFINITION
            }
        }

        private fun combinedFragmentShader(
            shaderDefinition: RawEngineToneShaderDefinition,
        ): String {
            val prepareEngineInputFunction = if (shaderDefinition.includeAdobeProfilePipeline) {
                """
        vec3 prepareProfileGainInput(vec3 color) {
            return applyAdobeProfilePipeline(color);
        }

        vec3 prepareEngineInput(vec3 color) {
            return uProfileToEngineTransform * prepareProfileGainInput(color);
        }
                """.trimIndent()
            } else {
                """
        vec3 prepareProfileGainInput(vec3 color) {
            return color * uProfileExposureLinearGain;
        }

        vec3 prepareEngineInput(vec3 color) {
            return uProfileToEngineTransform * prepareProfileGainInput(color);
        }
                """.trimIndent()
            }
            val sampler3DPrecision = if (
                shaderDefinition.includeAdobeProfilePipeline ||
                shaderDefinition.engineUniforms.contains("sampler3D")
            ) {
                "precision highp sampler3D;"
            } else {
                ""
            }
            return """
        #version 300 es
        precision highp float;
        precision highp int;
        // Sampler precision controls texture() results independently of float precision.
        // Preserve linear shadows and profile gains before applying the engine curve.
        precision highp sampler2D;
        $sampler3DPrecision

        in vec2 vTexCoord;
        out vec4 fragColor;

        uniform sampler2D uInputTexture;
        uniform float uBlacks;
        uniform float uWhites;
        uniform mat3 uProfileToEngineTransform;

        ${shaderDefinition.engineUniforms}
        ${shaderDefinition.profileUniforms}

        vec3 linearToSrgb(vec3 color) {
            vec3 clampedColor = max(color, vec3(0.0));
            vec3 low = clampedColor * 12.92;
            vec3 high = 1.055 * pow(clampedColor, vec3(1.0 / 2.4)) - 0.055;
            bvec3 useHigh = greaterThan(clampedColor, vec3(0.0031308));
            return vec3(
                useHigh.r ? high.r : low.r,
                useHigh.g ? high.g : low.g,
                useHigh.b ? high.b : low.b
            );
        }

        ${shaderDefinition.profileFunctions}
        ${shaderDefinition.engineFunctions}

        $prepareEngineInputFunction

        const vec3 BW_LUMA = vec3(0.2126, 0.7152, 0.0722);
        const float BW_EPSILON = 0.000001;

        float blackInputLevel(float blacks) {
            float value = clamp(blacks, -1.0, 1.0);
            return value < 0.0 ? -value * 0.18 : -value * 0.12;
        }

        float whiteInputLevel(float whites) {
            float value = clamp(whites, -1.0, 1.0);
            return value > 0.0 ? mix(1.0, 0.72, value) : mix(1.0, 1.55, -value);
        }

        float applyInputLevelsToLuma(float luma, float blacks, float whites) {
            float blackLevel = blackInputLevel(blacks);
            float whiteLevel = max(whiteInputLevel(whites), blackLevel + 0.05);
            return max((luma - blackLevel) / max(whiteLevel - blackLevel, BW_EPSILON), 0.0);
        }

        vec3 applyBlackWhiteLevels(vec3 color) {
            float blacks = clamp(uBlacks, -1.0, 1.0);
            float whites = clamp(uWhites, -1.0, 1.0);
            if (abs(blacks) < 0.001 && abs(whites) < 0.001) {
                return color;
            }

            vec3 positiveColor = max(color, vec3(0.0));
            float luma = dot(positiveColor, BW_LUMA);
            float adjustedLuma = applyInputLevelsToLuma(luma, blacks, whites);

            if (luma <= BW_EPSILON) {
                return vec3(adjustedLuma);
            }
            return color * (adjustedLuma / luma);
        }

        void main() {
            vec3 color = texture(uInputTexture, vTexCoord).rgb;
            color = prepareEngineInput(color);
            color = applyEngineTone(color);
            color = applyBlackWhiteLevels(color);
            // Engine tone and adjustment passes have a linear-RGB output contract.
            // RawSrgbPass performs the single display encoding after all
            // linear-domain adjustments are complete.
            fragColor = vec4(color, 1.0);
        }
            """.trimIndent().trimStart() // Interpolated snippets must not leave spaces before #version.
        }

        internal val RAW_TONE_MAPPING_COMBINED_UNIFORMS = """
        uniform float uAgxBlackRelativeExposure;
        uniform float uAgxWhiteRelativeExposure;
        uniform float uAgxToe;
        uniform float uAgxShoulder;
        uniform float uFilmicBlackRelativeExposure;
        uniform float uFilmicWhiteRelativeExposure;
        uniform float uFilmicDynamicRange;
        uniform float uFilmicInputMin;
        uniform float uFilmicInputMax;
        uniform float uFilmicLatitudeMin;
        uniform float uFilmicLatitudeMax;
        uniform float uFilmicCurveWhite;
        uniform float uFilmicDisplayWhite;
        uniform vec3 uFilmicM1;
        uniform vec3 uFilmicM2;
        uniform vec3 uFilmicM3;
        uniform vec3 uFilmicM4;
        uniform vec3 uFilmicM5;
        """.trimIndent()

        internal val OUTPUT_TRANSFORM_COMBINED_UNIFORMS = """
        uniform mat3 uOutputTransform;
        $RAW_TONE_MAPPING_COMBINED_UNIFORMS
        """.trimIndent()

        internal val PROFILE_EXPOSURE_COMBINED_UNIFORMS = """
        uniform float uProfileExposureLinearGain;
        """.trimIndent()
    }
}
