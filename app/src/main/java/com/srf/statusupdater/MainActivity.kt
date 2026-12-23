package com.srf.statusupdater

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity(), OrderCollector.Listener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var netMonitor: NetworkMonitor? = null

    private var activeTab = "ringkasan" // ringkasan | antrean | pengaturan
    private var feedMode = "updates" // updates | cache
    private var statusFilter = "Semua"
    private var storeFilter = "Semua"
    private var searchQuery = ""

    private data class Palette(
        val bg: String,
        val surface: String,
        val surfaceAlt: String,
        val border: String,
        val text: String,
        val subText: String,
        val accent: String,
        val accentSoft: String
    )

    private fun pal(): Palette = if (Prefs.isDarkTheme(this)) {
        Palette(
            bg = "#0B1120",
            surface = "#111827",
            surfaceAlt = "#1E293B",
            border = "#283548",
            text = "#F8FAFC",
            subText = "#94A3B8",
            accent = "#22C55E",
            accentSoft = "#142D20"
        )
    } else {
        Palette(
            bg = "#F6F8FB",
            surface = "#FFFFFF",
            surfaceAlt = "#F1F5F9",
            border = "#E2E8F0",
            text = "#0F172A",
            subText = "#64748B",
            accent = "#16A34A",
            accentSoft = "#ECFDF5"
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OrderCollector.init(this)
        OrderCollector.setPlatform(Prefs.getSelectedPlatform(this))
        OrderCollector.setStatus(Prefs.getSelectedStatus(this))
        OrderCollector.addListener(this)

        netMonitor = NetworkMonitor(this) { online ->
            scope.launch { OrderCollector.setOnline(online) }
        }.also { it.start() }

        ensureOverlayServiceIfAllowed()
        rebuildScreen()
    }

    override fun onResume() {
        super.onResume()
        ensureOverlayServiceIfAllowed()
        rebuildScreen()
    }

    override fun onDestroy() {
        OrderCollector.removeListener(this)
        netMonitor?.stop()
        scope.cancel()
        super.onDestroy()
    }

    override fun onChanged() {
        scope.launch { rebuildScreen() }
    }

    private fun ensureOverlayServiceIfAllowed() {
        if (Settings.canDrawOverlays(this)) {
            val intent = Intent(this, FloatingBubbleService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun bg(hex: String, radius: Int = 12, stroke: String? = null, strokeDp: Int = 1): GradientDrawable =
        GradientDrawable().apply {
            setColor(runCatching { Color.parseColor(hex) }.getOrDefault(Color.WHITE))
            cornerRadius = dp(radius).toFloat()
            if (stroke != null) setStroke(dp(strokeDp), Color.parseColor(stroke))
        }

    private fun isAccessibilityEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val expected = "$packageName/${SrfAccessibilityService::class.java.name}"
        return TextUtils.SimpleStringSplitter(':').apply { setString(enabled) }
            .any { it.equals(expected, ignoreCase = true) }
    }

    private fun isBatteryOptimizedIgnored(): Boolean {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun formatTime(ts: Long): String {
        if (ts <= 0L) return "Belum sinkron"
        return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))
    }

    private fun statusColors(status: String): Pair<String, String> = when (status) {
        "Transit" -> "#E0F2FE" to "#0369A1"
        "Terkirim" -> "#D1FAE5" to "#047857"
        "Selesai" -> "#DCFCE7" to "#15803D"
        "Batal" -> "#FEE2E2" to "#B91C1C"
        "Gagal" -> "#FFEDD5" to "#C2410C"
        "Retur" -> "#F3E8FF" to "#7E22CE"
        else -> "#F1F5F9" to "#475569"
    }

    private fun platformLogoRes(platform: String): Int = when {
        platform.contains("TikTok", ignoreCase = true) || platform.contains("Tokopedia", ignoreCase = true) -> R.drawable.logo_tiktok
        platform.contains("Lazada", ignoreCase = true) -> R.drawable.logo_lazada
        else -> R.drawable.logo_shopee
    }

    private fun makeLogoView(platform: String, sizeDp: Int = 22): ImageView =
        ImageView(this).apply {
            setImageResource(platformLogoRes(platform))
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply {
                marginEnd = dp(8)
            }
        }

    private fun rebuildScreen() {
        val p = pal()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(p.bg))
        }

        // Top Header
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor(p.surface))
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }

        // Green SRF Floating icon in header
        hdr.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher_fg)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(10) }
        })

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "SRF Floating"
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(p.text))
        })
        titleCol.addView(TextView(this).apply {
            text = "v2.0.9 • Support Resi Floating"
            textSize = 10f
            setTextColor(Color.parseColor(p.subText))
        })
        hdr.addView(titleCol)

        val online = OrderCollector.isOnline
        hdr.addView(TextView(this).apply {
            text = if (online) "● Online" else "● Offline"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(if (online) "#047857" else "#B45309"))
            background = bg(if (online) "#ECFDF5" else "#FFFBEB", 20, if (online) "#A7F3D0" else "#FDE68A")
            setPadding(dp(9), dp(4), dp(9), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
        })

        val isDark = Prefs.isDarkTheme(this)
        hdr.addView(TextView(this).apply {
            text = if (isDark) "☀" else "☾"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(p.text))
            background = bg(p.surfaceAlt, 9, p.border)
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(6) }
            setOnClickListener {
                Prefs.setDarkTheme(this@MainActivity, !isDark)
                OrderCollector.notifyStyleChanged()
                rebuildScreen()
            }
        })

        hdr.addView(TextView(this).apply {
            text = "↻"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(p.text))
            background = bg(p.surfaceAlt, 9, p.border)
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
            setOnClickListener { triggerSyncNow() }
        })
        root.addView(hdr)

        root.addView(View(this).apply {
            setBackgroundColor(Color.parseColor(p.border))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
        })

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(22))
        }

        when (activeTab) {
            "ringkasan" -> buildRingkasan(body, p)
            "antrean" -> buildAntrean(body, p)
            else -> buildPengaturan(body, p)
        }
        scroll.addView(body)
        root.addView(scroll)

        root.addView(View(this).apply {
            setBackgroundColor(Color.parseColor(p.border))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
        })
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor(p.surface))
            setPadding(dp(8), dp(7), dp(8), dp(9))
        }
        val qCnt = Prefs.getPendingQueue(this).size
        listOf(
            "ringkasan" to "Ringkasan",
            "antrean" to if (qCnt > 0) "Antrean ($qCnt)" else "Antrean",
            "pengaturan" to "Pengaturan"
        ).forEach { (key, label) ->
            val act = activeTab == key
            nav.addView(TextView(this).apply {
                text = label
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(if (act) p.accent else p.subText))
                background = if (act) bg(p.accentSoft, 10) else null
                setPadding(dp(6), dp(9), dp(6), dp(9))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(3); marginEnd = dp(3)
                }
                setOnClickListener {
                    activeTab = key
                    rebuildScreen()
                }
            })
        }
        root.addView(nav)
        setContentView(root)
    }

    private fun card(p: Palette, strokeOverride: String? = null): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg(p.surface, 14, strokeOverride ?: p.border)
            setPadding(dp(13), dp(12), dp(13), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }

    private fun buildRingkasan(col: LinearLayout, p: Palette) {
        val cache = Prefs.getCache(this)
        val queue = Prefs.getPendingQueue(this)
        val lastTs = Prefs.getLastSyncTs(this)

        // Sync Banner
        val syncCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val warn = queue.isNotEmpty()
            background = bg(
                if (warn) (if (Prefs.isDarkTheme(this@MainActivity)) "#29200A" else "#FFFDF5") else p.surface,
                14,
                if (warn) "#F59E0B" else p.border
            )
            setPadding(dp(13), dp(12), dp(13), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        val scLeft = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        scLeft.addView(TextView(this).apply {
            text = if (queue.isNotEmpty()) "${queue.size} update menunggu sinyal" else "Cache latar: ${cache.size} data siap"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(p.text))
        })
        scLeft.addView(TextView(this).apply {
            text = if (queue.isNotEmpty()) "Cek lokal cepat • Auto-sync saat Online" else "Cek duplikat lokal • Sync terakhir: ${formatTime(lastTs)}"
            textSize = 10f
            setTextColor(Color.parseColor(p.subText))
            setPadding(0, dp(2), 0, 0)
        })
        syncCard.addView(scLeft)
        syncCard.addView(TextView(this).apply {
            text = if (queue.isNotEmpty()) "Antrean" else "Tarik Data"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = bg(if (queue.isNotEmpty()) "#D97706" else p.accent, 9)
            setPadding(dp(11), dp(7), dp(11), dp(7))
            setOnClickListener {
                if (queue.isNotEmpty()) {
                    activeTab = "antrean"
                    rebuildScreen()
                } else {
                    triggerSyncNow()
                }
            }
        })
        col.addView(syncCard)

        // Store Filter Chips (Semua (N) | SEKAROFFICIAL (N) | HAYLA (N) | ...)
        val storeCounts = LinkedHashMap<String, Int>()
        cache.forEach { item ->
            val stName = item.toko.trim().ifBlank { "LAINNYA" }
            storeCounts[stName] = (storeCounts[stName] ?: 0) + 1
        }
        if (storeFilter != "Semua" && !storeCounts.containsKey(storeFilter)) {
            storeFilter = "Semua"
        }

        val storeScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        val storeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val chipList = listOf("Semua" to cache.size) + storeCounts.entries.sortedByDescending { it.value }.map { it.key to it.value }
        chipList.forEach { (storeName, cnt) ->
            val act = storeFilter == storeName
            storeRow.addView(TextView(this).apply {
                text = "$storeName ($cnt)"
                textSize = 10.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(if (act) "#FFFFFF" else p.text))
                background = bg(if (act) p.accent else p.surface, 10, if (act) p.accent else p.border)
                setPadding(dp(11), dp(7), dp(11), dp(7))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6) }
                setOnClickListener {
                    storeFilter = storeName
                    rebuildScreen()
                }
            })
        }
        storeScroll.addView(storeRow)
        col.addView(storeScroll)

        // Filter cache by store for accurate KPI numbers
        val storeScoped = if (storeFilter == "Semua") cache else cache.filter {
            it.toko.trim().ifBlank { "LAINNYA" }.equals(storeFilter, ignoreCase = true)
        }

        // 2x3 KPI Grid
        val statuses = OrderIdExtractor.ALL_STATUSES
        val grid = GridLayout(this).apply {
            columnCount = 3
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        statuses.forEachIndexed { idx, st ->
            val cnt = storeScoped.count { it.status.equals(st, ignoreCase = true) }
            val act = feedMode == "cache" && statusFilter == st
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = bg(if (act) p.accentSoft else p.surface, 12, if (act) p.accent else p.border, if (act) 2 else 1)
                setPadding(dp(10), dp(9), dp(10), dp(9))
                val gp = GridLayout.LayoutParams().apply {
                    width = 0
                    columnSpec = GridLayout.spec(idx % 3, 1f)
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                }
                layoutParams = gp
                setOnClickListener {
                    if (feedMode == "cache" && statusFilter == st) {
                        statusFilter = "Semua"
                        feedMode = "updates"
                    } else {
                        statusFilter = st
                        feedMode = "cache"
                    }
                    rebuildScreen()
                }
            }
            cell.addView(TextView(this).apply {
                text = st
                textSize = 10f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(p.subText))
            })
            cell.addView(TextView(this).apply {
                text = cnt.toString()
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(p.text))
            })
            grid.addView(cell)
        }
        col.addView(grid)

        // Clean 2-mode switcher: Update Terbaru (default) vs Cari Cache Lokal
        val recentLogs = Prefs.getRecentUpdates(this)
        val queueScoped = if (storeFilter == "Semua") queue else queue.filter {
            it.toko.trim().ifBlank { "LAINNYA" }.equals(storeFilter, ignoreCase = true)
        }
        val recentScoped = if (storeFilter == "Semua") recentLogs else recentLogs.filter {
            it.toko.trim().ifBlank { "LAINNYA" }.equals(storeFilter, ignoreCase = true)
        }
        val totalUpdates = queueScoped.size + recentScoped.size

        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        listOf(
            "updates" to "Update Terbaru ($totalUpdates)",
            "cache" to "Cari Cache (${storeScoped.size})"
        ).forEachIndexed { idx, (key, label) ->
            val act = feedMode == key
            modeRow.addView(TextView(this).apply {
                text = label
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(if (act) "#FFFFFF" else p.text))
                background = bg(if (act) p.accent else p.surface, 10, if (act) p.accent else p.border)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = if (idx == 0) dp(6) else 0
                }
                setOnClickListener {
                    feedMode = key
                    if (key == "updates") statusFilter = "Semua"
                    rebuildScreen()
                }
            })
        }
        col.addView(modeRow)

        val feedContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        if (feedMode == "updates") {
            if (recentLogs.isNotEmpty()) {
                val hdrUpdates = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) }
                }
                hdrUpdates.addView(TextView(this).apply {
                    text = "Hanya menampilkan pesanan yang disentuh SRF Floating"
                    textSize = 10f
                    setTextColor(Color.parseColor(p.subText))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                hdrUpdates.addView(TextView(this).apply {
                    text = "Bersihkan"
                    textSize = 10f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.parseColor("#B45309"))
                    setPadding(dp(8), dp(3), dp(8), dp(3))
                    background = bg(if (Prefs.isDarkTheme(this@MainActivity)) "#29200A" else "#FFFBEB", 8, "#FDE68A")
                    setOnClickListener {
                        Prefs.clearRecentUpdates(this@MainActivity)
                        rebuildScreen()
                    }
                })
                col.addView(hdrUpdates)
            }

            if (queueScoped.isEmpty() && recentScoped.isEmpty()) {
                feedContainer.addView(card(p).apply {
                    addView(TextView(this@MainActivity).apply {
                        text = "Belum ada update baru.\nCache latar (${cache.size} data) tetap aktif untuk cek duplikat cepat — buka Seller Center & tekan ▶."
                        textSize = 11.5f
                        gravity = Gravity.CENTER
                        setTextColor(Color.parseColor(p.subText))
                        setPadding(dp(10), dp(18), dp(10), dp(18))
                    })
                })
            } else {
                queueScoped.forEach { q ->
                    val (stBg, stFg) = statusColors(q.status)
                    val transition = if (q.oldStatus.isNotBlank() && !q.oldStatus.equals(q.status, ignoreCase = true)) {
                        "${q.oldStatus} → ${q.status}"
                    } else {
                        "Baru → ${q.status}"
                    }
                    feedContainer.addView(card(p, strokeOverride = "#F59E0B").apply {
                        val topRow = LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                        }
                        topRow.addView(makeLogoView(q.platform, 20))
                        topRow.addView(TextView(this@MainActivity).apply {
                            text = q.toko.ifBlank { q.platform }
                            textSize = 11.5f
                            setTypeface(null, Typeface.BOLD)
                            setTextColor(Color.parseColor(p.text))
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        })
                        topRow.addView(TextView(this@MainActivity).apply {
                            text = transition
                            textSize = 9.5f
                            setTypeface(null, Typeface.BOLD)
                            setTextColor(Color.parseColor(stFg))
                            background = bg(stBg, 20)
                            setPadding(dp(8), dp(2), dp(8), dp(2))
                        })
                        addView(topRow)
                        addView(TextView(this@MainActivity).apply {
                            text = q.orderId
                            textSize = 12f
                            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                            setTextColor(Color.parseColor(p.text))
                            setPadding(0, dp(4), 0, dp(2))
                        })
                        addView(TextView(this@MainActivity).apply {
                            text = "Antrean lokal ${formatTime(q.waktu)} • Menunggu sync"
                            textSize = 10f
                            setTextColor(Color.parseColor("#B45309"))
                        })
                    })
                }

                recentScoped.take(100).forEach { r ->
                    val (stBg, stFg) = statusColors(r.newStatus)
                    val transition = if (r.oldStatus.isNotBlank() && !r.oldStatus.equals(r.newStatus, ignoreCase = true)) {
                        "${r.oldStatus} → ${r.newStatus}"
                    } else {
                        "→ ${r.newStatus}"
                    }
                    feedContainer.addView(card(p, strokeOverride = "#10B981").apply {
                        val topRow = LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                        }
                        topRow.addView(makeLogoView(r.platform, 20))
                        topRow.addView(TextView(this@MainActivity).apply {
                            text = r.toko.ifBlank { r.platform }
                            textSize = 11.5f
                            setTypeface(null, Typeface.BOLD)
                            setTextColor(Color.parseColor(p.text))
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        })
                        topRow.addView(TextView(this@MainActivity).apply {
                            text = transition
                            textSize = 9.5f
                            setTypeface(null, Typeface.BOLD)
                            setTextColor(Color.parseColor(stFg))
                            background = bg(stBg, 20)
                            setPadding(dp(8), dp(2), dp(8), dp(2))
                        })
                        addView(topRow)
                        addView(TextView(this@MainActivity).apply {
                            text = r.orderId
                            textSize = 12f
                            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                            setTextColor(Color.parseColor(p.text))
                            setPadding(0, dp(4), 0, dp(2))
                        })
                        val detail = listOf(r.resi, r.variasi).filter { it.isNotBlank() }.joinToString(" • ")
                        addView(TextView(this@MainActivity).apply {
                            text = "Tersinkron ${formatTime(r.waktu)}" + if (detail.isNotBlank()) " • $detail" else ""
                            textSize = 10f
                            setTextColor(Color.parseColor("#047857"))
                        })
                    })
                }
            }
            col.addView(feedContainer)
            return
        }

        // Cache mode: only shown when user intentionally taps 'Cari Cache' or a KPI card
        fun renderOrderFeed() {
            feedContainer.removeAllViews()
            val q = searchQuery.trim().lowercase()
            val filtered = storeScoped.filter { item ->
                val stOk = statusFilter == "Semua" || item.status.equals(statusFilter, ignoreCase = true)
                val qOk = q.isEmpty() || "${item.orderId} ${item.resi} ${item.toko} ${item.platform} ${item.variasi}".lowercase().contains(q)
                stOk && qOk
            }.take(80)

            if (filtered.isEmpty()) {
                feedContainer.addView(card(p).apply {
                    addView(TextView(this@MainActivity).apply {
                        text = if (cache.isEmpty()) "Belum ada cache lokal. Ketuk 'Tarik Data' saat Online." else "Tidak ada pesanan cocok dengan filter."
                        textSize = 11.5f
                        gravity = Gravity.CENTER
                        setTextColor(Color.parseColor(p.subText))
                        setPadding(dp(8), dp(14), dp(8), dp(14))
                    })
                })
                return
            }

            filtered.forEach { item ->
                val (stBg, stFg) = statusColors(item.status)
                feedContainer.addView(card(p).apply {
                    val topRow = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    topRow.addView(makeLogoView(item.platform, 22))
                    topRow.addView(TextView(this@MainActivity).apply {
                        text = item.toko.ifBlank { item.platform }
                        textSize = 11.5f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.parseColor(p.text))
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    val subKonf = item.hasil.trim()
                    val isFisikStatus = item.status in listOf("Batal", "Gagal", "Retur")
                    val showSub = isFisikStatus && subKonf in listOf("Belum Kembali", "Sudah Kembali", "-")
                    val badgeLabel = if (showSub) "${item.status} • $subKonf" else item.status
                    topRow.addView(TextView(this@MainActivity).apply {
                        text = badgeLabel
                        textSize = 9.5f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.parseColor(stFg))
                        background = bg(stBg, 20)
                        setPadding(dp(8), dp(2), dp(8), dp(2))
                    })
                    addView(topRow)

                    addView(TextView(this@MainActivity).apply {
                        text = item.orderId
                        textSize = 12f
                        setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                        setTextColor(Color.parseColor(p.text))
                        setPadding(0, dp(5), 0, dp(2))
                    })
                    val detail = listOf(item.resi, item.variasi).filter { it.isNotBlank() }.joinToString(" • ")
                    if (detail.isNotBlank()) {
                        addView(TextView(this@MainActivity).apply {
                            text = detail
                            textSize = 10f
                            setTextColor(Color.parseColor(p.subText))
                        })
                    }
                })
            }
        }

        val searchIn = EditText(this).apply {
            hint = if (statusFilter == "Semua") "Cari di cache (${storeScoped.size})..." else "Cari $statusFilter di cache..."
            setText(searchQuery)
            setTextColor(Color.parseColor(p.text))
            setHintTextColor(Color.parseColor(p.subText))
            textSize = 11.5f
            background = bg(p.surface, 10, p.border)
            setPadding(dp(11), dp(9), dp(11), dp(9))
            setSingleLine(true)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    searchQuery = s?.toString().orEmpty()
                    renderOrderFeed()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        col.addView(searchIn)
        col.addView(feedContainer)
        renderOrderFeed()
    }

    private fun buildAntrean(col: LinearLayout, p: Palette) {
        val queue = Prefs.getPendingQueue(this)
        val skipped = Prefs.getSkippedDupes(this)

        col.addView(card(p).apply {
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val left = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            left.addView(TextView(this@MainActivity).apply {
                text = "Antrean Lokal (${queue.size})"
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(p.text))
            })
            left.addView(TextView(this@MainActivity).apply {
                text = "$skipped ID dilewati otomatis karena status sama."
                textSize = 10f
                setTextColor(Color.parseColor(p.subText))
            })
            row.addView(left)
            row.addView(TextView(this@MainActivity).apply {
                text = "Sync"
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                background = bg(p.accent, 9)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                setOnClickListener { triggerSyncNow() }
            })
            addView(row)
        })

        if (queue.isEmpty()) {
            col.addView(card(p).apply {
                addView(TextView(this@MainActivity).apply {
                    text = "Semua perubahan sudah tersinkron ke Google Sheets."
                    textSize = 11.5f
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor(p.subText))
                    setPadding(dp(8), dp(20), dp(8), dp(20))
                })
            })
        } else {
            queue.forEach { q ->
                val (stBg, stFg) = statusColors(q.status)
                col.addView(card(p, strokeOverride = "#F59E0B").apply {
                    val topRow = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    topRow.addView(makeLogoView(q.platform, 22))
                    topRow.addView(TextView(this@MainActivity).apply {
                        text = q.toko.ifBlank { q.platform }
                        textSize = 11.5f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.parseColor(p.text))
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    topRow.addView(TextView(this@MainActivity).apply {
                        text = "→ ${q.status}"
                        textSize = 9.5f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.parseColor(stFg))
                        background = bg(stBg, 20)
                        setPadding(dp(8), dp(2), dp(8), dp(2))
                    })
                    addView(topRow)
                    addView(TextView(this@MainActivity).apply {
                        text = q.orderId
                        textSize = 12f
                        setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                        setTextColor(Color.parseColor(p.text))
                        setPadding(0, dp(4), 0, dp(2))
                    })
                    addView(TextView(this@MainActivity).apply {
                        text = "Tersimpan lokal ${formatTime(q.waktu)} • Menunggu sinyal"
                        textSize = 10f
                        setTextColor(Color.parseColor("#B45309"))
                    })
                })
            }
        }
    }

    private fun buildPengaturan(col: LinearLayout, p: Palette) {
        val isDark = Prefs.isDarkTheme(this)
        val pillMode = Prefs.getPillMode(this)

        col.addView(card(p).apply {
            addView(TextView(this@MainActivity).apply {
                text = "Tema Tampilan"
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(p.text))
                setPadding(0, 0, 0, dp(6))
            })
            val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            listOf(false to "☀  Mode Terang", true to "☾  Mode Gelap").forEach { (darkOpt, label) ->
                val act = isDark == darkOpt
                row.addView(TextView(this@MainActivity).apply {
                    text = label
                    textSize = 11.5f
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor(if (act) p.accent else p.subText))
                    background = bg(if (act) p.accentSoft else p.surfaceAlt, 10, if (act) p.accent else p.border, if (act) 2 else 1)
                    setPadding(dp(8), dp(10), dp(8), dp(10))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = if (!darkOpt) dp(6) else 0
                    }
                    setOnClickListener {
                        Prefs.setDarkTheme(this@MainActivity, darkOpt)
                        OrderCollector.notifyStyleChanged()
                        rebuildScreen()
                    }
                })
            }
            addView(row)
        })

        col.addView(card(p).apply {
            addView(TextView(this@MainActivity).apply {
                text = "Mode Tampil Kapsul"
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(p.text))
                setPadding(0, 0, 0, dp(6))
            })
            val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            listOf("seller" to "Khusus Seller Center", "all" to "Semua Aplikasi").forEachIndexed { idx, (mode, label) ->
                val act = pillMode == mode
                row.addView(TextView(this@MainActivity).apply {
                    text = label
                    textSize = 10.5f
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor(if (act) p.accent else p.subText))
                    background = bg(if (act) p.accentSoft else p.surfaceAlt, 10, if (act) p.accent else p.border, if (act) 2 else 1)
                    setPadding(dp(6), dp(10), dp(6), dp(10))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = if (idx == 0) dp(6) else 0
                    }
                    setOnClickListener {
                        Prefs.setPillMode(this@MainActivity, mode)
                        OrderCollector.notifyChanged()
                        rebuildScreen()
                    }
                })
            }
            addView(row)
        })

        col.addView(card(p).apply {
            addView(TextView(this@MainActivity).apply {
                text = "Transparansi Floating"
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(p.text))
                setPadding(0, 0, 0, dp(6))
            })
            val curAlpha = Prefs.getOverlayAlpha(this@MainActivity)
            val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            listOf(0.50f to "50%", 0.70f to "70%", 0.85f to "85%", 1.0f to "100%").forEachIndexed { idx, (valAlpha, label) ->
                val act = Math.abs(valAlpha - curAlpha) < 0.05f
                row.addView(TextView(this@MainActivity).apply {
                    text = label
                    textSize = 11f
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor(if (act) "#FFFFFF" else p.text))
                    background = bg(if (act) p.accent else p.surfaceAlt, 10, if (act) p.accent else p.border)
                    setPadding(dp(6), dp(9), dp(6), dp(9))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = if (idx < 3) dp(6) else 0
                    }
                    setOnClickListener {
                        Prefs.setOverlayAlpha(this@MainActivity, valAlpha)
                        OrderCollector.notifyStyleChanged()
                        rebuildScreen()
                    }
                })
            }
            addView(row)
        })

        col.addView(card(p).apply {
            addView(TextView(this@MainActivity).apply {
                text = "Izin Android (Semua Merk HP)"
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(p.text))
                setPadding(0, 0, 0, dp(6))
            })

            fun permRow(title: String, ok: Boolean, onTap: () -> Unit) {
                val r = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(6), 0, dp(6))
                }
                r.addView(TextView(this@MainActivity).apply {
                    text = title
                    textSize = 11.5f
                    setTextColor(Color.parseColor(p.text))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                r.addView(TextView(this@MainActivity).apply {
                    text = if (ok) "Aktif" else "Atur"
                    textSize = 10.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.parseColor(if (ok) "#15803D" else "#FFFFFF"))
                    background = bg(if (ok) "#DCFCE7" else p.accent, 16)
                    setPadding(dp(11), dp(5), dp(11), dp(5))
                    setOnClickListener { onTap() }
                })
                addView(r)
            }

            permRow("Aksesibilitas (Shopee & Lazada)", isAccessibilityEnabled()) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            permRow("Tampil di Atas Aplikasi", Settings.canDrawOverlays(this@MainActivity)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
            permRow("Abaikan Optimasi Baterai", isBatteryOptimizedIgnored()) {
                runCatching {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }.onFailure {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            }
        })

        col.addView(card(p).apply {
            addView(TextView(this@MainActivity).apply {
                text = "URL Google Apps Script (/exec)"
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(p.text))
                setPadding(0, 0, 0, dp(6))
            })
            val urlIn = EditText(this@MainActivity).apply {
                setText(Prefs.getAppUrl(this@MainActivity))
                setTextColor(Color.parseColor(p.text))
                textSize = 11f
                background = bg(p.surfaceAlt, 8, p.border)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                setSingleLine(true)
            }
            addView(urlIn)
            addView(Button(this@MainActivity).apply {
                text = "Simpan URL"
                isAllCaps = false
                setTextColor(Color.WHITE)
                textSize = 11.5f
                background = bg(p.accent, 9)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(40)
                ).apply { topMargin = dp(8) }
                setOnClickListener {
                    Prefs.setAppUrl(this@MainActivity, urlIn.text.toString())
                    Toast.makeText(this@MainActivity, "URL tersimpan.", Toast.LENGTH_SHORT).show()
                }
            })
            addView(TextView(this@MainActivity).apply {
                text = "SRF Floating v2.0.9 • Bagian dari ekosistem SRF Connect & SRF V4. Khusus TikTok Shop memakai ML Kit OCR lokal di RAM (tanpa menyimpan gambar/video)."
                textSize = 10f
                setTextColor(Color.parseColor(p.subText))
                setPadding(0, dp(8), 0, 0)
            })
        })
    }

    private fun triggerSyncNow() {
        if (!OrderCollector.isOnline) {
            Toast.makeText(this, "Sedang Offline — antrean tersimpan aman di lokal.", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "Menarik semua data dari Sheet...", Toast.LENGTH_SHORT).show()
        val url = Prefs.getAppUrl(this)
        scope.launch {
            val queue = Prefs.getPendingQueue(this@MainActivity)
            if (queue.isNotEmpty()) {
                val groups = queue.groupBy { it.platform to it.status }
                val remaining = queue.toMutableList()
                for ((key, items) in groups) {
                    val (pf, st) = key
                    val ids = items.map { it.orderId }.distinct()
                    if (SheetApiClient.sendStatusUpdate(url, pf, "", st, ids) is SheetApiClient.Result.Ok) {
                        val s = ids.map { it.uppercase() }.toSet()
                        remaining.removeAll { it.platform == pf && it.status == st && it.orderId.uppercase() in s }
                    }
                }
                Prefs.savePendingQueue(this@MainActivity, remaining)
            }
            when (val cr = SheetApiClient.fetchFullCache(url)) {
                is SheetApiClient.CacheResult.Ok -> {
                    Prefs.saveCache(this@MainActivity, cr.items)
                        OrderCollector.invalidateCacheIndex()
                    Prefs.setLastSyncTs(this@MainActivity, System.currentTimeMillis())
                    Toast.makeText(this@MainActivity, "Sinkron penuh: ${cr.items.size} pesanan.", Toast.LENGTH_SHORT).show()
                }
                is SheetApiClient.CacheResult.Err -> {
                    Toast.makeText(this@MainActivity, cr.message, Toast.LENGTH_SHORT).show()
                }
            }
            rebuildScreen()
        }
    }
}
