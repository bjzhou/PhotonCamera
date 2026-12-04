package com.hinnka.mycamera.processor

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hinnka.mycamera.ml.RelativeDepthMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OglBokehProcessorShaderTest {
    @Test
    fun productionBokehShadersCompileAndLinkOnDevice() {
        val processor = OglBokehProcessor()
        try {
            invokePrivate(processor, "initEGL", 32, 32)
            invokePrivate(processor, "initGL", 10, false)

            assertTrue(readPrivateInt(processor, "guidedPrefilterProgramId") != 0)
            assertTrue(readPrivateInt(processor, "guidedApplyProgramId") != 0)
            assertTrue(readPrivateInt(processor, "focalSamplesProgramId") != 0)
            assertTrue(readPrivateInt(processor, "depthMedianMetaProgramId") != 0)
            assertTrue(readPrivateInt(processor, "depthMedianSlidingProgramId") != 0)
            assertTrue(readPrivateInt(processor, "depthMedianTileProgramId") != 0)
            assertTrue(readPrivateInt(processor, "bandCoverageProgramId") != 0)
            assertTrue(readPrivateInt(processor, "scatterProgramId") != 0)
            assertTrue(readPrivateInt(processor, "storeProgramId") != 0)
        } finally {
            invokePrivate(processor, "releaseGL")
        }
    }

    @Test
    fun productionBokehPipelineRendersThroughFullResolutionComposite() {
        val input = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(96, 128, 160))
        }
        val depth = RelativeDepthMap(16, 16, FloatArray(16 * 16) { 0.5f })
        val result = try {
            OglBokehProcessor().applyBokeh(
                originalImage = input,
                lowResDepthMap = depth,
                focusX = 0.5f,
                focusY = 0.5f,
                aperture = 1.4f,
            )
        } finally {
            input.recycle()
        }

        assertNotNull(result)
        assertEquals(64, result?.width)
        assertEquals(48, result?.height)
        result?.recycle()
    }

    @Test
    fun compactPointLightExpandsIntoAVisibleCircularDisc() {
        val width = 512
        val height = 384
        val background = Color.rgb(28, 50, 24)
        val input = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            eraseColor(background)
            val lightX = 130
            val lightY = 96
            for (y in lightY - 2..lightY + 2) {
                for (x in lightX - 2..lightX + 2) {
                    if ((x - lightX) * (x - lightX) + (y - lightY) * (y - lightY) <= 4) {
                        setPixel(x, y, Color.WHITE)
                    }
                }
            }
        }
        val depth = RelativeDepthMap(128, 96, FloatArray(128 * 96) { index ->
            if (index / 128 in 42..54 && index % 128 in 58..70) 0.9f else 0.1f
        })

        val inputBrightBounds = brightBounds(input, background, 12)
        val result = try {
            OglBokehProcessor().applyBokeh(
                originalImage = input,
                lowResDepthMap = depth,
                focusX = 0.5f,
                focusY = 0.5f,
                aperture = 1.2f,
                bokehStyle = BokehStyle.NATURAL,
            )
        } finally {
            input.recycle()
        }

        assertNotNull(result)
        val output = checkNotNull(result)
        try {
            val outputBrightBounds = brightBounds(output, background, 12)
            assertTrue(
                "point-light footprint must expand beyond the source",
                outputBrightBounds.count >= inputBrightBounds.count * 2,
            )
            assertTrue(
                "expanded footprint must have visible width",
                outputBrightBounds.width >= inputBrightBounds.width + 4,
            )
            assertTrue(
                "expanded footprint must have visible height",
                outputBrightBounds.height >= inputBrightBounds.height + 4,
            )
            val aspect = outputBrightBounds.width.toFloat() / outputBrightBounds.height
            assertTrue(
                "expanded footprint must remain circular: aspect=$aspect",
                aspect in 0.72f..1.38f,
            )
        } finally {
            output.recycle()
        }
    }

    @Test
    fun backgroundBokehDiscDoesNotCoverNearForeground() {
        val width = 384
        val height = 288
        val background = Color.rgb(28, 50, 24)
        val lightX = 120
        val lightY = 90
        val foregroundEdge = 124
        val foreground = Color.rgb(16, 22, 35)
        val occluderX = foregroundEdge + 2
        val input = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            eraseColor(background)
            for (y in 0 until height) {
                for (x in foregroundEdge until width) {
                    setPixel(x, y, foreground)
                }
            }
            for (y in lightY - 2..lightY + 2) {
                for (x in lightX - 2..lightX + 2) {
                    if ((x - lightX) * (x - lightX) + (y - lightY) * (y - lightY) <= 4) {
                        setPixel(x, y, Color.rgb(235, 240, 190))
                    }
                }
            }
        }
        val depthWidth = 96
        val depthHeight = 72
        val depth = RelativeDepthMap(depthWidth, depthHeight, FloatArray(depthWidth * depthHeight) { index ->
            val x = index % depthWidth
            if (x * width >= foregroundEdge * depthWidth) 0.9f else 0.1f
        })

        val result = try {
            OglBokehProcessor().applyBokeh(
                originalImage = input,
                lowResDepthMap = depth,
                focusX = 0.5f,
                focusY = 0.5f,
                aperture = 1.2f,
                bokehStyle = BokehStyle.NATURAL,
            )
        } finally {
            input.recycle()
        }

        assertNotNull(result)
        val output = checkNotNull(result)
        try {
            assertTrue(
                "near foreground must occlude the background light disc",
                luma(output.getPixel(occluderX, lightY)) <= luma(foreground) + 12,
            )
        } finally {
            output.recycle()
        }
    }

    private data class BrightBounds(
        val count: Int,
        val minX: Int,
        val minY: Int,
        val maxX: Int,
        val maxY: Int,
    ) {
        val width: Int get() = maxX - minX + 1
        val height: Int get() = maxY - minY + 1
    }

    private fun brightBounds(bitmap: Bitmap, background: Int, threshold: Int): BrightBounds {
        val backgroundLuma = luma(background)
        var count = 0
        var minX = bitmap.width
        var minY = bitmap.height
        var maxX = -1
        var maxY = -1
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                if (luma(bitmap.getPixel(x, y)) >= backgroundLuma + threshold) {
                    count++
                    minX = minOf(minX, x)
                    minY = minOf(minY, y)
                    maxX = maxOf(maxX, x)
                    maxY = maxOf(maxY, y)
                }
            }
        }
        assertTrue("expected at least one bright pixel", count > 0)
        return BrightBounds(count, minX, minY, maxX, maxY)
    }

    private fun luma(color: Int): Int {
        return (
            Color.red(color) * 54 +
                Color.green(color) * 183 +
                Color.blue(color) * 19
            ) / 256
    }

    private fun invokePrivate(target: Any, methodName: String, vararg args: Any): Any? {
        return target.javaClass.declaredMethods.first {
            it.name == methodName && it.parameterCount == args.size
        }.run {
            isAccessible = true
            invoke(target, *args)
        }
    }

    private fun readPrivateInt(target: Any, fieldName: String): Int {
        return target.javaClass.getDeclaredField(fieldName).run {
            isAccessible = true
            getInt(target)
        }
    }
}
