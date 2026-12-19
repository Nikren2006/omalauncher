package dev.omalauncher.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import dev.omalauncher.Runtime
import dev.omalauncher.theme.BackdropCapture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
internal fun CompositeBackdropHost(
    runtime: Runtime,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    val layer = rememberGraphicsLayer()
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
    Box(
        modifier.drawWithContent {
            val t = tick.intValue
            if (wanted && t != last[0] && size.width > 0 && size.height > 0) {
                last[0] = t
                val base = if (runtime.themes.liveBackdrop) BackdropCapture.wallpaperFrame else null
                BackdropCapture.capturing = true
                try {
                    layer.record {
                        if (base != null) {
                            val scale = max(this.size.width / base.width.toFloat(), this.size.height / base.height.toFloat())
                            val w = (base.width * scale).roundToInt()
                            val h = (base.height * scale).roundToInt()
                            drawImage(
                                base,
                                dstOffset = IntOffset(((this.size.width - w) / 2).roundToInt(), ((this.size.height - h) / 2).roundToInt()),
                                dstSize = IntSize(w, h),
                                filterQuality = FilterQuality.Low,
                            )
                        }
                        this@drawWithContent.drawContent()
                    }
                } finally {
                    BackdropCapture.capturing = false
                }
            }
            drawContent()
        },
    ) { content() }
}

private const val COMPOSITE_FRAME_MS = 100L
