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
                if (OrderCollector.activePlatform == "TikTok" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    runTikTokSilentOcr()
                } else {
                    scheduleScan()
                }
            }
            bgHandler?.postDelayed(this, 1150L)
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
                if (pf == "TikTok" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    runTikTokSilentOcr()
                } else {
                    scheduleScan()
                }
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

    private fun runTikTokSilentOcr() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val now = System.currentTimeMillis()
        if (now - lastOcrTs < 1100L) return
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
                                    val detected = OrderIdExtractor.detectStatusFromLines(lines, emptyList(), "TikTok")
                                    OrderCollector.setStatus(detected ?: "BLOKIR")
                                    if (detected == null || detected == "BLOKIR") {
                                        OrderCollector.setMessage("Tab belum didukung / tahan dulu")
                                    } else {
                                        val ids = OrderIdExtractor.extract(lines, "TikTok")
                                        if (ids.isNotEmpty()) OrderCollector.addIds(ids)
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
            val roots = collectSellerRoots()
            if (roots.isEmpty()) return

            val (pkg, rootNode) = roots.first()
            val platform = OrderIdExtractor.detectPlatformFromPackage(pkg) ?: return
            OrderCollector.setInSellerCenter(true)
            OrderCollector.setPlatform(platform)

            val lines = ArrayList<String>(180)
            val selected = ArrayList<String>(16)
            collectText(rootNode, lines, selected, 0, intArrayOf(0))
            if (lines.isEmpty()) return

            val detectedStatus = OrderIdExtractor.detectStatusFromLines(lines, selected, platform)
            OrderCollector.setStatus(detectedStatus ?: "BLOKIR")

            if (!OrderCollector.isRecording) return
            if (detectedStatus == null || detectedStatus == "BLOKIR") {
                OrderCollector.setMessage("Tab ini ditahan (bukan status update)")
                return
            }

            val ids = OrderIdExtractor.extract(lines, platform)
            if (ids.isNotEmpty()) {
                OrderCollector.addIds(ids)
            }
        } catch (_: Throwable) {
        } finally {
            scanning.set(false)
        }
    }

    private fun collectSellerRoots(): List<Pair<String, AccessibilityNodeInfo>> {
        val list = ArrayList<Pair<String, AccessibilityNodeInfo>>()
        fun add(node: AccessibilityNodeInfo?) {
            if (node == null) return
            val p = node.packageName?.toString().orEmpty()
            if (p.isEmpty() || p == packageName || p == "com.android.systemui" || p.contains("inputmethod")) return
            if (OrderIdExtractor.detectPlatformFromPackage(p) != null) {
                list.add(p to node)
            }
        }
        runCatching {
            val ws = windows
            if (ws != null) {
                for (w in ws) add(w.root)
            }
        }
        if (list.isEmpty()) {
            runCatching { add(rootInActiveWindow) }
        }
        return list
    }

    private fun collectText(
        node: AccessibilityNodeInfo?,
        out: MutableList<String>,
        selected: MutableList<String>,
        depth: Int,
        counter: IntArray
    ) {
        if (node == null || depth > 80 || counter[0] > 1200) return
        counter[0]++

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

        val count = node.childCount
        for (i in 0 until count) {
            val child = node.getChild(i) ?: continue
            collectText(child, out, selected, depth + 1, counter)
            if (counter[0] > 1200) break
        }
    }

    override fun onInterrupt() {}
}
