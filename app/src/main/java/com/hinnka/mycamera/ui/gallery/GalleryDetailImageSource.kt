package com.hinnka.mycamera.ui.gallery

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect as BitmapRect
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ScaleFactor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import com.hinnka.mycamera.gallery.DetailTileSource
import com.hinnka.mycamera.utils.PLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import me.saket.telephoto.ExperimentalTelephotoApi
import me.saket.telephoto.subsamplingimage.ImageBitmapOptions
import me.saket.telephoto.subsamplingimage.SubSamplingImage
import me.saket.telephoto.subsamplingimage.SubSamplingImageSource
import me.saket.telephoto.subsamplingimage.SubSamplingImageState
import me.saket.telephoto.subsamplingimage.internal.ImageRegionDecoder
import me.saket.telephoto.subsamplingimage.rememberSubSamplingImageState
import me.saket.telephoto.subsamplingimage.util.canBeSubSampled
import me.saket.telephoto.zoomable.DoubleClickToZoomListener
import me.saket.telephoto.zoomable.Viewport
import me.saket.telephoto.zoomable.ZoomableContentLocation
import me.saket.telephoto.zoomable.ZoomableContentTransformation
import me.saket.telephoto.zoomable.ZoomableState
import me.saket.telephoto.zoomable.spatial.CoordinateSpace
import me.saket.telephoto.zoomable.zoomable
import okio.Path.Companion.toPath
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.math.min

private const val GALLERY_CONTENT_LONG_EDGE = 4096f

@Composable
internal fun GalleryDetailImageViewport(
    bitmap: Bitmap,
    tiles: GalleryDetailTiles?,
    zoom: ZoomableState,
    description: String,
    onDoubleClick: DoubleClickToZoomListener,
    modifier: Modifier = Modifier,
) {
    zoom.autoApplyTransformations = false
    val preview = remember(bitmap) { bitmap.asImageBitmap() }
    // Keep gesture coordinates independent of the preview and decoder pixel dimensions.
    val contentSize = remember(preview.width, preview.height) {
        val scale = GALLERY_CONTENT_LONG_EDGE / maxOf(preview.width, preview.height)
        Size(preview.width * scale, preview.height * scale)
    }
    zoom.setContentLocation(ZoomableContentLocation.unscaledAndTopLeftAligned(contentSize))

    val tileState = tiles?.let { rememberGalleryDetailTiles(it, zoom, bitmap) }
    var tilesPresented by remember(tileState) { mutableStateOf(false) }
    LaunchedEffect(tileState) {
        if (tileState == null) return@LaunchedEffect
        snapshotFlow { tileState.isImageDisplayedInFullQuality }.first { it }
        tilesPresented = true
    }

    Box(
        modifier = modifier
            .zoomable(state = zoom, onDoubleClick = onDoubleClick)
            .semantics {
                contentDescription = description
                role = Role.Image
            }
            .drawWithContent {
                // The first visible tiles must cover the zoomed viewport before they replace
                // the bitmap. Once presented, the tile layer handles panning across new tiles.
                if (tileState != null &&
                    (tileState.isImageDisplayedInFullQuality || tilesPresented && tileState.isImageDisplayed)
                ) {
                    drawContent()
                    return@drawWithContent
                }
                val bounds = zoom.detailImageBounds()
                if (bounds.isEmpty) return@drawWithContent
                withTransform({
                    translate(bounds.left, bounds.top)
                    scale(bounds.width / preview.width, bounds.height / preview.height, pivot = Offset.Zero)
                }) {
                    drawImage(preview)
                }
            },
    ) {
        if (tileState != null) {
            SubSamplingImage(tileState, contentDescription = null, modifier = Modifier.matchParentSize())
        }
    }
}

// The public overload lets the decoder's pixel dimensions replace the gesture coordinate space.
// Telephoto 0.18 also uses this overload internally for callers supplying their own transform.
@Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
@Composable
private fun rememberGalleryDetailTiles(
    source: GalleryDetailTiles,
    zoom: ZoomableState,
    bitmap: Bitmap,
): SubSamplingImageState = rememberSubSamplingImageState(
    imageSource = source,
    transformation = { source.transformation(zoom) },
    imageOptions = remember(bitmap) { ImageBitmapOptions(from = bitmap) },
)

@OptIn(ExperimentalTelephotoApi::class)
internal fun ZoomableState.detailImageBounds(): Rect = with(coordinateSystem) {
    contentBounds(clipToViewport = false).rectIn(CoordinateSpace.Viewport)
}

internal suspend fun DetailTileSource.displayInGallery(
    context: Context,
    preview: Bitmap,
    allowHdrWindow: Boolean,
    onReady: suspend (GalleryDetailTiles) -> Unit,
) {
    val lease = retain() ?: return
    lease.use {
        val hdrPreview = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && preview.hasGainmap()
        for (candidate in listOf(uri) + fallbackUris) {
            val path = candidate.path?.takeIf { candidate.scheme == ContentResolver.SCHEME_FILE }
            val source = when (candidate.scheme) {
                ContentResolver.SCHEME_FILE -> {
                    val file = path?.takeIf { File(it).isAbsolute } ?: continue
                    SubSamplingImageSource.file(file.toPath())
                }
                ContentResolver.SCHEME_CONTENT -> SubSamplingImageSource.contentUri(candidate)
                else -> continue
            }
            val samplingBorder = try {
                if (!source.canBeSubSampled(context)) continue
                detailTileSamplingBorder(context, candidate, path, requireHdr = allowHdrWindow && (isHdr || hdrPreview))
            } catch (e: IOException) {
                PLog.w("GalleryDetailImage", "Unable to open detail tiles", e)
                null
            } catch (e: SecurityException) {
                PLog.w("GalleryDetailImage", "Unable to read detail tiles", e)
                null
            } catch (e: IllegalArgumentException) {
                PLog.w("GalleryDetailImage", "Invalid detail image source", e)
                null
            }
            if (samplingBorder != null) {
                onReady(GalleryDetailTiles(source, samplingBorder))
                awaitCancellation()
            }
        }
    }
}

