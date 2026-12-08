package com.example.phonescreenwebcam

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

class ScreenCaptureService : Service() {

    companion object {
        const val ACTION_STOP = "com.example.phonescreenwebcam.STOP"
        const val CHANNEL_ID = "screen_stream"
        const val NOTIFICATION_ID = 11

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var connectThread: Thread? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private val running = AtomicBoolean(false)

    private val outputLock = Any()
    private var socket: Socket? = null
    private var output: DataOutputStream? = null

    private var host = "127.0.0.1"
    private var port = 8080
    private var maxDimension = 1280
    private var targetFps = 30
    private var jpegQuality = 75

    private var width = 0
    private var height = 0
    private var densityDpi = 0
    private var lastFrameAt = 0L

    private var paddedBitmap: Bitmap? = null
    private var croppedBitmap: Bitmap? = null
    private val compressionBuffer = ByteArrayOutputStream(512 * 1024)

    private val frameIntervalMs: Long
        get() = 1000L / targetFps.coerceIn(1, 60)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (running.get()) return START_NOT_STICKY

        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Connecting…"))

        val resultCode = intent?.getIntExtra("resultCode", Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>("projectionData")
        if (resultCode != Activity.RESULT_OK || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        host = intent.getStringExtra("host")?.trim().takeUnless { it.isNullOrEmpty() } ?: "127.0.0.1"
        port = intent.getIntExtra("port", 8080)
        maxDimension = intent.getIntExtra("maxDimension", 1280).coerceIn(480, 2160)
        targetFps = intent.getIntExtra("fps", 30).coerceIn(5, 60)
        jpegQuality = intent.getIntExtra("quality", 75).coerceIn(30, 95)

        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = try {
            manager.getMediaProjection(resultCode, data)
        } catch (_: Exception) {
            null
        }
        if (projection == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopSelf()
            }
        }, Handler(mainLooper))

        running.set(true)
        isRunning = true

        captureThread = HandlerThread("ScreenCapture").also { it.start() }
        captureHandler = Handler(captureThread!!.looper)
        captureHandler!!.post { createCapture() }

        connectThread = Thread({ connectLoop() }, "PhoneSocket").also { it.start() }

        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        captureHandler?.post { maybeResize() }
    }

    private fun createCapture() {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        densityDpi = metrics.densityDpi

        val size = computeSize(metrics.widthPixels, metrics.heightPixels)
        width = size.first
        height = size.second

        createReaderAndDisplay()
        registerDisplayListener()
    }

    private fun computeSize(screenWidth: Int, screenHeight: Int): Pair<Int, Int> {
        val longest = max(screenWidth, screenHeight).coerceAtLeast(1)
        val scale = min(1.0, maxDimension.toDouble() / longest)
        val outWidth = (((screenWidth * scale).toInt()).coerceAtLeast(2) / 2) * 2
        val outHeight = (((screenHeight * scale).toInt()).coerceAtLeast(2) / 2) * 2
        return outWidth to outHeight
    }

    private fun createReaderAndDisplay() {
        reader?.setOnImageAvailableListener(null, null)
        reader?.close()

        val newReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader = newReader
        newReader.setOnImageAvailableListener({ imageReader ->
            val now = SystemClock.elapsedRealtime()
            if (now - lastFrameAt < frameIntervalMs) {
                imageReader.acquireLatestImage()?.close()
                return@setOnImageAvailableListener
            }
            lastFrameAt = now

            val image = imageReader.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                writeFrame(image)
            } catch (_: Exception) {
                closeConnection()
            } finally {
                image.close()
            }
        }, captureHandler)

