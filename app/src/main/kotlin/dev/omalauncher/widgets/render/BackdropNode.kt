package dev.omalauncher.widgets.render

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.omalauncher.graphics.decodeForScreen
import dev.omalauncher.theme.BackdropCapture
import dev.omalauncher.theme.LauncherStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.WeakHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
internal fun useLiveBackdrop(active: Boolean) {
    DisposableEffect(active) {
        val release = if (active) BackdropCapture.request() else null
        onDispose { release?.invoke() }
    }
}

@Composable
internal fun BackdropNode(
    p: Props,
    modifier: Modifier,
) {
    p.inst.usesBackdrop = true
    val backdrop = LocalBackdrop.current
    val file = backdrop?.file()
    val live = backdrop?.live?.invoke()
    val liveWanted = backdrop?.liveWanted?.invoke() == true
    useLiveBackdrop(liveWanted)
    val context = LocalContext.current
    val density = LocalDensity.current
    val blurDp = p.float("blur", 0f)()
    val image by produceState<ImageBitmap?>(null, file, live, blurDp) {
        val f = file
        val l = live
        val radius = if (blurDp > 0) FrostCache.radius(blurDp.toDouble(), density.density) else 0
        value =
            when {
                l != null && radius > 0 -> withContext(Dispatchers.Default) { LiveFrost.blur(l, radius) }
                l != null -> l
                f == null -> null
                radius > 0 -> FrostCache.get(f, radius, context)
                else -> withContext(Dispatchers.IO) { decodeForScreen(f, context)?.asImageBitmap() }
            }
    }
    val img = image
    if (img == null) {
        Spacer(modifier)
        return
    }
    val corner = p.float("radius", if (p.has("border")) 8f * LauncherStyle.cornerScale else 0f)
    val tint = p.observe("tint")?.let { p.color(it) }
    val mix = p.float("mix", 1f)()
    Box(modifier.then(BackdropElement(img, backdrop?.offset ?: { 0.5f }, corner, tint, mix)))
}

private object LiveFrost {
    private val cache = WeakHashMap<ImageBitmap, HashMap<Int, ImageBitmap>>()

    fun blur(
        image: ImageBitmap,
        radius: Int,
    ): ImageBitmap {
        synchronized(cache) { cache[image]?.get(radius)?.let { return it } }
        val result =
            runCatching {
                val src = image.asAndroidBitmap()
                val w = src.width
                val h = src.height
                val px = IntArray(w * h)
                src.getPixels(px, 0, w, 0, 0, w, h)
                FrostCache.blur(px, w, h, radius)
                Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).asImageBitmap()
            }.getOrNull() ?: image
        synchronized(cache) {
            if (cache.size > 8) cache.clear()
            cache.getOrPut(image) { HashMap() }[radius] = result
        }
        return result
    }
}

private data class BackdropElement(
    val image: ImageBitmap,
    val offset: () -> Float,
    val corner: () -> Float,
    val tint: Color?,
    val mix: Float,
) : ModifierNodeElement<BackdropDrawNode>() {
    override fun create() = BackdropDrawNode(image, offset, corner, tint, mix)

    override fun update(node: BackdropDrawNode) {
        node.image = image
        node.offset = offset
        node.corner = corner
        node.tint = tint
        node.mix = mix
        node.invalidateDraw()
    }
}

private class BackdropDrawNode(
    var image: ImageBitmap,
    var offset: () -> Float,
    var corner: () -> Float,
    var tint: Color?,
    var mix: Float,
) : Modifier.Node(),
    DrawModifierNode,
    GlobalPositionAwareModifierNode {
    private val clip = Path()

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) = invalidateDraw()

    override fun ContentDrawScope.draw() {
        val coords = requireLayoutCoordinates()
        val pos = coords.positionInWindow()
        val screen = coords.findRootCoordinates().size
        val img = image
        val bw = img.width.toFloat()
        val bh = img.height.toFloat()
        val scale = max(screen.width / bw, screen.height / bh)
        val srcW = screen.width / scale
        val srcH = screen.height / scale
        val travel = min(bw - srcW, srcW / 2)
        val left = (bw - srcW - travel) / 2 + travel * offset().coerceIn(0f, 1f)
        val top = (bh - srcH) / 2
        val r = corner().dp.toPx()
        clip.reset()
        clip.addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(r)))
        clipPath(clip) {
            drawImage(
                img,
                dstOffset = IntOffset((-left * scale - pos.x).roundToInt(), (-top * scale - pos.y).roundToInt()),
                dstSize = IntSize((bw * scale).roundToInt(), (bh * scale).roundToInt()),
                filterQuality = FilterQuality.Low,
            )
            val t = tint
            if (t != null) {
                val m = mix.coerceIn(0f, 1f)
                if (m > 0f) drawRect(t.copy(alpha = t.alpha * m))
            }
        }
    }
}
