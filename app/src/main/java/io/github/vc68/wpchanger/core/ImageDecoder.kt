package io.github.vc68.wpchanger.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.IOException
import java.io.InputStream

/**
 * Decodes and resizes an image for the wallpaper surface.
 *
 * Pipeline: bounds -> EXIF orientation -> sub-sampling decode -> single-pass rotate/scale.
 * No System.gc() calls and at most one intermediate bitmap per request.
 */
object ImageDecoder {

    class DecodeException(message: String, cause: Throwable? = null) : IOException(message, cause)

    data class ErrorKind(val title: String, val detail: String)

    /**
     * @param uri       image uri (content:// or file://)
     * @param targetW   wallpaper surface width in pixels
     * @param targetH   wallpaper surface height in pixels
     * @param maxTextureSize max GL texture size (>= 1024)
     */
    fun decode(
        context: Context,
        uri: Uri,
        targetW: Int,
        targetH: Int,
        method: ResizeMethod,
        use16Bit: Boolean,
        maxTextureSize: Int
    ): Bitmap {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openStream(context, uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw DecodeException("Not a decodable image: $uri")
        }
        val orientation = readOrientation(context, uri)
        val swap = orientation == 90 || orientation == 270
        val srcW = if (swap) bounds.outHeight else bounds.outWidth
        val srcH = if (swap) bounds.outWidth else bounds.outHeight

        val finalSize = computeFinalSize(srcW, srcH, targetW, targetH, method, maxTextureSize)
        val finalW = finalSize.first
        val finalH = finalSize.second

        // Choose the largest power-of-two sample size that still keeps enough pixels.
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= finalW && bounds.outHeight / (sample * 2) >= finalH) {
            sample *= 2
        }
        // Never let the decoder produce something absurdly larger than the final bitmap.
        val maxDecodeSide = maxOf(finalW, finalH) * 2
        while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > maxDecodeSide && sample < 32) {
            sample *= 2
        }

        val config = if (use16Bit) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = config
            inDither = false
        }
        val decoded = try {
            openStream(context, uri).use { BitmapFactory.decodeStream(it, null, decodeOptions) }
        } catch (oom: OutOfMemoryError) {
            throw DecodeException("Out of memory while decoding", oom)
        } ?: throw DecodeException("Decode failed: $uri")

        val decodedW = decoded.width
        val decodedH = decoded.height
        val rotW = if (swap) decodedH else decodedW
        val rotH = if (swap) decodedW else decodedH
        val finalSize2 = computeFinalSize(rotW, rotH, targetW, targetH, method, maxTextureSize)
        val outW = finalSize2.first.coerceAtLeast(1)
        val outH = finalSize2.second.coerceAtLeast(1)

        if (orientation == 0 && outW == decodedW && outH == decodedH) {
            return decoded
        }
        val matrix = Matrix()
        if (orientation != 0) matrix.postRotate(orientation.toFloat())
        matrix.postScale(outW.toFloat() / rotW, outH.toFloat() / rotH)
        val result = try {
            Bitmap.createBitmap(decoded, 0, 0, decodedW, decodedH, matrix, true)
        } catch (oom: OutOfMemoryError) {
            decoded.recycle()
            throw DecodeException("Out of memory while scaling", oom)
        }
        if (result !== decoded) decoded.recycle()
        return result
    }

    private fun computeFinalSize(
        srcW: Int,
        srcH: Int,
        targetW: Int,
        targetH: Int,
        method: ResizeMethod,
        maxTextureSize: Int
    ): Pair<Int, Int> {
        val tw = targetW.coerceAtLeast(1)
        val th = targetH.coerceAtLeast(1)
        var w: Float
        var h: Float
        when (method) {
            ResizeMethod.HEIGHT -> {
                val s = th.toFloat() / srcH
                w = srcW * s
                h = th.toFloat()
            }
            ResizeMethod.WIDTH -> {
                val s = tw.toFloat() / srcW
                w = tw.toFloat()
                h = srcH * s
            }
            ResizeMethod.ENTIRE -> {
                val s = minOf(tw.toFloat() / srcW, th.toFloat() / srcH)
                w = srcW * s
                h = srcH * s
            }
            ResizeMethod.NO_BORDERS -> {
                val s = maxOf(tw.toFloat() / srcW, th.toFloat() / srcH)
                w = srcW * s
                h = srcH * s
            }
        }
        val cap = maxTextureSize.coerceAtLeast(1024).toFloat()
        val longest = maxOf(w, h)
        if (longest > cap) {
            val k = cap / longest
            w *= k
            h *= k
        }
        return Pair(w.toInt().coerceAtLeast(1), h.toInt().coerceAtLeast(1))
    }

    fun readOrientation(context: Context, uri: Uri): Int {
        return try {
            openStream(context, uri).use { input ->
                when (ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            }
        } catch (_: Throwable) {
            0
        }
    }

    fun openStream(context: Context, uri: Uri): InputStream {
        return context.contentResolver.openInputStream(uri) ?: throw DecodeException("Cannot open $uri")
    }

    /** Bitmap shown when the configured image is missing or unreadable. */
    fun createErrorBitmap(context: Context, width: Int, height: Int, error: ErrorKind): Bitmap {
        val w = width.coerceIn(160, 1280)
        val h = height.coerceIn(160, 1280)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(24, 24, 30))
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = w * 0.055f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        val detailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(170, 170, 190)
            textSize = w * 0.038f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(error.title, w / 2f, h / 2f - detailPaint.textSize, titlePaint)
        val detail = error.detail
        // Manual wrapping so we do not depend on StaticLayout width quirks.
        val maxWidth = w * 0.82f
        val lines = mutableListOf<String>()
        var line = StringBuilder()
        for (ch in detail) {
            if (line.isNotEmpty() && detailPaint.measureText(line.toString() + ch) > maxWidth) {
                lines.add(line.toString())
                line = StringBuilder()
            }
            line.append(ch)
        }
        if (line.isNotEmpty()) lines.add(line.toString())
        var y = h / 2f + detailPaint.textSize * 0.8f
        for (l in lines.take(6)) {
            canvas.drawText(l, w / 2f, y, detailPaint)
            y += detailPaint.textSize * 1.35f
        }
        return bmp
    }
}