        if (virtualDisplay == null) {
            virtualDisplay = projection?.createVirtualDisplay(
                "PhoneScreen",
                width,
                height,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                newReader.surface,
                null,
                captureHandler
            )
        } else {
            virtualDisplay?.resize(width, height, densityDpi)
            virtualDisplay?.surface = newReader.surface
        }
    }

    private fun registerDisplayListener() {
        if (displayListener != null) return
        val manager = getSystemService(DISPLAY_SERVICE) as DisplayManager
        displayListener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == android.view.Display.DEFAULT_DISPLAY) {
                    captureHandler?.post { maybeResize() }
                }
            }
        }
        manager.registerDisplayListener(displayListener, captureHandler)
    }

    private fun maybeResize() {
        try {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
            val size = computeSize(metrics.widthPixels, metrics.heightPixels)
            if (size.first == width && size.second == height) return

            width = size.first
            height = size.second
            paddedBitmap = null
            croppedBitmap = null
            createReaderAndDisplay()
        } catch (_: Exception) {
            // A rotation/resize race must not kill the capture thread.
        }
    }

    private fun writeFrame(image: Image) {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride <= 0) return

        val paddedWidth = rowStride / pixelStride
        if (paddedWidth < width) return

        var padded = paddedBitmap
        if (padded == null || padded.width != paddedWidth || padded.height != height) {
            padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
            paddedBitmap = padded
        }

        buffer.rewind()
        padded.copyPixelsFromBuffer(buffer)

        val content = if (paddedWidth == width) {
            padded
        } else {
            var cropped = croppedBitmap
            if (cropped == null || cropped.width != width || cropped.height != height) {
                cropped = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                croppedBitmap = cropped
            }
            Canvas(cropped).drawBitmap(padded, 0f, 0f, null)
            cropped
        }

        compressionBuffer.reset()
        if (!content.compress(Bitmap.CompressFormat.JPEG, jpegQuality, compressionBuffer)) return

        val bytes = compressionBuffer.toByteArray()
        if (bytes.isEmpty() || bytes.size > 16 * 1024 * 1024) return

        synchronized(outputLock) {
            val out = output ?: return
            try {
                out.writeInt(bytes.size)
                out.write(bytes)
                out.flush()
            } catch (_: IOException) {
                closeConnectionLocked()
            }
        }
    }

    private fun connectLoop() {
        while (running.get()) {
            var candidateSocket: Socket? = null
            var candidateOutput: DataOutputStream? = null

            try {
                candidateSocket = Socket()
                candidateSocket.tcpNoDelay = true
                candidateSocket.connect(InetSocketAddress(host, port), 5000)
                candidateOutput = DataOutputStream(
                    BufferedOutputStream(candidateSocket.getOutputStream(), 64 * 1024)
                )

                synchronized(outputLock) {
                    socket = candidateSocket
                    output = candidateOutput
                }
                updateNotification("Streaming to $host:$port")

                while (running.get()) {
                    val stillCurrent = synchronized(outputLock) { output === candidateOutput }
                    if (!stillCurrent) break
                    Thread.sleep(250)
                }
            } catch (_: Exception) {
                updateNotification("Waiting for PC at $host:$port…")
            } finally {
                synchronized(outputLock) {
                    if (output === candidateOutput) closeConnectionLocked()
                }
                try { candidateOutput?.close() } catch (_: Exception) {}
                try { candidateSocket?.close() } catch (_: Exception) {}
            }

            if (running.get()) Thread.sleep(1000)
        }
    }

    private fun closeConnection() {
        synchronized(outputLock) { closeConnectionLocked() }
    }

    private fun closeConnectionLocked() {
        try { output?.close() } catch (_: Exception) {}
        try { socket?.close() } catch (_: Exception) {}
        output = null
        socket = null
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Screen streaming",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, ScreenCaptureService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_screen)
            .setContentTitle("Phone Screen Webcam")
            .setContentText(text)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Stop", stopPending)
            .build()
    }

    private fun updateNotification(text: String) {
        try {
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification(text))
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        running.set(false)
        isRunning = false

        closeConnection()

        displayListener?.let {
            try {
                (getSystemService(DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(it)
            } catch (_: Exception) {
            }
        }
        displayListener = null

        val handler = captureHandler
        val thread = captureThread
        if (handler != null) {
            handler.post {
                try { reader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
                try { reader?.close() } catch (_: Exception) {}
                try { virtualDisplay?.release() } catch (_: Exception) {}
                reader = null
                virtualDisplay = null
            }
        }
        thread?.quitSafely()
        captureHandler = null
        captureThread = null

        try { projection?.stop() } catch (_: Exception) {}
        projection = null

        super.onDestroy()
    }
}
