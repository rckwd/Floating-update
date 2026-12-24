package com.srf.statusupdater

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.atomic.AtomicBoolean

class OcrCaptureService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        @Volatile var isRunning: Boolean = false
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val busy = AtomicBoolean(false)

    private val captureTick = object : Runnable {
        override fun run() {
            if (isRunning && OrderCollector.isRecording && OrderCollector.activePlatform == "TikTok") {
                captureOnce()
            }
            bgHandler?.postDelayed(this, 1200L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startFg()
        val code = intent?.getIntExtra(EXTRA_RESULT_CODE, -1) ?: -1
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (code == -1 || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        setupProjection(code, data)
        isRunning = true
        OrderCollector.setRecordingState(true)
        OrderCollector.setMessage("OCR TikTok aktif...")
        return START_NOT_STICKY
    }

    private fun startFg() {
        val chId = "srf_ocr_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(chId, "SRF OCR TikTok", NotificationManager.IMPORTANCE_LOW)
            )
            val n = Notification.Builder(this, chId)
                .setContentTitle("SRF OCR TikTok aktif")
                .setContentText("Membaca ID Pesanan di layar (tidak menyimpan gambar).")
                .setSmallIcon(R.drawable.ic_launcher_fg)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(102, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(102, n)
            }
        }
    }

    private fun setupProjection(code: Int, data: Intent) {
        cleanupProjection()
        val t = HandlerThread("srf-ocr-bg")
        t.start()
        bgThread = t
        bgHandler = Handler(t.looper)

        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(dm)
        val width = (dm.widthPixels / 2).coerceAtLeast(360)
        val height = (dm.heightPixels / 2).coerceAtLeast(640)
        val density = dm.densityDpi

        val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mgr.getMediaProjection(code, data)
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopSelf()
            }
        }, bgHandler)

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        virtualDisplay = mp.createVirtualDisplay(
            "SRF-OCR",
            width, height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface, null, bgHandler
        )
        bgHandler?.postDelayed(captureTick, 600L)
    }

    private fun captureOnce() {
        val reader = imageReader ?: return
        if (!busy.compareAndSet(false, true)) return
        val image = try { reader.acquireLatestImage() } catch (_: Exception) { null }
        if (image == null) {
            busy.set(false)
            return
        }
        try {
            val plane = image.planes[0]
            val buf = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width
            val bmp = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            bmp.copyPixelsFromBuffer(buf)
            image.close()

            val input = InputImage.fromBitmap(bmp, 0)
            recognizer.process(input)
                .addOnSuccessListener { result ->
                    val lines = result.textBlocks.flatMap { b -> b.lines.map { it.text.trim() } }.filter { it.isNotEmpty() }
                    val targetStatus = if (OrderCollector.isAutoStatus) {
                        val detectedSt = OrderIdExtractor.detectStatusFromLines(lines, emptyList(), "TikTok")
                        if (detectedSt != null) OrderCollector.setStatus(detectedSt)
                        detectedSt
                    } else {
                        OrderCollector.activeStatus
                    }
                    if (!targetStatus.isNullOrBlank() && targetStatus != "BLOKIR" && targetStatus != "Auto") {
                        val ids = OrderIdExtractor.extract(lines, "TikTok")
                        if (ids.isNotEmpty()) {
                            OrderCollector.addIds(ids, targetStatus)
                        }
                    }
                }
                .addOnCompleteListener {
                    runCatching { bmp.recycle() }
                    busy.set(false)
                }
        } catch (_: Throwable) {
            runCatching { image.close() }
            busy.set(false)
        }
    }

    private fun cleanupProjection() {
        bgHandler?.removeCallbacksAndMessages(null)
        runCatching { virtualDisplay?.release() }
        runCatching { imageReader?.close() }
        runCatching { projection?.stop() }
        bgThread?.quitSafely()
        virtualDisplay = null
        imageReader = null
        projection = null
        bgThread = null
        bgHandler = null
    }

    override fun onDestroy() {
        isRunning = false
        cleanupProjection()
        runCatching { recognizer.close() }
        super.onDestroy()
    }
}
