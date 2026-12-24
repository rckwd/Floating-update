package com.srf.statusupdater

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.atomic.AtomicBoolean

class SrfAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: SrfAccessibilityService? = null
        fun scanNow() {
            instance?.scheduleScan()
        }
    }

    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private val scanning = AtomicBoolean(false)
    private val ocrBusy = AtomicBoolean(false)
    private var lastOcrTs = 0L
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (OrderCollector.isRecording && OrderCollector.isInSellerCenter) {
                scheduleScan()
            }
            bgHandler?.postDelayed(this, 1200L)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        OrderCollector.init(this)
        val t = HandlerThread("srf-scan-bg")
        t.start()
        bgThread = t
        bgHandler = Handler(t.looper)
        bgHandler?.postDelayed(pollRunnable, 900L)
    }

    override fun onDestroy() {
        bgHandler?.removeCallbacksAndMessages(null)
        bgThread?.quitSafely()
        bgHandler = null
        bgThread = null
        runCatching { recognizer.close() }
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isEmpty() || pkg == "com.android.systemui" || pkg.contains("inputmethod")) return

        val pf = OrderIdExtractor.detectPlatformFromPackage(pkg)
        if (pf != null) {
            OrderCollector.setInSellerCenter(true)
            OrderCollector.setPlatform(pf)
            if (OrderCollector.isRecording) {
                scheduleScan()
            }
        } else if (pkg != packageName) {
            if (OrderCollector.isInSellerCenter) {
                OrderCollector.setInSellerCenter(false)
                if (OrderCollector.isRecording) {
                    OrderCollector.setRecordingState(false)
                }
            }
        }
    }

    private fun runTikTokSilentOcrFallback() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val now = System.currentTimeMillis()
        if (now - lastOcrTs < 1500L) return
        if (!ocrBusy.compareAndSet(false, true)) return
        lastOcrTs = now

        runCatching {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val hwBuffer = screenshot.hardwareBuffer
                        val colorSpace = screenshot.colorSpace
                        try {
                            val hwBmp = Bitmap.wrapHardwareBuffer(hwBuffer, colorSpace)
                            val swBmp = hwBmp?.copy(Bitmap.Config.ARGB_8888, false)
                            hwBmp?.recycle()
                            hwBuffer.close()
                            if (swBmp == null) {
                                ocrBusy.set(false)
                                return
                            }
                            val input = InputImage.fromBitmap(swBmp, 0)
                            recognizer.process(input)
                                .addOnSuccessListener { result ->
                                    val lines = result.textBlocks
                                        .flatMap { b -> b.lines.map { it.text.trim() } }
                                        .filter { it.isNotEmpty() }
                                    val targetStatus = if (OrderCollector.isAutoStatus) {
                                        val detected = OrderIdExtractor.detectStatusFromLines(lines, emptyList(), "TikTok")
                                        OrderCollector.setStatus(detected ?: "BLOKIR")
                                        detected
                                    } else {
                                        OrderCollector.activeStatus
                                    }
                                    if (targetStatus.isNullOrBlank() || targetStatus == "BLOKIR" || targetStatus == "Auto") {
                                        OrderCollector.setMessage("Tab belum kebaca • pilih Manual di pill")
                                    } else if (OrderCollector.isRecording) {
                                        val ids = OrderIdExtractor.extract(lines, "TikTok")
                                        if (ids.isNotEmpty()) OrderCollector.addIds(ids, targetStatus)
                                    }
                                }
                                .addOnCompleteListener {
                                    runCatching { swBmp.recycle() }
                                    ocrBusy.set(false)
                                }
                        } catch (_: Throwable) {
                            runCatching { hwBuffer.close() }
                            ocrBusy.set(false)
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        ocrBusy.set(false)
                    }
                }
            )
        }.onFailure {
            ocrBusy.set(false)
        }
    }

    private fun scheduleScan() {
        val h = bgHandler ?: return
        if (scanning.get()) return
        h.post { runScanInternal() }
    }

    private fun runScanInternal() {
        if (!scanning.compareAndSet(false, true)) return
        try {
            val rootPair = pickActiveSellerRoot()
            if (rootPair == null) {
                if (OrderCollector.isRecording && OrderCollector.activePlatform == "TikTok") {
                    runTikTokSilentOcrFallback()
                }
                return
            }

            val (pkg, rootNode) = rootPair
            val platform = OrderIdExtractor.detectPlatformFromPackage(pkg) ?: return
            OrderCollector.setInSellerCenter(true)
            OrderCollector.setPlatform(platform)

            val lines = ArrayList<String>(240)
            val selected = ArrayList<String>(24)
            collectText(rootNode, lines, selected, 0, intArrayOf(0))

            if (lines.isEmpty()) {
                if (OrderCollector.isRecording && platform == "TikTok") {
                    runTikTokSilentOcrFallback()
                }
                return
            }

            val targetStatus: String? = if (OrderCollector.isAutoStatus) {
                val detected = OrderIdExtractor.detectStatusFromLines(lines, selected, platform)
                OrderCollector.setStatus(detected ?: "BLOKIR")
                detected
            } else {
                OrderCollector.activeStatus
            }

            if (!OrderCollector.isRecording) return

            if (targetStatus.isNullOrBlank() || targetStatus == "BLOKIR" || targetStatus == "Auto") {
                OrderCollector.setMessage("Tab belum kebaca • ketuk Manual di pill")
                return
            }

            val ids = OrderIdExtractor.extract(lines, platform)
            if (ids.isNotEmpty()) {
                OrderCollector.addIds(ids, targetStatus)
            } else if (platform == "TikTok") {
                // Fallback OCR hanya jika node Accessibility TikTok tidak menemukan ID
                runTikTokSilentOcrFallback()
            }
        } catch (_: Throwable) {
        } finally {
            scanning.set(false)
        }
    }

    private fun pickActiveSellerRoot(): Pair<String, AccessibilityNodeInfo>? {
        // Prioritaskan rootInActiveWindow bila itu aplikasi Seller Center
        runCatching {
            val active = rootInActiveWindow
            if (active != null) {
                val p = active.packageName?.toString().orEmpty()
                if (p != packageName && OrderIdExtractor.detectPlatformFromPackage(p) != null) {
                    return p to active
                }
            }
        }
        // Fallback: cari di daftar windows, utamakan yang aktif/fokus
        var best: Pair<String, AccessibilityNodeInfo>? = null
        var bestScore = -1
        runCatching {
            val ws = windows ?: return@runCatching
            for (w in ws) {
                val root = w.root ?: continue
                val p = root.packageName?.toString().orEmpty()
                if (p.isEmpty() || p == packageName || p == "com.android.systemui" || p.contains("inputmethod")) continue
                if (OrderIdExtractor.detectPlatformFromPackage(p) == null) continue
                val score = (if (w.isActive) 100 else 0) + (if (w.isFocused) 50 else 0) + root.childCount
                if (score > bestScore) {
                    bestScore = score
                    best = p to root
                }
            }
        }
        return best
    }

    private fun collectText(
        node: AccessibilityNodeInfo?,
        out: MutableList<String>,
        selected: MutableList<String>,
        depth: Int,
        counter: IntArray
    ) {
        if (node == null || depth > 80 || counter[0] > 2000) return
        counter[0]++

        // Tetap telusuri child walau parent WebView/ViewPager melapor isVisibleToUser=false,
        // tapi hanya catat teks node yang memang tampil ke user.
        if (node.isVisibleToUser) {
            val t = node.text?.toString()?.trim()
            val d = node.contentDescription?.toString()?.trim()
            if (!t.isNullOrEmpty()) {
                out.add(t)
                if (node.isSelected) selected.add(t)
            }
            if (!d.isNullOrEmpty() && d != t) {
                out.add(d)
                if (node.isSelected) selected.add(d)
            }
        }

        val count = node.childCount
        for (i in 0 until count) {
            val child = node.getChild(i) ?: continue
            collectText(child, out, selected, depth + 1, counter)
            if (counter[0] > 2000) break
        }
    }

    override fun onInterrupt() {}
}
