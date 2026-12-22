package com.anon.sky.device

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.WindowManager
import android.widget.Toast
import com.anon.sky.R

/**
 * Foreground service that mirrors the screen into a low-resolution ImageReader
 * after the user explicitly grants Android's screen-capture consent dialog.
 * Used only for optional AI vision frames; nothing is recorded or uploaded.
 */
class ScreenCaptureService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sky_notification)
            .setContentTitle("ANON SKY ekran paylaşımı")
            .setContentText("AI ajanı görev sırasında ekranı görebilir.")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        if (ScreenFrameProvider.isActive) return START_NOT_STICKY
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra(EXTRA_DATA)
        if (resultCode != Activity.RESULT_OK || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = manager.getMediaProjection(resultCode, data)
            if (projection == null) {
                stopSelf()
                return START_NOT_STICKY
            }
            projection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    ScreenFrameProvider.detach()
                    runCatching { stopSelf() }
                }
            }, Handler(Looper.getMainLooper()))
            val bounds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
                windowManager.currentWindowMetrics.bounds
            } else {
                val metrics = resources.displayMetrics
                Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
            }
            val fullWidth = bounds.width().coerceAtLeast(1)
            val fullHeight = bounds.height().coerceAtLeast(1)
            val captureWidth = (fullWidth / 2).coerceIn(360, 1080)
            val captureHeight = (fullHeight * captureWidth / fullWidth).coerceAtLeast(1)
            val reader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 2)
            val display = projection.createVirtualDisplay(
                "AnonSkyScreen",
                captureWidth,
                captureHeight,
                resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                null
            )
            if (display == null) {
                runCatching { reader.close() }
                runCatching { projection.stop() }
                stopSelf()
                return START_NOT_STICKY
            }
            ScreenFrameProvider.attach(projection, reader, display)
        } catch (_: Exception) {
            ScreenFrameProvider.detach()
            runCatching {
                Toast.makeText(
                    applicationContext,
                    "Ekran paylaşımı başlatılamadı. İzni yeniden vermeyi dene.",
                    Toast.LENGTH_LONG
                ).show()
            }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        ScreenFrameProvider.detach()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "ANON SKY ekran paylaşımı",
                    NotificationManager.IMPORTANCE_LOW
                )
                manager.createNotificationChannel(channel)
            }
        }
    }

    companion object {
        private const val CHANNEL_ID = "anon_sky_screen_capture"
        private const val NOTIFICATION_ID = 4202
        private const val EXTRA_RESULT_CODE = "result_code"
        private const val EXTRA_DATA = "result_data"

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ScreenCaptureService::class.java)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_DATA, data)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ScreenCaptureService::class.java))
        }
    }
}
