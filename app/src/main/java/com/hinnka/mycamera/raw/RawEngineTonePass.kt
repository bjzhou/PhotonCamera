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
        )
    }

    data class Output(val textureId: Int, val width: Int, val height: Int)

    /** Raw profile-domain source used when the main HDR input is already prepared engine RGB. */
    data class HdrCoordinateInput(
        val textureId: Int,
        val profileToEngineTransform: FloatArray,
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
    private val fotufilmStage = FotufilmToneStage(quad)

    fun render(input: Input): Output? {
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
        algorithmFor(resources.colorEngine).bindColorResources(program, resources)

    fun prewarm(colorEngine: RawRenderingEngine): Boolean = if (colorEngine.isFotufilm) {
        fotufilmStage.prewarm()
    } else {
        algorithmFor(colorEngine).prewarm()
    }

    fun renderHdrReference(
        input: Input,
        sceneExposureGain: Float?,
        coordinateInput: HdrCoordinateInput?,
        droMidtoneScale: Float? = null,
    ): Output? = if (input.colorEngine.isFotufilm) {
        // Fotufilm delivers an SDR print (upstream: paper output is SDR); no HDR reference exists.
        error("Fotufilm has no HDR reference rendering")
    } else algorithmFor(input.colorEngine).renderHdrReference(
        input = input,
        sceneExposureGain = sceneExposureGain,
        coordinateInput = coordinateInput,
        droMidtoneScale = droMidtoneScale,
    )

    internal fun sampleHdrDroAlignment(
        input: Input,
        sceneExposureGain: Float,
        coordinateInput: HdrCoordinateInput?,
        windowX: Int,
        windowY: Int,
        windowWidth: Int,
        windowHeight: Int,
        sampleWidth: Int,
        sampleHeight: Int,
        accumulator: RawHdrReferenceMath.DroMidtoneAccumulator,
    ): Boolean = !input.colorEngine.isFotufilm && algorithmFor(input.colorEngine).sampleHdrDroAlignment(
        input = input,
        sceneExposureGain = sceneExposureGain,
        coordinateInput = coordinateInput,
        windowX = windowX,
        windowY = windowY,
        windowWidth = windowWidth,
        windowHeight = windowHeight,
        sampleWidth = sampleWidth,
        sampleHeight = sampleHeight,
        accumulator = accumulator,
    )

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

        fun hdrReferenceFragmentShaderFor(colorEngine: RawRenderingEngine): String {
            return hdrReferenceFragmentShader(
                shaderDefinition = shaderDefinitionFor(colorEngine),
                isHncs = colorEngine.isHncs,
            )
        }

        fun hdrBaseCurveFragmentShaderFor(colorEngine: RawRenderingEngine): String {
            return hdrBaseCurveFragmentShader(
                shaderDefinition = shaderDefinitionFor(colorEngine),
                isHncs = colorEngine.isHncs,
            )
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
            isHncs: Boolean,
        ): String {
            val source = combinedFragmentShader(shaderDefinition)
            val cutoff = source.indexOf("const vec3 BW_LUMA")
                .takeIf { it >= 0 }
                ?: source.indexOf("void main()").takeIf { it >= 0 }
                ?: error("Unable to find combined shader adjustment section")
            val prepareLongExposureInput = if (shaderDefinition.includeAdobeProfilePipeline) {
                """
                color = applyDcpHueSatMap(color, true);
                if (uProfileExposureRampEnabled) {
                    // Retain the profile's exposure ramp. It already applies the render exposure,
                    // so enter it with the relative gain for the calibrated long exposure.
                    color = applyProfileExposureRamp(color * (longGain / uProfileExposureLinearGain), true);
                    color = applyDcpLookTable(color, true);
                } else {
                    color = applyDcpLookTable(color, true) * longGain;
                }
                return uProfileToEngineTransform * color;
                """.trimIndent()
            } else {
                "return uProfileToEngineTransform * (color * longGain);"
            }
            val openMappedProfileFallback = if (shaderDefinition.includeAdobeProfilePipeline) {
                """
                else if (!prepared) {
                    // Keep PGTM and the profile look. Open the Adobe ramp's highlight ceiling
                    // even when the RAW has no calibrated long exposure.
                    longEngineColor = uProfileToEngineTransform * applyAdobeProfilePipeline(mappedProfileColor, true);
                }
                """.trimIndent()
            } else {
                ""
            }
            val nativeHdrGainFunctions = shaderDefinition.nativeHdrGainFunctions
            if (nativeHdrGainFunctions != null) {
                return source.substring(0, cutoff) + """

            ${DngProfileGainTableRenderShader.GLSL}

            vec3 prepareLongExposureInput(vec3 color, float longGain) {
                $prepareLongExposureInput
            }

            uniform highp sampler2D uHdrCoordinateTexture;
            uniform int uHdrInputIsPreparedEngineRgb;
            uniform mat3 uHdrCoordinateProfileToEngineTransform;
            uniform float uHdrSceneExposureGain;
            uniform float uHdrDroMidtoneScale;

            $nativeHdrGainFunctions

            void main() {
                vec3 profileColor = texture(uInputTexture, vTexCoord).rgb;
                bool prepared = uHdrInputIsPreparedEngineRgb != 0;
                vec3 mappedProfileColor = prepared ? profileColor : applyProfileGainTableMap(profileColor);
                vec3 sdrEngineColor = prepared ? mappedProfileColor : prepareEngineInput(mappedProfileColor);
                vec3 longEngineColor = sdrEngineColor;
                if (uHdrSceneExposureGain > 0.0) {
                    if (prepared) {
                        vec3 rawProfileColor = texture(uHdrCoordinateTexture, vTexCoord).rgb;
                        longEngineColor = uHdrCoordinateProfileToEngineTransform *
                            (rawProfileColor * uHdrSceneExposureGain);
                    } else {
                        longEngineColor = prepareLongExposureInput(profileColor, uHdrSceneExposureGain);
                    }
                }
                $openMappedProfileFallback

                vec3 gain = applyEngineHdrGain(
                    sdrEngineColor,
                    longEngineColor,
                    uHdrSceneExposureGain,
                    uHdrDroMidtoneScale
                );
                fragColor = vec4(gain, 1.0);
            }
                """.trimIndent()
            }
            return source.substring(0, cutoff) + """

            ${DngProfileGainTableRenderShader.GLSL}

            ${hdrNeutralResponseGlsl(isHncs)}

            vec3 prepareLongExposureInput(vec3 color, float longGain) {
                $prepareLongExposureInput
            }

            uniform highp sampler2D uHdrBaseCurveTexture;
            uniform highp sampler2D uHdrCoordinateTexture;
            uniform int uHdrInputIsPreparedEngineRgb;
            uniform mat3 uHdrCoordinateProfileToEngineTransform;
            uniform float uHdrSceneExposureGain;
            uniform float uHdrDroMidtoneScale;
            uniform float uHdrCurveJoinInput;
            uniform float uHdrCurveJoinOutput;
            uniform float uHdrCurveJoinSlope;

            const float HDR_EPSILON = 0.000001;
            const float HDR_BASE_CURVE_SIZE = ${RawHdrReferenceMath.BASE_CURVE_SAMPLE_COUNT}.0;
            const float HDR_DRO_HIGHLIGHT_START = ${RawHdrReferenceMath.HDR_DRO_HIGHLIGHT_START};
            const float HDR_DRO_HIGHLIGHT_FULL = ${RawHdrReferenceMath.HDR_DRO_HIGHLIGHT_FULL};
            const float HDR_OPEN_CURVE_CEILING = ${RawHdrReferenceMath.HDR_OPEN_CURVE_CEILING};

            float sampleHdrBaseCurve(float inputValue) {
                if (inputValue > uHdrBaseCurveMaxInput) {
                    return hdrNeutralResponse(inputValue);
                }
                float normalized = log2(1.0 + max(inputValue, 0.0)) / log2(1.0 + uHdrBaseCurveMaxInput);
                float coordinate = normalized *
                    ((HDR_BASE_CURVE_SIZE - 1.0) / HDR_BASE_CURVE_SIZE) +
                    (0.5 / HDR_BASE_CURVE_SIZE);
                return texture(
                    uHdrBaseCurveTexture,
                    vec2(coordinate, 0.5)
                ).r;
            }

            float applyHdrOpenCurve(float inputValue) {
                if (inputValue <= uHdrCurveJoinInput) {
                    return sampleHdrBaseCurve(inputValue);
                }
                float raw = uHdrCurveJoinOutput + uHdrCurveJoinSlope * (inputValue - uHdrCurveJoinInput);
                if (raw <= 1.0) {
                    return raw;
                }
                // C1-continuous Reinhard roll-off above SDR diffuse white toward ITU-R BT.2408 peak.
                float headroom = max(HDR_OPEN_CURVE_CEILING - 1.0, 0.5);
                float excess = raw - 1.0;
                return 1.0 + headroom * (excess / (excess + headroom));
            }

            float maxChannel(vec3 color) {
                return max(max(color.r, color.g), color.b);
            }

            void main() {
                vec3 profileColor = texture(uInputTexture, vTexCoord).rgb;
                // Filmic's main input already contains PGTM and its engine-domain reconstruction.
                bool prepared = uHdrInputIsPreparedEngineRgb != 0;
                vec3 mappedProfileColor = prepared ? profileColor : applyProfileGainTableMap(profileColor);
                vec3 sdrEngineColor = prepared ? mappedProfileColor : prepareEngineInput(mappedProfileColor);
                vec3 longEngineColor = sdrEngineColor;
                if (uHdrSceneExposureGain > 0.0) {
                    if (prepared) {
                        vec3 rawProfileColor = texture(uHdrCoordinateTexture, vTexCoord).rgb;
                        longEngineColor = uHdrCoordinateProfileToEngineTransform *
                            (rawProfileColor * uHdrSceneExposureGain);
                    } else {
                        longEngineColor = prepareLongExposureInput(profileColor, uHdrSceneExposureGain);
                    }
                }
                $openMappedProfileFallback

                float sdrPeak = maxChannel(sdrEngineColor);
                float longPeak = maxChannel(longEngineColor);
                float hdrPeak = longPeak;
                if (uHdrSceneExposureGain > 0.0) {
                    // Keep DRO's shadows, dehaze, and midtone exposure anchored to SDR.
                    // Release only compressed highlight headroom above the midtone/shoulder knee.
                    float alignedLongPeak = longPeak * uHdrDroMidtoneScale;
                    float droWeight = smoothstep(
                        max(uHdrCurveJoinInput, HDR_DRO_HIGHLIGHT_START),
                        max(uHdrCurveJoinInput + 0.40, HDR_DRO_HIGHLIGHT_FULL),
                        sdrPeak
                    );
                    hdrPeak = mix(sdrPeak, max(sdrPeak, alignedLongPeak), droWeight);
                }

                float sdrResponse = sampleHdrBaseCurve(sdrPeak);
                float openResponse = applyHdrOpenCurve(hdrPeak);
                // A is the SDR response with PGTM. B opens its shoulder on the same input.
                // C takes the open curve to the highlight-aligned long exposure.
                // A black SDR response has no recoverable signal in this multiplicative reference.
                float gain = sdrResponse > HDR_EPSILON ? openResponse / sdrResponse : 1.0;
                fragColor = vec4(vec3(gain), 1.0);
            }
            """.trimIndent()
        }

        internal fun hdrDroAlignmentFragmentShader(
            shaderDefinition: RawEngineToneShaderDefinition,
        ): String {
            val source = combinedFragmentShader(shaderDefinition)
            val cutoff = source.indexOf("const vec3 BW_LUMA")
                .takeIf { it >= 0 }
                ?: source.indexOf("void main()").takeIf { it >= 0 }
                ?: error("Unable to find combined shader adjustment section")
            val prepareLongExposureInput = if (shaderDefinition.includeAdobeProfilePipeline) {
                """
                color = applyDcpHueSatMap(color, true);
                if (uProfileExposureRampEnabled) {
                    color = applyProfileExposureRamp(color * (longGain / uProfileExposureLinearGain), true);
                    color = applyDcpLookTable(color, true);
                } else {
                    color = applyDcpLookTable(color, true) * longGain;
                }
                return uProfileToEngineTransform * color;
                """.trimIndent()
            } else {
                "return uProfileToEngineTransform * (color * longGain);"
            }
            return source.substring(0, cutoff) + """

            ${DngProfileGainTableRenderShader.GLSL}

            vec3 prepareLongExposureInput(vec3 color, float longGain) {
                $prepareLongExposureInput
            }

            uniform highp sampler2D uHdrCoordinateTexture;
            uniform int uHdrInputIsPreparedEngineRgb;
            uniform mat3 uHdrCoordinateProfileToEngineTransform;
            uniform float uHdrSceneExposureGain;

            void main() {
                vec3 profileColor = texture(uInputTexture, vTexCoord).rgb;
                bool prepared = uHdrInputIsPreparedEngineRgb != 0;
                vec3 mappedProfileColor = prepared ? profileColor : applyProfileGainTableMap(profileColor);
                vec3 sdrEngineColor = prepared ? mappedProfileColor : prepareEngineInput(mappedProfileColor);
                vec3 longEngineColor = sdrEngineColor;
                if (uHdrSceneExposureGain > 0.0) {
                    if (prepared) {
                        vec3 rawProfileColor = texture(uHdrCoordinateTexture, vTexCoord).rgb;
                        longEngineColor = uHdrCoordinateProfileToEngineTransform *
                            (rawProfileColor * uHdrSceneExposureGain);
                    } else {
                        longEngineColor = prepareLongExposureInput(profileColor, uHdrSceneExposureGain);
                    }
                }
                float sdrPeak = max(max(sdrEngineColor.r, sdrEngineColor.g), sdrEngineColor.b);
                float longPeak = max(max(longEngineColor.r, longEngineColor.g), longEngineColor.b);
                fragColor = vec4(max(sdrPeak, 0.0), max(longPeak, 0.0), 0.0, 1.0);
            }
            """.trimIndent()
        }

        internal fun hdrBaseCurveFragmentShader(
            shaderDefinition: RawEngineToneShaderDefinition,
            isHncs: Boolean,
        ): String {
            val source = combinedFragmentShader(shaderDefinition)
            val cutoff = source.indexOf("const vec3 BW_LUMA")
                .takeIf { it >= 0 }
                ?: source.indexOf("void main()").takeIf { it >= 0 }
                ?: error("Unable to find combined shader adjustment section")
            return source.substring(0, cutoff) + """

            ${hdrNeutralResponseGlsl(isHncs)}

            uniform float uHdrBaseCurveSampleCount;

            void main() {
                float sampleIndex = floor(gl_FragCoord.x);
                float position = sampleIndex / max(uHdrBaseCurveSampleCount - 1.0, 1.0);
                float inputValue = exp2(position * log2(1.0 + uHdrBaseCurveMaxInput)) - 1.0;
                fragColor = vec4(hdrNeutralResponse(inputValue), 0.0, 0.0, 1.0);
            }
            """.trimIndent()
        }

        private fun hdrNeutralResponseGlsl(isHncs: Boolean): String {
            val engineOutputToLinearSrgb = if (isHncs) {
                "uHdrEngineToLinearSrgb * pow(max(engineOutput, vec3(0.0)), vec3(2.2))"
            } else {
                "engineOutput"
            }
            return """
            uniform mat3 uHdrEngineToLinearSrgb;
            uniform float uHdrBaseCurveMaxInput;

            const vec3 HDR_LUMA = vec3(0.2126, 0.7152, 0.0722);

            float hdrNeutralResponse(float inputValue) {
                vec3 engineOutput = applyEngineTone(vec3(inputValue));
                vec3 linearSrgb = $engineOutputToLinearSrgb;
                return max(dot(linearSrgb, HDR_LUMA), 0.0);
            }
            """.trimIndent()
        }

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
