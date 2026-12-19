package dev.omalauncher.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import dev.omalauncher.Runtime
import dev.omalauncher.graphics.drawWallpaper
import dev.omalauncher.theme.BackdropCapture
import dev.omalauncher.theme.Palette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A tile that draws with the backdrop must stay out of the composite it samples. The capture
 * layer replays the tile's cached RenderNode display lists, so a flag checked while recording
 * cannot hide it. Its bounds are painted over with the plain background in the composite
 * instead, which breaks the feedback loop of the tile sampling its own last frame.
 */
internal class BackdropHole {
    @Volatile
    var coordinates: LayoutCoordinates? = null

    @Volatile
    var usesBackdrop: () -> Boolean = { false }
}

internal class BackdropHoles {
    private val holes = ArrayList<BackdropHole>()

    fun add(hole: BackdropHole) {
        if (hole !in holes) holes.add(hole)
    }

    fun remove(hole: BackdropHole) {
        holes.remove(hole)
    }

    fun rects(): List<Rect> =
        holes.mapNotNull { hole ->
            if (!hole.usesBackdrop()) return@mapNotNull null
            val coords = hole.coordinates?.takeIf { it.isAttached } ?: return@mapNotNull null
            coords.boundsInRoot()
        }
}

internal val LocalBackdropHoles = staticCompositionLocalOf<BackdropHoles?> { null }

@Composable
internal fun CompositeBackdropHost(
    runtime: Runtime,
    state: LauncherState,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    val layer = rememberGraphicsLayer()
    val holes = remember { BackdropHoles() }
    val wanted = BackdropCapture.wanted
    val tick = remember { mutableIntStateOf(0) }
    val last = remember { intArrayOf(-1) }
    LaunchedEffect(wanted) {
        if (!wanted) return@LaunchedEffect
        while (true) {
            tick.intValue++
            withFrameNanos { }
            withFrameNanos { }
            if (layer.size.width > 0 && layer.size.height > 0) {
                val frame =
                    try {
                        layer.toImageBitmap()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        null
                    }
                if (frame != null) BackdropCapture.publishComposite(frame)
            }
            delay(COMPOSITE_FRAME_MS)
        }
    }
    CompositionLocalProvider(LocalBackdropHoles provides holes) {
        Box(
            modifier.drawWithContent {
                val t = tick.intValue
                if (wanted && t != last[0] && size.width > 0 && size.height > 0) {
                    last[0] = t
                    val live = runtime.themes.liveWallpaperActive
                    val liveFrame = if (live) BackdropCapture.wallpaperFrame else null
                    val wallpaper = if (live) null else runtime.themes.wallpaper
                    val offset = state.wallpaperOffset
                    val cutouts = holes.rects()
                    layer.record {
                        // With our live wallpaper active the window is transparent and the content
                        // has no wallpaper of its own, so the captured layer paints it first.
                        if (live) {
                            if (liveFrame != null) drawCover(liveFrame) else drawRect(Palette.background)
                        }
                        this@drawWithContent.drawContent()
                        for (rect in cutouts) {
                            clipRect(rect.left, rect.top, rect.right, rect.bottom) {
                                drawRect(Palette.background)
                                when {
                                    liveFrame != null -> drawCover(liveFrame)
                                    wallpaper != null -> drawWallpaper(wallpaper, offset)
                                }
                            }
                        }
                    }
                }
                drawContent()
            },
        ) { content() }
    }
}

private fun DrawScope.drawCover(image: ImageBitmap) {
    val scale = max(size.width / image.width.toFloat(), size.height / image.height.toFloat())
    val w = (image.width * scale).roundToInt()
    val h = (image.height * scale).roundToInt()
    drawImage(
        image,
        dstOffset = IntOffset(((size.width - w) / 2).roundToInt(), ((size.height - h) / 2).roundToInt()),
        dstSize = IntSize(w, h),
        filterQuality = FilterQuality.Low,
    )
}

private const val COMPOSITE_FRAME_MS = 100L
