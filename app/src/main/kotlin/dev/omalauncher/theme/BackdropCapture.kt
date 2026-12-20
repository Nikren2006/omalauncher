package dev.omalauncher.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object BackdropCapture {
    private const val WALLPAPER_MAX_SIDE = 512

    var wallpaperFrame by mutableStateOf<ImageBitmap?>(null)
        private set

    private var active by mutableStateOf(0)

    val wanted: Boolean get() = active > 0

    fun request(): () -> Unit {
        active++
        var released = false
        return {
            if (!released) {
                released = true
                active = (active - 1).coerceAtLeast(0)
            }
        }
    }

    suspend fun publishWallpaper(image: ImageBitmap) {
        val scaled = withContext(Dispatchers.Default) { runCatching { scale(image) }.getOrNull() } ?: return
        wallpaperFrame = scaled
    }

    private fun scale(image: ImageBitmap): ImageBitmap {
        val source = image.asAndroidBitmap()
        val w = source.width
        val h = source.height
        if (w <= 0 || h <= 0) return image
        val side = max(w, h)
        val factor = min(1f, WALLPAPER_MAX_SIDE.toFloat() / side)
        val outW = max(1, (w * factor).roundToInt())
        val outH = max(1, (h * factor).roundToInt())
        val software = if (source.config == Bitmap.Config.HARDWARE) source.copy(Bitmap.Config.ARGB_8888, false) ?: return image else source
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(software, null, Rect(0, 0, outW, outH), Paint(Paint.FILTER_BITMAP_FLAG))
        if (software !== source) software.recycle()
        return out.asImageBitmap()
    }
}
