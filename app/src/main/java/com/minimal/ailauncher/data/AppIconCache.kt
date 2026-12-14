package com.minimal.ailauncher.data

import android.content.ComponentName
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * In-memory LRU cache that loads and rasterizes app icons asynchronously on [Dispatchers.IO].
 * Prevents PackageManager I/O and Bitmap allocation from ever blocking the UI thread.
 */
object AppIconCache {
    private const val MAX_CACHED_ICONS = 256
    private const val ICON_SIZE_PX = 96

    private val cache = LruCache<String, ImageBitmap>(MAX_CACHED_ICONS)

    fun getCached(componentKey: String): ImageBitmap? = cache.get(componentKey)

    suspend fun loadIcon(
        packageManager: PackageManager,
        componentKey: String,
        componentName: ComponentName
    ): ImageBitmap? {
        cache.get(componentKey)?.let { return it }

        return withContext(Dispatchers.IO) {
            cache.get(componentKey)?.let { return@withContext it }
            val drawable = runCatching {
                packageManager.getActivityIcon(componentName)
            }.getOrNull() ?: return@withContext null

            val bitmap = drawableToBitmap(drawable, ICON_SIZE_PX).asImageBitmap()
            cache.put(componentKey, bitmap)
            bitmap
        }
    }

    private fun drawableToBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            val bmp = drawable.bitmap
            if (bmp.width <= sizePx * 2 && bmp.height <= sizePx * 2) {
                return bmp
            }
        }
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }
}
