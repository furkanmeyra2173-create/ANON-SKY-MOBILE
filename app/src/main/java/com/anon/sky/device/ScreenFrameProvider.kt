package com.anon.sky.device

import android.graphics.Bitmap
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** One captured screen frame: the bitmap is for on-device OCR, the JPEG for vision models. */
data class CapturedFrame(val bitmap: Bitmap, val jpeg: ByteArray)

/**
 * Holds the active MediaProjection pipeline started by [ScreenCaptureService]
 * and produces small frames. [ScreenshotOcr.recognize] recycles the bitmap.
 */
object ScreenFrameProvider {
    @Volatile private var reader: ImageReader? = null
    @Volatile private var display: VirtualDisplay? = null
    @Volatile private var projection: MediaProjection? = null

    val isActive: Boolean get() = reader != null

    fun attach(projection: MediaProjection, reader: ImageReader, display: VirtualDisplay) {
        this.projection = projection
        this.reader = reader
        this.display = display
    }

    fun detach() {
        val activeDisplay = display
        val activeReader = reader
        val activeProjection = projection
        display = null
        reader = null
        projection = null
        runCatching { activeDisplay?.release() }
        runCatching { activeReader?.close() }
        runCatching { activeProjection?.stop() }
    }

    suspend fun capture(maxWidth: Int = 720, quality: Int = 55): CapturedFrame? =
        withContext(Dispatchers.IO) {
            val activeReader = reader ?: return@withContext null
            val image = try {
                activeReader.acquireLatestImage()
            } catch (_: Exception) {
                null
            } ?: return@withContext null
            var padded: Bitmap? = null
            var keep: Bitmap? = null
            try {
                val plane = image.planes[0]
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val width = image.width
                val height = image.height
                val paddedWidth = width + (rowStride - pixelStride * width) / pixelStride
                val pad = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
                padded = pad
                plane.buffer.rewind()
                pad.copyPixelsFromBuffer(plane.buffer)
                val full = Bitmap.createBitmap(pad, 0, 0, width, height)
                pad.recycle()
                padded = null
                val target = if (width > maxWidth) {
                    Bitmap.createScaledBitmap(full, maxWidth, (height * maxWidth / width).coerceAtLeast(1), true)
                } else {
                    full
                }
                if (target !== full) full.recycle()
                keep = target
                val out = ByteArrayOutputStream()
                target.compress(Bitmap.CompressFormat.JPEG, quality, out)
                keep = null
                CapturedFrame(target, out.toByteArray())
            } catch (_: Exception) {
                runCatching { keep?.recycle() }
                null
            } finally {
                runCatching { padded?.recycle() }
                runCatching { image.close() }
            }
        }
}
