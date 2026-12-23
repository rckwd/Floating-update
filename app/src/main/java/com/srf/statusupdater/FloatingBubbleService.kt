package com.srf.statusupdater

import android.annotation.SuppressLint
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
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class FloatingBubbleService : Service(), OrderCollector.Listener {

    private lateinit var wm: WindowManager
    private lateinit var windowLp: WindowManager.LayoutParams
    private var rootView: LinearLayout? = null
    private var panelView: LinearLayout? = null
    private var miniRow: LinearLayout? = null
    private var sessionListContainer: LinearLayout? = null
    private var netMonitor: NetworkMonitor? = null

    private var playBtn: TextView? = null
    private var expandBtn: TextView? = null
    private var statusBtn: TextView? = null
    private var sessionHeaderTv: TextView? = null
    private var msgTv: TextView? = null
    private var syncBtn: TextView? = null
    private var alphaChipViews = ArrayList<Pair<Float, TextView>>()

    private var isPanelOpen = false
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

        createFloatingUi()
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
        rootView?.let { runCatching { wm.removeView(it) } }
        rootView = null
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
                .setContentText("Ketuk ▶ mini di Seller Center.")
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

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDrag(view: View) {
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        view.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = windowLp.x
                    initY = windowLp.y
                    touchX = ev.rawX
                    touchY = ev.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - touchX).toInt()
                    val dy = (ev.rawY - touchY).toInt()
                    if (Math.abs(dx) > dp(4) || Math.abs(dy) > dp(4)) moved = true
                    if (moved) {
                        val dm = resources.displayMetrics
                        windowLp.x = (initX + dx).coerceIn(0, (dm.widthPixels - dp(90)).coerceAtLeast(0))
                        windowLp.y = (initY + dy).coerceIn(dp(28), (dm.heightPixels - dp(120)).coerceAtLeast(dp(28)))
                        rootView?.let { runCatching { wm.updateViewLayout(it, windowLp) } }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        Prefs.setOverlayPos(this, windowLp.x, windowLp.y)
                    } else {
                        view.performClick()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun createFloatingUi() {
        val dm = resources.displayMetrics
        val savedX = Prefs.getOverlayX(this)
        val savedY = Prefs.getOverlayY(this)
        val startX = if (savedX >= 0) savedX else (dm.widthPixels - dp(140)).coerceAtLeast(dp(12))
        val startY = if (savedY >= 0) savedY else (dm.heightPixels / 2 - dp(40)).coerceAtLeast(dp(80))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            alpha = Prefs.getOverlayAlpha(this@FloatingBubbleService)
        }

        // Expandable Session Panel (Buka/Tutup — displays all captured IDs + total + transparency + actions!)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            elevation = dp(12).toFloat()
            layoutParams = LinearLayout.LayoutParams(dp(268), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
            visibility = View.GONE
        }
        panelView = panel

        // Panel Header
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        }
        // Read-only auto-detected status (tidak bisa diklik manual agar tidak salah ubah!)
        val btnStatus = TextView(this).apply {
            text = "TT • Auto"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(9), dp(5), dp(9), dp(5))
            isClickable = false
            isFocusable = false
        }
        statusBtn = btnStatus
        hdr.addView(btnStatus)
        hdr.addView(Space(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        hdr.addView(TextView(this).apply {
            text = "×"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#64748B"))
            setPadding(dp(10), dp(2), dp(10), dp(2))
            setOnClickListener {
                isPanelOpen = false
                refreshUi()
            }
        })
        panel.addView(hdr)

        // Session Total & Live Status
        val tvSessionHdr = TextView(this).apply {
            text = "Terbaca di sesi: 0 ID"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
        }
        sessionHeaderTv = tvSessionHdr
        panel.addView(tvSessionHdr)

        val tvMsg = TextView(this).apply {
            text = "Ketuk ▶ lalu scroll ke bawah"
            textSize = 10f
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, dp(6))
        }
        msgTv = tvMsg
        panel.addView(tvMsg)

        // Scrollable captured IDs list
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(128)).apply {
                bottomMargin = dp(8)
            }
            background = roundedBg("#F1F5F9", 8, "#CBD5E1", 1)
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sessionListContainer = listBox
        scroll.addView(listBox)
        panel.addView(scroll)

        // Transparency quick selector (50% | 70% | 85% | 100%)
        val alphaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }
        alphaRow.addView(TextView(this).apply {
            text = "Transparan:"
            textSize = 9.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#64748B"))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(5)
            }
        })
        alphaChipViews.clear()
        listOf(0.50f to "50%", 0.70f to "70%", 0.85f to "85%", 1.0f to "100%").forEach { (valAlpha, label) ->
            val chip = TextView(this).apply {
                text = label
                textSize = 9.5f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(4), dp(6), dp(4))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(3)
                }
                setOnClickListener {
                    Prefs.setOverlayAlpha(this@FloatingBubbleService, valAlpha)
                    refreshUi()
                }
            }
            alphaChipViews.add(valAlpha to chip)
            alphaRow.addView(chip)
        }
        panel.addView(alphaRow)

        // Action Buttons: Reset | Cocokkan | Sync
        val actRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        actRow.addView(TextView(this).apply {
            text = "Reset"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#B91C1C"))
            background = roundedBg("#FEE2E2", 9)
            setPadding(dp(8), dp(7), dp(8), dp(7))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f).apply {
                marginEnd = dp(5)
            }
            setOnClickListener { OrderCollector.clearSession() }
        })
        actRow.addView(TextView(this).apply {
            text = "Cocokkan"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = roundedBg("#16A34A", 9)
            setPadding(dp(8), dp(7), dp(8), dp(7))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f).apply {
                marginEnd = dp(5)
            }
            setOnClickListener {
                OrderCollector.setRecordingState(false)
                OrderCollector.commitSessionToLocal()
            }
        })
        val btnSync = TextView(this).apply {
            text = "Sync"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = roundedBg("#1D4ED8", 9)
            setPadding(dp(8), dp(7), dp(8), dp(7))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f)
            setOnClickListener { scope.launch { flushQueue(isAuto = false) } }
        }
        syncBtn = btnSync
        actRow.addView(btnSync)
        panel.addView(actRow)

        root.addView(panel)

        // Compact Draggable Mini Pill (NEVER blocks bottom nav!)
        val mini = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(5), dp(8), dp(5))
            elevation = dp(10).toFloat()
            background = roundedBg("#E60F172A", 99, "#475569", 1)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        miniRow = mini

        val btnPlay = TextView(this).apply {
            text = "▶"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = roundedBg("#16A34A", 99)
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(6) }
            setOnClickListener { toggleRecording() }
        }
        playBtn = btnPlay
        mini.addView(btnPlay)

        val btnExpand = TextView(this).apply {
            text = "TT • 0 ▾"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = roundedBg("#334155", 99)
            setPadding(dp(8), dp(5), dp(8), dp(5))
            setOnClickListener {
                isPanelOpen = !isPanelOpen
                refreshUi()
            }
        }
        expandBtn = btnExpand
        mini.addView(btnExpand)

        attachDrag(mini)
        attachDrag(btnExpand)
        root.addView(mini)

        windowLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
        }

        rootView = root
        runCatching { wm.addView(root, windowLp) }
    }

    private fun toggleRecording() {
        val next = !OrderCollector.isRecording
        if (next && SrfAccessibilityService.instance == null) {
            OrderCollector.setMessage("Aktifkan Aksesibilitas SRF Floating dulu")
            isPanelOpen = true
            refreshUi()
            return
        }
        // On Android 11+ (API 30+), TikTok OCR runs silently via AccessibilityService.takeScreenshot()!
        if (next && OrderCollector.activePlatform == "TikTok" && Build.VERSION.SDK_INT < Build.VERSION_CODES.R && !OcrCaptureService.isRunning) {
            OrderCollector.setMessage("Meminta izin OCR TikTok...")
            val intent = Intent(this, ScreenCapturePermissionActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            return
        }
        OrderCollector.setRecordingState(next)
        if (next) {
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
                OrderCollector.setMessage("Menarik cache penuh...")
                when (val cr = SheetApiClient.fetchFullCache(url)) {
                    is SheetApiClient.CacheResult.Ok -> {
                        Prefs.saveCache(this, cr.items)
                        OrderCollector.invalidateCacheIndex()
                        Prefs.setLastSyncTs(this, System.currentTimeMillis())
                        OrderCollector.setMessage("Cache latar: ${cr.items.size} data siap")
                    }
                    is SheetApiClient.CacheResult.Err -> OrderCollector.setMessage(cr.message)
                }
                OrderCollector.setSendingState(false)
            }
            return
        }

        OrderCollector.setSendingState(true)
        OrderCollector.setMessage("Sync ${queue.size} pesanan...")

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
                    val now = System.currentTimeMillis()
                    val syncedLogs = items
                        .distinctBy { it.orderId.uppercase() }
                        .map {
                            RecentUpdate(
                                orderId = it.orderId,
                                platform = it.platform,
                                toko = it.toko,
                                resi = it.resi,
                                variasi = it.variasi,
                                oldStatus = it.oldStatus,
                                newStatus = it.status,
                                hasil = "Tersinkron",
                                waktu = now
                            )
                        }
                    Prefs.recordRecentUpdates(this, syncedLogs)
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
                    OrderCollector.invalidateCacheIndex()
                    Prefs.setLastSyncTs(this, System.currentTimeMillis())
                }
                is SheetApiClient.CacheResult.Err -> {}
            }
            OrderCollector.setMessage("✓ Sync $totalSent selesai" + if (remaining.isNotEmpty()) " • sisa ${remaining.size}" else "")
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
        rootView?.visibility = if (shouldShow) View.VISIBLE else View.GONE
        val currentAlpha = Prefs.getOverlayAlpha(this)
        rootView?.alpha = currentAlpha

        val dark = Prefs.isDarkTheme(this)
        val panelBg = if (dark) "#0F172A" else "#FFFFFF"
        val panelBorder = if (dark) "#475569" else "#CBD5E1"
        val textCol = Color.parseColor(if (dark) "#F8FAFC" else "#0F172A")
        val subCol = Color.parseColor(if (dark) "#94A3B8" else "#64748B")

        panelView?.background = roundedBg(panelBg, 16, panelBorder, 1)
        panelView?.visibility = if (isPanelOpen) View.VISIBLE else View.GONE

        val pfShort = when (OrderCollector.activePlatform) {
            "TikTok" -> "TT"
            "Lazada" -> "LZD"
            else -> "SHP"
        }
        val sessionItems = OrderCollector.sessionSnapshot()
        val sessionCnt = sessionItems.size
        val qCnt = OrderCollector.queueCount()

        statusBtn?.apply {
            setTextColor(textCol)
            background = roundedBg(if (dark) "#1E293B" else "#F1F5F9", 10, panelBorder, 1)
            val stDisplay = if (OrderCollector.activeStatus == "BLOKIR") "Tab Ditahan" else "${OrderCollector.activeStatus} (Auto)"
            text = "$pfShort • $stDisplay"
        }

        val rec = OrderCollector.isRecording
        playBtn?.text = if (rec) "⏸" else "▶"
        playBtn?.background = roundedBg(if (rec) "#DC2626" else "#16A34A", 99)

        expandBtn?.text = "$pfShort • $sessionCnt" + if (isPanelOpen) " ▴" else " ▾"

        val updCnt = sessionItems.count { it.matchState == "update" }
        val sameCnt = sessionItems.count { it.matchState == "same" }
        val rejCnt = sessionItems.count { it.matchState != "update" && it.matchState != "same" }
        sessionHeaderTv?.text = "Sesi: $sessionCnt ($updCnt upd • $sameCnt sama • $rejCnt tolak)"
        sessionHeaderTv?.setTextColor(textCol)

        msgTv?.text = OrderCollector.lastMessage
        msgTv?.setTextColor(subCol)

        sessionListContainer?.let { box ->
            box.removeAllViews()
            if (sessionItems.isEmpty()) {
                box.addView(TextView(this).apply {
                    text = "Belum ada ID terbaca.\nTekan ▶ lalu geser ke bawah."
                    textSize = 10f
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor("#64748B"))
                    setPadding(dp(4), dp(18), dp(4), dp(18))
                })
            } else {
                sessionItems.forEachIndexed { idx, entry ->
                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        val bgHex = when (entry.matchState) {
                            "update" -> "#ECFDF5"
                            "same" -> "#F1F5F9"
                            "protected" -> "#FFFBEB"
                            "blocked" -> "#FFF7ED"
                            else -> "#FEF2F2"
                        }
                        val strokeHex = when (entry.matchState) {
                            "update" -> "#86EFAC"
                            "same" -> "#CBD5E1"
                            "protected" -> "#FCD34D"
                            "blocked" -> "#FDBA74"
                            else -> "#FCA5A5"
                        }
                        background = roundedBg(bgHex, 8, strokeHex, 1)
                        setPadding(dp(7), dp(5), dp(7), dp(5))
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(4) }
                    }
                    val top = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    top.addView(TextView(this).apply {
                        text = "${sessionItems.size - idx}. ${entry.orderId}"
                        textSize = 10f
                        setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                        setTextColor(Color.parseColor("#0F172A"))
                        setSingleLine(true)
                        ellipsize = TextUtils.TruncateAt.END
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    val konfSuffix = when (entry.targetKonfirmasi) {
                        "-" -> " -"
                        "Belum Kembali" -> " (Blm)"
                        else -> ""
                    }
                    val badgeTxt = when (entry.matchState) {
                        "update" -> if (entry.oldStatus.isNotBlank()) "${entry.oldStatus}→${entry.status}$konfSuffix" else "→${entry.status}$konfSuffix"
                        "same" -> "✓ Sama"
                        "protected" -> "Terkunci"
                        "blocked" -> "Tolak alur"
                        else -> "Tidak ada"
                    }
                    val badgeCol = when (entry.matchState) {
                        "update" -> "#047857"
                        "same" -> "#475569"
                        "protected" -> "#B45309"
                        "blocked" -> "#C2410C"
                        else -> "#B91C1C"
                    }
                    top.addView(TextView(this).apply {
                        text = badgeTxt
                        textSize = 9f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.parseColor(badgeCol))
                        setPadding(dp(5), 0, 0, 0)
                    })
                    card.addView(top)

                    val meta = listOf(entry.toko, entry.sku, entry.variasi)
                        .filter { it.isNotBlank() }
                        .joinToString(" • ")
                    if (meta.isNotBlank()) {
                        card.addView(TextView(this).apply {
                            text = meta
                            textSize = 9.5f
                            setTextColor(Color.parseColor("#334155"))
                            setSingleLine(true)
                            ellipsize = TextUtils.TruncateAt.END
                            setPadding(0, dp(1), 0, 0)
                        })
                    }
                    box.addView(card)
                }
            }
        }

        alphaChipViews.forEach { (valAlpha, tv) ->
            val act = Math.abs(valAlpha - currentAlpha) < 0.05f
            tv.setTextColor(if (act) Color.WHITE else Color.parseColor("#475569"))
            tv.background = roundedBg(if (act) "#16A34A" else "#E2E8F0", 6)
        }

        syncBtn?.isEnabled = !OrderCollector.isSending
        syncBtn?.alpha = if (OrderCollector.isSending) 0.6f else 1f
        syncBtn?.text = if (qCnt > 0) "Sync ($qCnt)" else "Sync"

        rootView?.requestLayout()
        rootView?.invalidate()
    }
}
