package com.lookbook.app.data

import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Memory-safe, EXIF-aware image decoder and normalizer for gallery and camera bitmaps.
 *
 * Opens a fresh InputStream per pass (bounds check, EXIF orientation, downsampled decode)
 * on Dispatchers.IO so UI threads are never blocked and streams are never reused after EOF.
 */
object ImageDecoder {

    suspend fun decodeNormalizedBitmap(
        context: Context,
        uri: Uri,
        maxDim: Int = 1024
    ): Bitmap? = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val boundedMax = maxDim.coerceAtLeast(32)

        // Pass 1: read image dimensions without allocating pixel memory.
        val boundsOpts = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        val boundsOk = try {
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
                true
            } ?: false
        } catch (_: Exception) {
            false
        }
        if (!boundsOk || boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
            return@withContext null
        }

        // Pass 2: read EXIF orientation from a fresh stream.
        val orientation = try {
            resolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        // Pass 3: decode downsampled ARGB_8888 bitmap from a fresh stream.
        val sampleSize = computeInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, boundedMax)
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = try {
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            }
        } catch (_: Exception) {
            null
        } ?: return@withContext null

        val rotated = applyExifOrientation(decoded, orientation)
        if (rotated !== decoded && !decoded.isRecycled) {
            decoded.recycle()
        }

        val normalized = normalizeBitmap(rotated, boundedMax)
        if (normalized !== rotated && !rotated.isRecycled) {
            rotated.recycle()
        }
        normalized
    }

    /**
     * Ensures [bmp] is a software ARGB_8888 bitmap with max(width, height) <= [maxDim].
     */
    fun normalizeBitmap(bmp: Bitmap, maxDim: Int = 1024): Bitmap {
        val boundedMax = maxDim.coerceAtLeast(32)
        val softwareBmp = ensureSoftwareArgb8888(bmp)
        val w = softwareBmp.width.coerceAtLeast(1)
        val h = softwareBmp.height.coerceAtLeast(1)
        val longest = max(w, h)
        if (longest <= boundedMax) {
            return softwareBmp
        }
        val scale = boundedMax.toFloat() / longest.toFloat()
        val targetW = (w * scale).roundToInt().coerceAtLeast(1)
        val targetH = (h * scale).roundToInt().coerceAtLeast(1)
        val scaled = softwareBmp.scale(targetW, targetH, true)
        if (scaled !== softwareBmp && softwareBmp !== bmp && !softwareBmp.isRecycled) {
            softwareBmp.recycle()
        }
        return scaled
    }

    internal fun computeInSampleSize(width: Int, height: Int, maxDim: Int): Int {
        var sampleSize = 1
        if (width > maxDim || height > maxDim) {
            val halfW = width / 2
            val halfH = height / 2
            while ((halfW / sampleSize) >= maxDim && (halfH / sampleSize) >= maxDim) {
                sampleSize *= 2
            }
            // If one dimension is still very large (e.g. panoramic), step up once more.
            while ((max(width, height) / sampleSize) > maxDim * 2) {
                sampleSize *= 2
            }
        }
        return sampleSize.coerceAtLeast(1)
    }

    private fun ensureSoftwareArgb8888(bmp: Bitmap): Bitmap {
        if (bmp.config == Bitmap.Config.ARGB_8888) {
            return bmp
        }
        val copied = bmp.copy(Bitmap.Config.ARGB_8888, false)
        if (copied != null) {
            return copied
        }
        val canvasBmp = createBitmap(
            bmp.width.coerceAtLeast(1),
            bmp.height.coerceAtLeast(1),
            Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(canvasBmp)
        canvas.drawBitmap(bmp, 0f, 0f, null)
        return canvasBmp
    }

    private fun applyExifOrientation(bmp: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                matrix.setRotate(180f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
            else -> return bmp
        }
        return try {
            Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
        } catch (_: Exception) {
            bmp
        }
    }
}
