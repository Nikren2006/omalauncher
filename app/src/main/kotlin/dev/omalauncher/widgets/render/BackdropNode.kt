package dev.omalauncher.widgets.render

import android.graphics.Bitmap
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.positionInRoot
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

@RequiresApi(Build.VERSION_CODES.S)
private fun blurEffect(radius: Float): RenderEffect = BlurEffect(radius, radius, TileMode.Clamp)

@Composable
internal fun BackdropNode(
    p: Props,
    modifier: Modifier,
) {
    val backdrop = LocalBackdrop.current
    val file = backdrop?.file()
    val live = backdrop?.live?.invoke()
    val liveWanted = backdrop?.liveWanted?.invoke() == true
    useLiveBackdrop(liveWanted)
    val context = LocalContext.current
    val density = LocalDensity.current
    val blurDp = p.float("blur", 0f)()
    // Live wallpaper frames change every frame they are published: blur them on the GPU as the
    // tile draws instead of blurring the whole frame on the CPU for every tile that uses it.
    val liveBlur = live != null && blurDp > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val directLive = live != null && (liveBlur || blurDp <= 0f)
    val produced by produceState<ImageBitmap?>(null, file, if (directLive) null else live, blurDp) {
        if (directLive) return@produceState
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
    val img = if (directLive) live else produced
    if (img == null) {
        Spacer(modifier)
        return
    }
    val corner = p.float("radius", if (p.has("border")) 8f * LauncherStyle.cornerScale else 0f)
    val tint = p.observe("tint")?.let { p.color(it) }
    val mix = p.float("mix", 1f)()
    val shape = RoundedCornerShape(corner().dp)
    val effect =
        if (liveBlur) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) blurEffect(with(density) { blurDp.dp.toPx() }) else null
        } else {
            null
        }
    Box(
        modifier
            .graphicsLayer {
                this.shape = shape
                clip = true
                renderEffect = effect
            }
            .then(BackdropElement(img, backdrop?.offset ?: { 0.5f }, live != null, tint, mix)),
    )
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
    val screenSpace: Boolean,
    val tint: Color?,
    val mix: Float,
) : ModifierNodeElement<BackdropDrawNode>() {
    override fun create() = BackdropDrawNode(image, offset, screenSpace, tint, mix)

    override fun update(node: BackdropDrawNode) {
        node.image = image
        node.offset = offset
        node.screenSpace = screenSpace
        node.tint = tint
        node.mix = mix
        node.invalidateDraw()
    }
}

private class BackdropDrawNode(
    var image: ImageBitmap,
    var offset: () -> Float,
    var screenSpace: Boolean,
    var tint: Color?,
    var mix: Float,
) : Modifier.Node(),
    DrawModifierNode,
    GlobalPositionAwareModifierNode {
    override fun onGloballyPositioned(coordinates: LayoutCoordinates) = invalidateDraw()

    override fun ContentDrawScope.draw() {
        val coords = requireLayoutCoordinates()
        val pos = coords.positionInRoot()
        val screen = coords.findRootCoordinates().size
        val img = image
        val bw = img.width.toFloat()
        val bh = img.height.toFloat()
        val scale = max(screen.width / bw, screen.height / bh)
        val dstW = (bw * scale).roundToInt()
        val dstH = (bh * scale).roundToInt()
        val dstX: Float
        val dstY: Float
        if (screenSpace) {
            dstX = (screen.width - dstW) / 2f - pos.x
            dstY = (screen.height - dstH) / 2f - pos.y
        } else {
            val srcW = screen.width / scale
            val srcH = screen.height / scale
            val travel = min(bw - srcW, srcW / 2)
            val left = (bw - srcW - travel) / 2 + travel * offset().coerceIn(0f, 1f)
            val top = (bh - srcH) / 2
            dstX = -left * scale - pos.x
            dstY = -top * scale - pos.y
        }
        drawImage(
            img,
            dstOffset = IntOffset(dstX.roundToInt(), dstY.roundToInt()),
            dstSize = IntSize(dstW, dstH),
            filterQuality = FilterQuality.Low,
        )
        val t = tint
        if (t != null) {
            val m = mix.coerceIn(0f, 1f)
            if (m > 0f) drawRect(t.copy(alpha = t.alpha * m))
        }
    }
}
