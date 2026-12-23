package com.anon.sky.device

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * On-device OCR through ML Kit's thin Play Services client: the recognition
 * model lives in Google Play Services, not in the APK. Runs locally and
 * returns plain text so providers without image input (Grok) can read pixels.
 * Returns null when Play Services or the OCR model is unavailable.
 * The bitmap is recycled when the recognition task completes.
 */
object ScreenshotOcr {
    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    suspend fun recognize(bitmap: Bitmap): String? = suspendCancellableCoroutine { continuation ->
        try {
            recognizer.process(InputImage.fromBitmap(bitmap, 0)).addOnCompleteListener { task ->
                runCatching { bitmap.recycle() }
                val text = if (task.isSuccessful) {
                    task.result?.text.orEmpty().lines()
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                        .joinToString(" | ")
                        .take(MAX_OCR_CHARS)
                        .ifBlank { null }
                } else null
                if (continuation.isActive) continuation.resume(text)
            }
        } catch (_: Exception) {
            runCatching { bitmap.recycle() }
            if (continuation.isActive) continuation.resume(null)
        }
    }

    private const val MAX_OCR_CHARS = 2_200
}
