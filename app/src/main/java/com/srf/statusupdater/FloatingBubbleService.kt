package com.srf.statusupdater

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class FloatingBubbleService : Service(), OrderCollector.Listener {

    private lateinit var wm: WindowManager
    private var barView: LinearLayout? = null
    private var pillBgView: LinearLayout? = null
    private var netMonitor: NetworkMonitor? = null

    private var statusBtn: TextView? = null
    private var netDot: View? = null
    private var countTv: TextView? = null
    private var playBtn: TextView? = null
    private var syncBtn: TextView? = null
    private var msgTv: TextView? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        OrderCollector.init(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        startForegroundNotification()

        OrderCollector.setPlatform(Prefs.getSelectedPlatform(this))
        OrderCollector.setStatus(Prefs.getSelectedStatus(this))
        OrderCollector.onAutoFlushRequested = { scope.launch { flushQueue(isAuto = true) } }
        OrderCollector.addListener(this)

        netMonitor = NetworkMonitor(this) { online ->
            scope.launch { OrderCollector.setOnline(online) }
        }.also { it.start() }

        createPillBar()
        refreshUi()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        refreshUi()
        return START_STICKY
    }

    override fun onDestroy() {
        OrderCollector.removeListener(this)
        OrderCollector.onAutoFlushRequested = null
        OrderCollector.setRecordingState(false)
        netMonitor?.stop()
        netMonitor = null
        stopService(Intent(this, OcrCaptureService::class.java))
        scope.cancel()
        barView?.let { runCatching { wm.removeView(it) } }
        barView = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundNotification() {
        val chId = "srf_floating_pill"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(chId, "SRF Floating", NotificationManager.IMPORTANCE_LOW)
            )
            val n = Notification.Builder(this, chId)
                .setContentTitle("SRF Floating aktif")
                .setContentText("Kapsul otomatis tampil di Seller Center.")
                .setSmallIcon(R.drawable.ic_launcher_fg)
                .build()
            startForeground(101, n)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun roundedBg(colorHex: String, radiusDp: Int, strokeHex: String? = null, strokeDp: Int = 1): GradientDrawable =
        GradientDrawable().apply {
            setColor(runCatching { Color.parseColor(colorHex) }.getOrDefault(Color.WHITE))
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeHex != null) setStroke(dp(strokeDp), Color.parseColor(strokeHex))
        }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun createPillBar() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(10), dp(4), dp(10), dp(2))
            alpha = 1.0f
        }

        // Full-width bottom capsule — NEVER clips buttons on any phone screen!
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            elevation = dp(10).toFloat()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        pillBgView = pill

        val btnStatus = TextView(this).apply {
            text = "SHP • Transit ▾"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(10), dp(7), dp(10), dp(7))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener {
                val list = OrderIdExtractor.ALL_STATUSES
                val idx = list.indexOf(OrderCollector.activeStatus)
                val next = list[(idx + 1) % list.size]
                OrderCollector.setStatus(next)
                Prefs.setSelectedStatus(this@FloatingBubbleService, next)
                OrderCollector.setMessage("Target: $next • ketuk ▶ untuk scan")
            }
        }
        statusBtn = btnStatus
        pill.addView(btnStatus)

        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                marginStart = dp(8)
                marginEnd = dp(4)
            }
        }
        netDot = dot
        pill.addView(dot)

        val tvCount = TextView(this).apply {
            text = "0 baru"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setSingleLine(true)
            setPadding(dp(4), dp(4), dp(6), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnLongClickListener {
                OrderCollector.clear()
                true
            }
        }
        countTv = tvCount
        pill.addView(tvCount)

        // Flexible spacer pushes action buttons cleanly to the right edge
        pill.addView(Space(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })

        val btnPlay = TextView(this).apply {
            text = "▶"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            minWidth = dp(42)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
            setOnClickListener { toggleRecording() }
        }
        playBtn = btnPlay
        pill.addView(btnPlay)

        val btnSync = TextView(this).apply {
            text = "Sync"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = roundedBg("#1D4ED8", 16)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { scope.launch { flushQueue(isAuto = false) } }
            setOnLongClickListener { stopSelf(); true }
        }
        syncBtn = btnSync
        pill.addView(btnSync)

        container.addView(pill)

        val tvMsg = TextView(this).apply {
            text = "Siap • Ketuk ▶ untuk mulai baca ID"
            textSize = 10f
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(Color.WHITE)
            background = roundedBg("#E60F172A", 12)
            setPadding(dp(10), dp(3), dp(10), dp(3))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        }
        msgTv = tvMsg
        container.addView(tvMsg)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(10)
        }

        barView = container
        runCatching { wm.addView(container, lp) }
    }

    private fun toggleRecording() {
        val next = !OrderCollector.isRecording
        if (next && OrderCollector.activePlatform == "TikTok" && !OcrCaptureService.isRunning) {
            OrderCollector.setMessage("Meminta izin OCR lokal TikTok...")
            val intent = Intent(this, ScreenCapturePermissionActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            return
        }
        if (next && OrderCollector.activePlatform != "TikTok" && SrfAccessibilityService.instance == null) {
            OrderCollector.setMessage("Aktifkan Aksesibilitas SRF Floating dulu")
            return
        }
        OrderCollector.setRecordingState(next)
        if (next && OrderCollector.activePlatform != "TikTok") {
            SrfAccessibilityService.scanNow()
        }
    }

    private suspend fun flushQueue(isAuto: Boolean) {
        if (OrderCollector.isSending) return
        if (!OrderCollector.isOnline) {
            if (!isAuto) OrderCollector.setMessage("Offline • ${OrderCollector.queueCount()} di antrean lokal")
            return
        }
        val queue = Prefs.getPendingQueue(this)
        val url = Prefs.getAppUrl(this)

        if (queue.isEmpty()) {
            if (!isAuto) {
                OrderCollector.setSendingState(true)
                OrderCollector.setMessage("Menarik semua data Sheet...")
                when (val cr = SheetApiClient.fetchFullCache(url)) {
                    is SheetApiClient.CacheResult.Ok -> {
                        Prefs.saveCache(this, cr.items)
                        Prefs.setLastSyncTs(this, System.currentTimeMillis())
                        OrderCollector.setMessage("Cache penuh: ${cr.items.size} pesanan")
                    }
                    is SheetApiClient.CacheResult.Err -> OrderCollector.setMessage(cr.message)
                }
                OrderCollector.setSendingState(false)
            }
            return
        }

        OrderCollector.setSendingState(true)
        OrderCollector.setMessage("Sinkron ${queue.size} pesanan...")

        val groups = queue.groupBy { it.platform to it.status }
        val remaining = queue.toMutableList()
        var totalSent = 0
        var lastErr = ""

        for ((key, items) in groups) {
            val (pf, st) = key
            val ids = items.map { it.orderId }.distinct()
            when (val res = SheetApiClient.sendStatusUpdate(url, pf, "", st, ids)) {
                is SheetApiClient.Result.Ok -> {
                    val sentSet = ids.map { it.uppercase() }.toSet()
                    remaining.removeAll { it.platform == pf && it.status == st && it.orderId.uppercase() in sentSet }
                    totalSent += ids.size
                }
                is SheetApiClient.Result.Err -> {
                    lastErr = res.message
                }
            }
        }

        Prefs.savePendingQueue(this, remaining)

        if (totalSent > 0) {
            when (val cr = SheetApiClient.fetchFullCache(url)) {
                is SheetApiClient.CacheResult.Ok -> {
                    Prefs.saveCache(this, cr.items)
                    Prefs.setLastSyncTs(this, System.currentTimeMillis())
                }
                is SheetApiClient.CacheResult.Err -> {}
            }
            OrderCollector.setMessage("Sync $totalSent selesai" + if (remaining.isNotEmpty()) " • sisa ${remaining.size}" else "")
        } else if (lastErr.isNotEmpty()) {
            OrderCollector.setMessage(lastErr)
        }

        OrderCollector.setSendingState(false)
    }

    override fun onChanged() {
        scope.launch { refreshUi() }
    }

    private fun refreshUi() {
        val pillMode = Prefs.getPillMode(this)
        val shouldShow = (pillMode == "all") || OrderCollector.isInSellerCenter
        barView?.visibility = if (shouldShow) View.VISIBLE else View.GONE

        val dark = Prefs.isDarkTheme(this)
        pillBgView?.background = roundedBg(
            if (dark) "#1E293B" else "#FFFFFF",
            24,
            if (dark) "#475569" else "#CBD5E1",
            1
        )
        statusBtn?.apply {
            setTextColor(Color.parseColor(if (dark) "#F8FAFC" else "#0F172A"))
            background = roundedBg(
                if (dark) "#0F172A" else "#F1F5F9",
                16,
                if (dark) "#475569" else "#CBD5E1",
                1
            )
            val pfShort = when (OrderCollector.activePlatform) {
                "TikTok" -> "TT"
                "Lazada" -> "LZD"
                else -> "SHP"
            }
            text = "$pfShort • ${OrderCollector.activeStatus} ▾"
        }

        netDot?.background = roundedBg(if (OrderCollector.isOnline) "#10B981" else "#F59E0B", 99)

        val cnt = OrderCollector.queueCount()
        countTv?.text = "$cnt baru"
        countTv?.setTextColor(Color.parseColor(if (dark) "#F8FAFC" else "#0F172A"))

        val rec = OrderCollector.isRecording
        playBtn?.text = if (rec) "⏸" else "▶"
        playBtn?.background = roundedBg(if (rec) "#DC2626" else "#16A34A", 16)

        syncBtn?.isEnabled = !OrderCollector.isSending
        syncBtn?.alpha = if (OrderCollector.isSending) 0.6f else 1f
        msgTv?.text = OrderCollector.lastMessage

        barView?.requestLayout()
        barView?.invalidate()
    }
}