internal class GalleryDetailTiles(
    private val source: SubSamplingImageSource,
    private val samplingBorder: Int,
) : SubSamplingImageSource by source {
    private var imageSize by mutableStateOf(IntSize.Zero)

    fun transformation(zoom: ZoomableState): ZoomableContentTransformation {
        val transformation = zoom.contentTransformation
        val size = imageSize
        if (!transformation.isSpecified || size.width <= 0 || size.height <= 0) return transformation
        val bounds = zoom.detailImageBounds()
        return object : ZoomableContentTransformation by transformation {
            override val scale = ScaleFactor(bounds.width / size.width, bounds.height / size.height)
            override val offset = bounds.topLeft
        }
    }

    override suspend fun decoder(): ImageRegionDecoder.Factory {
        val factory = source.decoder()
        return ImageRegionDecoder.Factory { params ->
            val decoder = factory.create(params)
            imageSize = decoder.imageSize
            object : ImageRegionDecoder by decoder {
                override suspend fun decodeRegion(region: IntRect, sampleSize: Int): ImageRegionDecoder.DecodeResult {
                    val paddedRegion = region.withSamplingBorder(decoder.imageSize, sampleSize, samplingBorder)
                    val tile = decoder.decodeRegion(paddedRegion, sampleSize)
                    if (paddedRegion == region && !tile.hasUltraHdrContent) return tile
                    val painter = if (paddedRegion == region) tile.painter else GalleryDetailTilePainter(
                        painter = tile.painter,
                        region = region,
                        paddedRegion = paddedRegion,
                    )
                    // MainActivity controls the HDR window. Keep gainmaps on the decoded bitmaps.
                    return ImageRegionDecoder.DecodeResult(painter, hasUltraHdrContent = false)
                }
            }
        }
    }
}

/** Give the bitmap filter real neighboring pixels and keep the original nonoverlapping draw bounds. */
private fun IntRect.withSamplingBorder(imageSize: IntSize, sampleSize: Int, border: Int): IntRect {
    if (left == 0 && top == 0 && right == imageSize.width && bottom == imageSize.height) return this
    // Use a common sampling grid so adjacent reduced regions read the same source samples.
    val sample = sampleSize.coerceAtLeast(1).toLong()
    val padding = sample * border
    fun before(edge: Int) = (edge / sample * sample - padding).coerceAtLeast(0).toInt()
    fun after(edge: Int, limit: Int) =
        (((edge + sample - 1) / sample) * sample + padding).coerceAtMost(limit.toLong()).toInt()
    return IntRect(
        left = before(left),
        top = before(top),
        right = after(right, imageSize.width),
        bottom = after(bottom, imageSize.height),
    )
}

private class GalleryDetailTilePainter(
    private val painter: Painter,
    private val region: IntRect,
    private val paddedRegion: IntRect,
) : Painter() {
    override val intrinsicSize = Size(region.width.toFloat(), region.height.toFloat())
    private var bitmapAlpha = 1f
    private var bitmapColorFilter: ColorFilter? = null

    override fun applyAlpha(alpha: Float): Boolean {
        bitmapAlpha = alpha
        return true
    }

    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
        bitmapColorFilter = colorFilter
        return true
    }

    override fun DrawScope.onDraw() {
        val scaleX = size.width / region.width
        val scaleY = size.height / region.height
        clipRect {
            translate(
                left = (paddedRegion.left - region.left) * scaleX,
                top = (paddedRegion.top - region.top) * scaleY,
            ) {
                with(painter) {
                    draw(
                        size = Size(paddedRegion.width * scaleX, paddedRegion.height * scaleY),
                        alpha = bitmapAlpha,
                        colorFilter = bitmapColorFilter,
                    )
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
private suspend fun detailTileSamplingBorder(
    context: Context,
    uri: Uri,
    path: String?,
    requireHdr: Boolean,
): Int? = withContext(Dispatchers.IO) {
    val descriptor = if (path != null) {
        ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)
    } else {
        try {
            context.contentResolver.openFileDescriptor(uri, "r")
        } catch (_: FileNotFoundException) {
            // A provider can offer an asset slice or encoded stream in place of a standalone file.
            return@withContext 1
        }
    } ?: return@withContext null
    descriptor.use { fd ->
        if (fd.statSize < 0L) return@use 1
        val decoder = BitmapRegionDecoder.newInstance(fd.fileDescriptor, false)
        try {
            if (requireHdr && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val bounds = BitmapRect(0, 0, min(decoder.width, 512), min(decoder.height, 512))
                val tile = decoder.decodeRegion(bounds, BitmapFactory.Options()) ?: return@use null
                try {
                    val gainmap = tile.gainmap?.gainmapContents ?: return@use null
                    // One gainmap texel may cover several base-image texels.
                    maxOf(
                        (tile.width - 1) / gainmap.width + 1,
                        (tile.height - 1) / gainmap.height + 1,
                    )
                } finally {
                    tile.recycle()
                }
            } else {
                1
            }
        } finally {
            decoder.recycle()
        }
    }
}
