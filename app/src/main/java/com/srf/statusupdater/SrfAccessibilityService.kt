package com.srf.statusupdater

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.HandlerThread
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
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

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (OrderCollector.isRecording && OrderCollector.isInSellerCenter) {
                scheduleScan()
            }
            bgHandler?.postDelayed(this, 900L)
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
            scheduleScan()
        } else if (pkg != packageName) {
            // Keluar dari Seller Center (ke Home, WhatsApp, dll.) -> auto-sembunyikan kapsul
            if (OrderCollector.isInSellerCenter) {
                OrderCollector.setInSellerCenter(false)
                if (OrderCollector.isRecording) {
                    OrderCollector.setRecordingState(false)
                }
            }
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
            if (detectedStatus != null && detectedStatus != OrderCollector.activeStatus) {
                OrderCollector.setStatus(detectedStatus)
            }

            if (!OrderCollector.isRecording) return

            val ids = OrderIdExtractor.extract(lines, platform)
            if (ids.isNotEmpty()) {
                OrderCollector.addIds(ids)
            } else if (OrderCollector.queueCount() == 0) {
                OrderCollector.setMessage("Scan ${lines.size} teks • 0 ID")
            }
        } catch (_: Throwable) {
            // Hindari crash/ANR bila node sudah kedaluwarsa saat scroll cepat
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
