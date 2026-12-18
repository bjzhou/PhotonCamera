package com.hinnka.mycamera.model

import com.hinnka.mycamera.camera.AspectRatio
import com.hinnka.mycamera.raw.CanonPictureStyle
import com.hinnka.mycamera.raw.RawRenderingEngine
import com.hinnka.mycamera.raw.RawDenoiseDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraPresetJsonCodecTest {
    @Test
    fun canonPictureStylesSurviveSingleAndListPresetRoundTrips() {
        val base = requireNotNull(CameraPreset.fromJson("""{"id":"canon","name":"Canon"}"""))
        val persistedStyles = listOf("standard", "portrait", "landscape", "neutral", "faithful", "monochrome")
        val sources = persistedStyles.mapIndexed { index, style ->
            base.copy(
                id = "canon_$style",
                rawRenderingEngine = RawRenderingEngine.Canon.name,
                rawCanonPictureStyle = style,
                rawCanonExposureCompensationEv = -2f + index * 0.5f,
                rawExposureCompensation = 0.75f,
            )
        }

        for (source in sources) {
            val restored = requireNotNull(CameraPreset.fromJson(source.toJson()))
            assertEquals(source.rawCanonPictureStyle, restored.rawCanonPictureStyle)
            assertEquals(source.rawCanonExposureCompensationEv, restored.rawCanonExposureCompensationEv, 0f)
            assertEquals(0.75f, restored.rawExposureCompensation, 0f)
            assertEquals(source.rawRenderingEngine, restored.rawRenderingEngine)
        }

        val restoredList = CameraPreset.listFromJson(sources.joinToString(prefix = "[", postfix = "]") { it.toJson() })
        assertEquals(persistedStyles, restoredList.map { it.rawCanonPictureStyle })
        assertEquals(sources.map { it.rawCanonExposureCompensationEv }, restoredList.map { it.rawCanonExposureCompensationEv })
    }

    @Test
    fun legacyPresetWithoutCanonStyleDefaultsToStandardOnResave() {
        val legacy = requireNotNull(CameraPreset.fromJson("""{"id":"legacy","name":"Legacy"}"""))

        assertEquals(CanonPictureStyle.Standard.persistedValue, legacy.rawCanonPictureStyle)
        assertEquals(-0.5f, legacy.rawCanonExposureCompensationEv, 0f)
        val restored = requireNotNull(CameraPreset.fromJson(legacy.toJson()))
        assertEquals("standard", restored.rawCanonPictureStyle)
        assertEquals(-0.5f, restored.rawCanonExposureCompensationEv, 0f)
    }

    @Test
    fun canonExposureIsNormalizedBeforeWritingAndAfterReadingPresets() {
        val base = requireNotNull(CameraPreset.fromJson("""{"id":"canon"}"""))
        for ((input, expected) in listOf(-10f to -4f, 10f to 4f, Float.NaN to -0.5f, Float.POSITIVE_INFINITY to -0.5f)) {
            val saved = base.copy(rawCanonExposureCompensationEv = input).toJson()
            val restored = requireNotNull(CameraPreset.fromJson(saved))
            assertEquals(expected, restored.rawCanonExposureCompensationEv, 0f)
        }
        for ((jsonValue, expected) in listOf("-10" to -4f, "10" to 4f, "null" to -0.5f, "\"invalid\"" to -0.5f)) {
            val restored = requireNotNull(CameraPreset.fromJson("""{"id":"canon","rawCanonExposureCompensationEv":$jsonValue}"""))
            assertEquals(expected, restored.rawCanonExposureCompensationEv, 0f)
        }
    }

    @Test
    fun unsupportedCanonStyleUsesExistingPresetCompatibilityDefault() {
        val preset = requireNotNull(CameraPreset.fromJson("""{"id":"future","rawCanonPictureStyle":"future_style"}"""))

        assertEquals("standard", preset.rawCanonPictureStyle)
        assertEquals("standard", requireNotNull(CameraPreset.fromJson(preset.toJson())).rawCanonPictureStyle)
    }

    @Test
    fun colorMatchingPreservesIndependentSwitchesAndDefaultsForOldPresets() {
        val legacy = requireNotNull(CameraPreset.fromJson("""{"id":"legacy","name":"Legacy"}"""))
        assertTrue(legacy.rawLumixColorMatchingEnabled)
        assertTrue(legacy.rawHncsColorMatchingEnabled)
        for ((lumix, hncs) in listOf(false to true, true to false, false to false)) {
            val source = legacy.copy(
                rawLumixColorMatchingEnabled = lumix,
                rawHncsColorMatchingEnabled = hncs,
            )
            val restored = requireNotNull(CameraPreset.fromJson(source.toJson()))
            assertEquals(lumix, restored.rawLumixColorMatchingEnabled)
            assertEquals(hncs, restored.rawHncsColorMatchingEnabled)
        }
    }

    @Test
    fun legacyPalette_isMigratedOnceToCanonicalParameters() {
        val legacyJson = """
            {
                "id": "legacy_palette",
                "name": "Legacy Palette",
                "colorRecipe": {
                    "saturation": 0.8,
                    "paletteX": 1.0,
                    "paletteY": 0.25,
                    "paletteDensity": 0.5,
                    "toneToe": 0.8,
                    "toneShoulder": -0.5,
                    "tonePivot": 0.25
                }
            }
        """.trimIndent()
        val parsed = requireNotNull(CameraPreset.fromJson(legacyJson))
        val saved = parsed.toJson()
        val roundTripped = requireNotNull(CameraPreset.fromJson(saved))
        val parsedList = CameraPreset.listFromJson("[$legacyJson]").single()
        for (preset in listOf(parsed, roundTripped, parsedList)) {
            assertEquals(1.1f, preset.colorRecipe.saturation, 0.0001f)
            assertEquals(0.25f, preset.colorRecipe.tonality, 0.0001f)
        }
        for (field in listOf("paletteX", "paletteY", "paletteDensity", "toneToe", "toneShoulder", "tonePivot")) {
            assertFalse(saved.contains("\"$field\""))
        }
    }

    @Test
    fun canonicalTonality_preventsLegacyPaletteFromBeingAppliedAgain() {
        val preset = requireNotNull(CameraPreset.fromJson("""
            {"id":"canonical","colorRecipe":{
                "saturation":0.8,"tonality":-0.3,
                "paletteX":1.0,"paletteY":0.0,"paletteDensity":1.0
            }}
        """.trimIndent()))
        assertEquals(0.8f, preset.colorRecipe.saturation, 0f)
        assertEquals(-0.3f, preset.colorRecipe.tonality, 0f)
    }

    @Test
    fun legacyPaletteMigration_clampsCoordinatesDensityAndResult() {
        for ((recipe, saturation, tonality) in listOf(
            Triple("""{"saturation":1.8,"paletteX":2,"paletteY":-1,"paletteDensity":2}""", 2f, 1f),
            Triple("""{"saturation":0.2,"paletteX":-1,"paletteY":2,"paletteDensity":1}""", 0f, -1f),
            Triple("""{"saturation":1.2,"paletteX":0,"paletteY":0,"paletteDensity":0}""", 1.2f, 0f),
            Triple("""{"saturation":0.9}""", 0.9f, 0f),
        )) {
            val preset = requireNotNull(CameraPreset.fromJson("""{"id":"legacy","colorRecipe":$recipe}"""))
            assertEquals(saturation, preset.colorRecipe.saturation, 0.0001f)
            assertEquals(tonality, preset.colorRecipe.tonality, 0.0001f)
        }
    }

    @Test
    fun contentReferences_includeAndRemapProfessionalLutSlots() {
        val source = CameraPreset(
            id = "preset_resource_mapping",
            name = "Resource Mapping",
            lutId = "main",
            colorRecipe = ColorRecipeParams.DEFAULT,
            effects = EffectParams.DEFAULT,
            frameId = "frame_source",
            rawBaselineLutId = "raw",
        )

        assertEquals(listOf("main", "raw"), source.referencedLutIds())

        val resolved = source.withResolvedContentReferences(
            lutIdsBySourceKey = mapOf(
                "main" to "imported_main",
                "raw" to "imported_raw",
            ),
            resolvedFrameId = "imported_frame",
        )
        assertEquals("imported_main", resolved.lutId)
        assertEquals("imported_raw", resolved.rawBaselineLutId)
        assertEquals("imported_frame", resolved.frameId)
    }

    @Test
    fun fromJson_readsCurrentRawRenderingEngineField() {
        val source = CameraPreset(
            id = "preset_current_raw_engine",
            name = "Current RAW Engine",
            lutId = null,
            colorRecipe = ColorRecipeParams.DEFAULT.copy(
                clarity = 0.42f,
                sharpness = -0.3f,
            ),
            effects = EffectParams.DEFAULT.copy(clarity = -0.31f),
            ultraHdrGainMapEnabled = false,
            rawRenderingEngine = RawRenderingEngine.Spektrafilm.name,
            rawMaxSharpening = 0.7f,
            rawMaxNoiseReduction = 1.2f,
            rawMaxChromaNoiseReduction = 1.5f,
            rawSpectralFilmStock = "kodak_gold_200",
            rawSpectralFilmPrint = "kodak_2383",
            rawDROMode = "DR400"
        )

        val preset = CameraPreset.fromJson(source.toJson())

        requireNotNull(preset)
        assertEquals(RawRenderingEngine.Spektrafilm.name, preset.rawRenderingEngine)
        assertEquals(0.7f, preset.rawMaxSharpening, 0.0001f)
        assertEquals(1.2f, preset.rawMaxNoiseReduction, 0.0001f)
        assertEquals(1.5f, preset.rawMaxChromaNoiseReduction, 0.0001f)
        assertEquals("kodak_gold_200", preset.rawSpectralFilmStock)
        assertEquals("kodak_2383", preset.rawSpectralFilmPrint)
        assertEquals("DR400", preset.rawDROMode)
        assertFalse(preset.ultraHdrGainMapEnabled)
        assertEquals(0.42f, preset.colorRecipe.clarity, 0.0001f)
        assertEquals(-0.3f, preset.colorRecipe.sharpness, 0.0001f)
        assertEquals(-0.31f, preset.effects.clarity, 0.0001f)
    }

    @Test
    fun fromJson_ignoresLegacyRawDetailFields() {
        val preset = CameraPreset.fromJson(
            """
            {
              "id": "preset_legacy_raw_detail",
              "name": "Legacy RAW Detail",
              "rawSharpening": 0.1,
              "rawMaxSharpening": 0.7,
              "rawNoiseReduction": 0.2,
              "rawChromaNoiseReduction": 0.3
            }
            """.trimIndent()
        )

        requireNotNull(preset)
        assertEquals(1f, preset.rawMaxSharpening, 0f)
        assertEquals(RawDenoiseDefaults.RAW_MAX_LUMA_STRENGTH, preset.rawMaxNoiseReduction, 0f)
        assertEquals(
            RawDenoiseDefaults.RAW_MAX_CHROMA_STRENGTH,
            preset.rawMaxChromaNoiseReduction,
            0f,
        )
        val json = preset.toJson()
        assertFalse(json.contains("\"rawSharpening\""))
        assertFalse(json.contains("\"rawMaxSharpening\""))
        assertFalse(json.contains("\"rawNoiseReduction\""))
        assertFalse(json.contains("\"rawChromaNoiseReduction\""))
    }

    @Test
    fun fromJson_ignoresRemovedHdrDynamicRangeFields() {
        val preset = CameraPreset.fromJson(
            """
            {
              "id": "preset_legacy_photon",
              "name": "Legacy Photon",
              "rawPhotonHdr": true,
              "rawPhotonPgtmToneMap": true,
              "rawGooglePixelToneMap": true,
              "rawAutoExposure": true,
              "rawOppoMasterToneMap": true
            }
            """.trimIndent()
        )

        requireNotNull(preset)
        val json = preset.toJson()
        assertFalse(json.contains("rawPhotonHdr"))
        assertFalse(json.contains("rawPhotonPgtmToneMap"))
        assertFalse(json.contains("rawGooglePixelToneMap"))
        assertFalse(json.contains("rawAutoExposure"))
        assertFalse(json.contains("rawOppoMasterToneMap"))
    }

    @Test
    fun fromJson_normalizesNoneLutSentinelToNull() {
        val preset = CameraPreset.fromJson(
            """
            {
              "id": "preset_without_lut",
              "name": "No LUT",
              "lutId": "none",
              "colorRecipe": {},
              "effects": {}
            }
            """.trimIndent()
        )

        requireNotNull(preset)
        assertNull(preset.lutId)
        assertFalse(preset.toJson().contains("\"lutId\":\"none\""))
    }

    @Test
    fun fromJson_ignoresLegacyNonProfessionalFields() {
        val preset = CameraPreset.fromJson(
            """
            {
              "id": "preset_legacy_capture_fields",
              "name": "Legacy Capture Fields",
              "lutId": "standard",
              "useRaw": true,
              "useJpgMax": true,
              "useRawMax": false,
              "jpgBaselineLutId": "jpg_baseline",
              "rawBaselineLutId": "raw_baseline",
              "phantomBaselineLutId": "phantom_baseline",
              "colorRecipe": {},
              "effects": {}
            }
            """.trimIndent()
        )

        requireNotNull(preset)
        assertEquals("raw_baseline", preset.rawBaselineLutId)
        val json = preset.toJson()
        assertFalse(json.contains("\"useRaw\""))
        assertFalse(json.contains("\"useJpgMax\""))
        assertFalse(json.contains("\"useRawMax\""))
        assertFalse(json.contains("\"jpgBaselineLutId\""))
        assertFalse(json.contains("\"phantomBaselineLutId\""))
    }

    @Test
    fun listFromJson_ignoresUnknownFieldsAndUsesCurrentDefaults() {
        val presets = CameraPreset.listFromJson(
            """
            [
              {
                "id": "preset_1",
                "name": "Legacy Preset",
                "rawSpectralFilmEnabled": true,
                "unknownFutureField": "ignored",
                "colorRecipe": {
                  "exposure": 0.25,
                  "flash": 0.15,
                  "gradingShadowHue": 0.08,
                  "gradingShadowAmount": 0.22,
                  "gradingShadowLuminance": -0.11,
                  "gradingMidtoneHue": 0.31,
                  "gradingMidtoneAmount": 0.44,
                  "gradingMidtoneLuminance": 0.09,
                  "gradingHighlightHue": 0.58,
                  "gradingHighlightAmount": 0.66,
                  "gradingHighlightLuminance": 0.17,
                  "gradingBalance": -0.18,
                  "gradingBlending": 0.72,
                  "unknownColorField": 10
                },
                "effects": {
                  "vignette": -0.2,
                  "flash": 0.65,
                  "hdf": 0.7
                }
              }
            ]
            """.trimIndent()
        )

        assertEquals(1, presets.size)
        val preset = presets.first()
        assertEquals("preset_1", preset.id)
        assertEquals("Legacy Preset", preset.name)
        assertEquals(RawRenderingEngine.Standard.name, preset.rawRenderingEngine)
        assertEquals(AspectRatio.RATIO_4_3.name, preset.aspectRatio)
        assertFalse(preset.ultraHdrGainMapEnabled)
        assertEquals(1f, preset.rawMaxSharpening, 0f)
        assertEquals(
            RawDenoiseDefaults.RAW_MAX_LUMA_STRENGTH,
            preset.rawMaxNoiseReduction,
            0f,
        )
        assertEquals(
            RawDenoiseDefaults.RAW_MAX_CHROMA_STRENGTH,
            preset.rawMaxChromaNoiseReduction,
            0f,
        )
        assertEquals(0.25f, preset.colorRecipe.exposure, 0.0001f)
        assertEquals(1f, preset.colorRecipe.contrast, 0.0001f)
        assertEquals(1f, preset.colorRecipe.saturation, 0.0001f)
        assertEquals(0f, preset.colorRecipe.tonality, 0.0001f)
        assertEquals(1f, preset.colorRecipe.lutIntensity, 0.0001f)
        assertEquals(0.15f, preset.colorRecipe.flash, 0.0001f)
        assertEquals(0.08f, preset.colorRecipe.gradingShadowHue, 0.0001f)
        assertEquals(0.22f, preset.colorRecipe.gradingShadowAmount, 0.0001f)
        assertEquals(-0.11f, preset.colorRecipe.gradingShadowLuminance, 0.0001f)
        assertEquals(0.31f, preset.colorRecipe.gradingMidtoneHue, 0.0001f)
        assertEquals(0.44f, preset.colorRecipe.gradingMidtoneAmount, 0.0001f)
        assertEquals(0.09f, preset.colorRecipe.gradingMidtoneLuminance, 0.0001f)
        assertEquals(0.58f, preset.colorRecipe.gradingHighlightHue, 0.0001f)
        assertEquals(0.66f, preset.colorRecipe.gradingHighlightAmount, 0.0001f)
        assertEquals(0.17f, preset.colorRecipe.gradingHighlightLuminance, 0.0001f)
        assertEquals(-0.18f, preset.colorRecipe.gradingBalance, 0.0001f)
        assertEquals(0.72f, preset.colorRecipe.gradingBlending, 0.0001f)
        assertEquals(-0.2f, preset.effects.vignette, 0.0001f)
        assertEquals(0.65f, preset.effects.flash, 0.0001f)
        assertEquals(0f, preset.effects.hdf, 0.0001f)
    }

    @Test
    fun listFromJson_skipsInvalidItemsWithoutDroppingValidPresets() {
        val presets = CameraPreset.listFromJson(
            """
            [
              { "name": "Missing ID" },
              {
                "id": "preset_2",
                "name": "Valid Preset",
                "rawColorEngine": "Spektrafilm",
                "rawDROMode": "DR400",
                "useRaw": true
              }
            ]
            """.trimIndent()
        )

        assertEquals(1, presets.size)
        assertEquals("preset_2", presets.first().id)
        assertEquals(RawRenderingEngine.Spektrafilm.name, presets.first().rawRenderingEngine)
        assertEquals("DR400", presets.first().rawDROMode)
    }

    @Test
    fun fromJson_defaultsUnsupportedCurrentFieldValues() {
        val preset = CameraPreset.fromJson(
            """
            {
              "id": "preset_3",
              "name": "Future Values",
              "aspectRatio": "FUTURE_RATIO",
              "rawColorEngine": "FutureEngine",
              "rawDROMode": "DR800",
              "lutId": null,
              "frameId": null
            }
            """.trimIndent()
        )

        requireNotNull(preset)
        assertEquals(AspectRatio.RATIO_4_3.name, preset.aspectRatio)
        assertEquals(RawRenderingEngine.Standard.name, preset.rawRenderingEngine)
        assertEquals("OFF", preset.rawDROMode)
        assertNull(preset.lutId)
        assertNull(preset.frameId)
    }
}
