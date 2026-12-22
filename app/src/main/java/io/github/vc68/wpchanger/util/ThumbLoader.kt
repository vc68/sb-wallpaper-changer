package io.github.vc68.wpchanger.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/** Small memory-cached thumbnail loader for the settings UI. */
object ThumbLoader {
    private val cache = object : LruCache<String, Bitmap>(20 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val executor = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    fun load(view: ImageView, uri: Uri, sizePx: Int) {
        val key = "${uri}@$sizePx"
        view.tag = key
        val cached = cache.get(key)
        if (cached != null) {
            view.setImageBitmap(cached)
            return
        }
        view.setImageDrawable(null)
        val appContext = view.context.applicationContext
        executor.execute {
            val bmp = decode(appContext, uri, sizePx)
            if (bmp != null) {
                cache.put(key, bmp)
                main.post {
                    if (view.tag == key) view.setImageBitmap(bmp)
                }
            }
        }
    }

    suspend fun loadBitmap(context: Context, uri: Uri, sizePx: Int): Bitmap? {
        val key = "${uri}@$sizePx"
        cache.get(key)?.let { return it }
        val bmp = withContext(Dispatchers.IO) { decode(context.applicationContext, uri, sizePx) }
        if (bmp != null) cache.put(key, bmp)
        return bmp
    }

    fun evict(uri: Uri) {
        val keys = cache.snapshot().keys.filter { it.startsWith("$uri@") }
        keys.forEach { cache.remove(it) }
    }

    private fun decode(context: Context, uri: Uri, sizePx: Int): Bitmap? {
        return try {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val boundsStream = resolver.openInputStream(uri) ?: return null
            boundsStream.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= sizePx && bounds.outHeight / (sample * 2) >= sizePx) sample *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
            val orientation = try {
                resolver.openInputStream(uri)?.use { input ->
                    when (ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270
                        else -> 0
                    }
                } ?: 0
            } catch (_: Throwable) {
                0
            }
            val w = decoded.width
            val h = decoded.height
            val scale = minOf(1f, sizePx.toFloat() / maxOf(w, h))
            if (orientation == 0 && scale >= 1f) {
                decoded
            } else {
                val m = Matrix()
                if (orientation != 0) m.postRotate(orientation.toFloat())
                if (scale < 1f) m.postScale(scale, scale)
                val out = Bitmap.createBitmap(decoded, 0, 0, w, h, m, true)
                if (out !== decoded) decoded.recycle()
                out
            }
        } catch (t: Throwable) {
            android.util.Log.w("WpcThumb", "decode failed: $uri", t)
            null
        }
    }
}
