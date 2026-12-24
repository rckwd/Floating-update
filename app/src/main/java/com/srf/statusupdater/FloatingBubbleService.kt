package com.srf.statusupdater

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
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
import android.widget.GridLayout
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
    private var platformTv: TextView? = null
    private var modeToggleBtn: TextView? = null
    private var sessionHeaderTv: TextView? = null
    private var msgTv: TextView? = null
    private var syncBtn: TextView? = null
    private var statusChipViews = LinkedHashMap<String, TextView>()
    private var alphaChipViews = ArrayList<Pair<Float, TextView>>()

    private var isPanelOpen = false
    private var syncConfirmUntil = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        OrderCollector.init(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        startForegroundNotification()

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
                .setContentText("Ketuk ▶ di pill untuk mulai baca ID pesanan.")
                .setSmallIcon(R.drawable.ic_launcher_fg)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(101, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(101, n)
            }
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
        val startX = if (savedX >= 0) savedX else (dm.widthPixels - dp(165)).coerceAtLeast(dp(12))
        val startY = if (savedY >= 0) savedY else (dm.heightPixels / 2 - dp(40)).coerceAtLeast(dp(80))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            alpha = Prefs.getOverlayAlpha(this@FloatingBubbleService)
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            elevation = dp(12).toFloat()
            layoutParams = LinearLayout.LayoutParams(dp(278), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
            visibility = View.GONE
        }
        panelView = panel

        // Header: Platform + AUTO/MANUAL toggle + Close
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        val tvPf = TextView(this).apply {
            text = "Shopee"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(2), 0, dp(6), 0)
        }
        platformTv = tvPf
        hdr.addView(tvPf)

        val btnMode = TextView(this).apply {
            text = "AUTO"
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(9), dp(4), dp(9), dp(4))
            setOnClickListener {
                val nextAuto = !OrderCollector.isAutoStatus
                OrderCollector.setAutoMode(nextAuto)
                if (nextAuto && SrfAccessibilityService.instance != null) {
                    SrfAccessibilityService.scanNow()
                }
                refreshUi()
            }
        }
        modeToggleBtn = btnMode
        hdr.addView(btnMode)

        hdr.addView(Space(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        hdr.addView(TextView(this).apply {
            text = "×"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#64748B"))
            setPadding(dp(10), dp(2), dp(8), dp(2))
            setOnClickListener {
                isPanelOpen = false
                refreshUi()
            }
        })
        panel.addView(hdr)

        // 2x3 Status Selector Chips (selalu bisa diklik untuk kunci Manual!)
        val statusGrid = GridLayout(this).apply {
            columnCount = 3
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        statusChipViews.clear()
        OrderIdExtractor.ALL_STATUSES.forEachIndexed { idx, st ->
            val chip = TextView(this).apply {
                text = st
                textSize = 10f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(6), dp(6), dp(6))
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    columnSpec = GridLayout.spec(idx % 3, 1f)
                    setMargins(dp(2), dp(2), dp(2), dp(2))
                }
                setOnClickListener {
                    OrderCollector.selectManualStatus(st)
                    refreshUi()
                }
            }
            statusChipViews[st] = chip
            statusGrid.addView(chip)
        }
        panel.addView(statusGrid)

        // Session Summary & Live Status
        val tvSessionHdr = TextView(this).apply {
            text = "Sesi: 0 ID"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
        }
        sessionHeaderTv = tvSessionHdr
        panel.addView(tvSessionHdr)

        val tvMsg = TextView(this).apply {
            text = "Ketuk ▶ lalu scroll daftar pesanan"
            textSize = 9.5f
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(1), 0, dp(5))
        }
        msgTv = tvMsg
        panel.addView(tvMsg)

        // Scrollable captured IDs list
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(116)).apply {
                bottomMargin = dp(7)
            }
            background = roundedBg("#F1F5F9", 8, "#CBD5E1", 1)
            setPadding(dp(7), dp(5), dp(7), dp(5))
        }
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sessionListContainer = listBox
        scroll.addView(listBox)
        panel.addView(scroll)

        // Transparency quick selector
        val alphaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(7) }
        }
        alphaRow.addView(TextView(this).apply {
            text = "Opasitas:"
            textSize = 9f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#64748B"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(4) }
        })
        alphaChipViews.clear()
        listOf(0.50f to "50%", 0.70f to "70%", 0.85f to "85%", 1.0f to "100%").forEach { (valAlpha, label) ->
            val chip = TextView(this).apply {
                text = label
                textSize = 9f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(5), dp(4), dp(5), dp(4))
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

        // Action Buttons: Reset | Simpan | Kirim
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
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.85f).apply {
                marginEnd = dp(5)
            }
            setOnClickListener { OrderCollector.clearSession() }
        })
        actRow.addView(TextView(this).apply {
            text = "Simpan"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = roundedBg("#16A34A", 9)
            setPadding(dp(8), dp(7), dp(8), dp(7))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.1f).apply {
                marginEnd = dp(5)
            }
            setOnClickListener {
                OrderCollector.setRecordingState(false)
                OrderCollector.commitSessionToLocal()
            }
        })
        val btnSync = TextView(this).apply {
            text = "Kirim"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = roundedBg("#1D4ED8", 9)
            setPadding(dp(8), dp(7), dp(8), dp(7))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.05f)
            setOnClickListener {
                val now = System.currentTimeMillis()
                val q = OrderCollector.queueCount()
                if (q == 0) {
                    scope.launch { flushQueue(isAuto = false) }
                } else if (now > syncConfirmUntil) {
                    syncConfirmUntil = now + 4500L
                    OrderCollector.setMessage("Ketuk 'Yakin?' sekali lagi untuk kirim $q ID")
                    refreshUi()
                } else {
                    syncConfirmUntil = 0L
                    scope.launch { flushQueue(isAuto = false) }
                }
            }
        }
        syncBtn = btnSync
        actRow.addView(btnSync)
        panel.addView(actRow)

        root.addView(panel)

        // Compact Draggable Mini Pill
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
            text = "SHP • Auto • 0 ▾"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = roundedBg("#334155", 99)
            setPadding(dp(9), dp(5), dp(9), dp(5))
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
        OrderCollector.setRecordingState(next)
        if (next) {
            SrfAccessibilityService.scanNow()
        }
    }

    private suspend fun flushQueue(isAuto: Boolean) {
        if (OrderCollector.isSending) return
        val url = Prefs.getAppUrl(this)
        if (!url.contains("/exec")) {
            if (!isAuto) OrderCollector.setMessage("Isi URL /exec di tab Setelan dulu")
            return
        }
        if (!OrderCollector.isOnline) {
            if (!isAuto) OrderCollector.setMessage("Offline • ${OrderCollector.queueCount()} di antrean lokal")
            return
        }
        val queue = Prefs.getPendingQueue(this)

        if (queue.isEmpty()) {
            if (!isAuto) {
                OrderCollector.setSendingState(true)
                OrderCollector.setMessage("Menarik cache dari Sheet...")
                when (val cr = SheetApiClient.fetchFullCache(url)) {
                    is SheetApiClient.CacheResult.Ok -> {
                        Prefs.saveCache(this, cr.items)
                        OrderCollector.invalidateCacheIndex()
                        Prefs.setLastSyncTs(this, System.currentTimeMillis())
                        OrderCollector.setMessage("Cache siap: ${cr.items.size} data")
                    }
                    is SheetApiClient.CacheResult.Err -> OrderCollector.setMessage(cr.message)
                }
                OrderCollector.setSendingState(false)
            }
            return
        }

        OrderCollector.setSendingState(true)
        OrderCollector.setMessage("Mengirim ${queue.size} pesanan...")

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
            OrderCollector.setMessage("✓ Terkirim $totalSent ID" + if (remaining.isNotEmpty()) " • sisa ${remaining.size}" else "")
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

        platformTv?.text = OrderCollector.activePlatform
        platformTv?.setTextColor(textCol)

        val isAuto = OrderCollector.isAutoStatus
        modeToggleBtn?.apply {
            text = if (isAuto) "AUTO" else "MANUAL"
            setTextColor(Color.WHITE)
            background = roundedBg(if (isAuto) "#0284C7" else "#16A34A", 8)
        }

        val activeSt = OrderCollector.activeStatus
        statusChipViews.forEach { (st, tv) ->
            val selected = activeSt.equals(st, ignoreCase = true)
            tv.setTextColor(
                when {
                    selected -> Color.WHITE
                    dark -> Color.parseColor("#CBD5E1")
                    else -> Color.parseColor("#334155")
                }
            )
            tv.background = roundedBg(
                when {
                    selected && isAuto -> "#0284C7"
                    selected -> "#16A34A"
                    dark -> "#1E293B"
                    else -> "#F1F5F9"
                },
                8,
                when {
                    selected && isAuto -> "#0284C7"
                    selected -> "#16A34A"
                    else -> panelBorder
                },
                1
            )
        }

        val rec = OrderCollector.isRecording
        playBtn?.text = if (rec) "⏸" else "▶"
        playBtn?.background = roundedBg(if (rec) "#DC2626" else "#16A34A", 99)

        val stPill = when {
            activeSt == "BLOKIR" -> if (isAuto) "A:Blok" else "M:Blok"
            activeSt == "Auto" -> "Auto"
            isAuto -> "A:$activeSt"
            else -> "M:$activeSt"
        }
        expandBtn?.text = "$pfShort • $stPill • $sessionCnt" + if (isPanelOpen) " ▴" else " ▾"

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
                    text = "Belum ada ID.\nPilih AUTO atau status Manual, lalu tekan ▶."
                    textSize = 10f
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor("#64748B"))
                    setPadding(dp(4), dp(16), dp(4), dp(16))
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
        val confirming = System.currentTimeMillis() <= syncConfirmUntil && qCnt > 0
        syncBtn?.text = if (confirming) "Yakin?" else if (qCnt > 0) "Kirim ($qCnt)" else "Kirim"
        syncBtn?.background = roundedBg(if (confirming) "#DC2626" else "#1D4ED8", 9)

        rootView?.requestLayout()
        rootView?.invalidate()
    }
}
