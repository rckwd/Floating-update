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
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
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
    private var activeTab = "update" // update | setelan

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

    private fun makeLogoView(platform: String, sizeDp: Int = 20): ImageView =
        ImageView(this).apply {
            setImageResource(platformLogoRes(platform))
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply {
                marginEnd = dp(8)
            }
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
        hdr.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher_fg)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(10) }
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
            text = "v2.2.0-r2 • Auto / Manual Updater"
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

        if (activeTab == "update") buildUpdateTab(body, p) else buildSetelanTab(body, p)
        scroll.addView(body)
        root.addView(scroll)

        root.addView(View(this).apply {
            setBackgroundColor(Color.parseColor(p.border))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
        })

        // Bottom Nav (2 tab simpel)
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor(p.surface))
            setPadding(dp(10), dp(7), dp(10), dp(9))
        }
        val qCnt = Prefs.getPendingQueue(this).size
        listOf(
            "update" to if (qCnt > 0) "Update ($qCnt)" else "Update",
            "setelan" to "Setelan"
        ).forEach { (key, label) ->
            val act = activeTab == key
            nav.addView(TextView(this).apply {
                text = label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(if (act) p.accent else p.subText))
                background = if (act) bg(p.accentSoft, 10) else null
                setPadding(dp(8), dp(10), dp(8), dp(10))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(4); marginEnd = dp(4)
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

    private fun buildUpdateTab(col: LinearLayout, p: Palette) {
        val url = Prefs.getAppUrl(this)
        val hasUrl = url.contains("/exec")
        val accOk = isAccessibilityEnabled()
        val ovOk = Settings.canDrawOverlays(this)

        // Banner pengingat jika URL atau izin belum lengkap
        if (!hasUrl || !accOk || !ovOk) {
            val missing = buildList {
                if (!hasUrl) add("URL /exec")
                if (!accOk) add("Aksesibilitas")
                if (!ovOk) add("Overlay")
            }.joinToString(", ")
            col.addView(card(p, strokeOverride = "#F59E0B").apply {
                val r = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val l = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                l.addView(TextView(this@MainActivity).apply {
                    text = "Belum siap: $missing"
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.parseColor("#B45309"))
                })
                l.addView(TextView(this@MainActivity).apply {
                    text = "Lengkapi di tab Setelan sebelum mulai."
                    textSize = 10.5f
                    setTextColor(Color.parseColor(p.subText))
                })
                r.addView(l)
                r.addView(TextView(this@MainActivity).apply {
                    text = "Buka"
                    textSize = 11f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    background = bg("#D97706", 9)
                    setPadding(dp(12), dp(7), dp(12), dp(7))
                    setOnClickListener {
                        activeTab = "setelan"
                        rebuildScreen()
                    }
                })
                addView(r)
            })
        }

        // Card Status Cache & Tarik Data
        val cache = Prefs.getCache(this)
        val queue = Prefs.getPendingQueue(this)
        val lastTs = Prefs.getLastSyncTs(this)

        col.addView(card(p).apply {
            val r = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val l = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            l.addView(TextView(this@MainActivity).apply {
                text = "Cache Lokal: ${cache.size} pesanan"
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(p.text))
            })
            l.addView(TextView(this@MainActivity).apply {
                text = "Sync terakhir: ${formatTime(lastTs)} • ${if (OrderCollector.isAutoStatus) "Mode AUTO" else "Manual: ${OrderCollector.activeStatus}"}"
                textSize = 10.5f
                setTextColor(Color.parseColor(p.subText))
                setPadding(0, dp(2), 0, 0)
            })
            r.addView(l)
            r.addView(TextView(this@MainActivity).apply {
                text = if (queue.isNotEmpty()) "Kirim (${queue.size})" else "Tarik Cache"
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                background = bg(if (queue.isNotEmpty()) "#1D4ED8" else p.accent, 9)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                setOnClickListener { triggerSyncNow() }
            })
            addView(r)
        })

        // Antrean Lokal (jika ada)
        if (queue.isNotEmpty()) {
            col.addView(TextView(this).apply {
                text = "Menunggu Kirim (${queue.size})"
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#B45309"))
                setPadding(dp(2), dp(2), 0, dp(6))
            })
            queue.take(50).forEach { q ->
                val (stBg, stFg) = statusColors(q.status)
                col.addView(card(p, strokeOverride = "#F59E0B").apply {
                    val top = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    top.addView(makeLogoView(q.platform, 18))
                    top.addView(TextView(this@MainActivity).apply {
                        text = q.orderId
                        textSize = 11.5f
                        setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                        setTextColor(Color.parseColor(p.text))
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    top.addView(TextView(this@MainActivity).apply {
                        val tr = if (q.oldStatus.isNotBlank()) "${q.oldStatus} → ${q.status}" else "→ ${q.status}"
                        text = tr
                        textSize = 9.5f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.parseColor(stFg))
                        background = bg(stBg, 16)
                        setPadding(dp(8), dp(2), dp(8), dp(2))
                    })
                    addView(top)
                })
            }
        }

        // Riwayat Update Terakhir
        val recent = Prefs.getRecentUpdates(this)
        val hdrRec = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(4), dp(2), dp(6))
        }
        hdrRec.addView(TextView(this).apply {
            text = "Riwayat Terkirim (${recent.size})"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(p.text))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (recent.isNotEmpty()) {
            hdrRec.addView(TextView(this).apply {
                text = "Bersihkan"
                textSize = 10f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#B45309"))
                background = bg(if (Prefs.isDarkTheme(this@MainActivity)) "#29200A" else "#FFFBEB", 8, "#FDE68A")
                setPadding(dp(8), dp(3), dp(8), dp(3))
                setOnClickListener {
                    Prefs.clearRecentUpdates(this@MainActivity)
                    rebuildScreen()
                }
            })
        }
        col.addView(hdrRec)

        if (recent.isEmpty()) {
            col.addView(card(p).apply {
                addView(TextView(this@MainActivity).apply {
                    text = "Belum ada update terkirim.\nBuka Shopee / TikTok / Lazada Seller Center, ketuk pill SRF Floating → pilih AUTO atau status Manual → ▶."
                    textSize = 11.5f
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor(p.subText))
                    setPadding(dp(8), dp(18), dp(8), dp(18))
                })
            })
        } else {
            recent.take(60).forEach { r ->
                val (stBg, stFg) = statusColors(r.newStatus)
                col.addView(card(p, strokeOverride = "#10B981").apply {
                    val top = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    top.addView(makeLogoView(r.platform, 18))
                    top.addView(TextView(this@MainActivity).apply {
                        text = r.orderId
                        textSize = 11.5f
                        setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                        setTextColor(Color.parseColor(p.text))
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    top.addView(TextView(this@MainActivity).apply {
                        val tr = if (r.oldStatus.isNotBlank() && !r.oldStatus.equals(r.newStatus, ignoreCase = true)) {
                            "${r.oldStatus} → ${r.newStatus}"
                        } else "→ ${r.newStatus}"
                        text = tr
                        textSize = 9.5f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(Color.parseColor(stFg))
                        background = bg(stBg, 16)
                        setPadding(dp(8), dp(2), dp(8), dp(2))
                    })
                    addView(top)
                    val meta = listOf("Terkirim ${formatTime(r.waktu)}", r.toko, r.variasi)
                        .filter { it.isNotBlank() }
                        .joinToString(" • ")
                    addView(TextView(this@MainActivity).apply {
                        text = meta
                        textSize = 10f
                        setTextColor(Color.parseColor("#047857"))
                        setPadding(0, dp(3), 0, 0)
                    })
                })
            }
        }
    }

    private fun buildSetelanTab(col: LinearLayout, p: Palette) {
        val isDark = Prefs.isDarkTheme(this)
        val pillMode = Prefs.getPillMode(this)

        // 1. URL Apps Script (/exec) — default kosong!
        col.addView(card(p).apply {
            addView(TextView(this@MainActivity).apply {
                text = "URL Google Apps Script (/exec)"
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(p.text))
                setPadding(0, 0, 0, dp(6))
            })
            val urlIn = EditText(this@MainActivity).apply {
                hint = "https://script.google.com/macros/s/.../exec"
                setText(Prefs.getAppUrl(this@MainActivity))
                setTextColor(Color.parseColor(p.text))
                setHintTextColor(Color.parseColor(p.subText))
                textSize = 11f
                background = bg(p.surfaceAlt, 8, p.border)
                setPadding(dp(10), dp(9), dp(10), dp(9))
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
                    rebuildScreen()
                }
            })
        })

        // 2. Izin Android
        col.addView(card(p).apply {
            addView(TextView(this@MainActivity).apply {
                text = "Izin Wajib Android"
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

            permRow("Aksesibilitas (Baca Seller Center)", isAccessibilityEnabled()) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            permRow("Tampil di Atas Aplikasi (Floating Pill)", Settings.canDrawOverlays(this@MainActivity)) {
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

        // 3. Tampilan Floating Pill
        col.addView(card(p).apply {
            addView(TextView(this@MainActivity).apply {
                text = "Tampilan & Pill"
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(p.text))
                setPadding(0, 0, 0, dp(6))
            })

            val themeRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }
            listOf(false to "☀ Terang", true to "☾ Gelap").forEach { (darkOpt, label) ->
                val act = isDark == darkOpt
                themeRow.addView(TextView(this@MainActivity).apply {
                    text = label
                    textSize = 11f
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor(if (act) p.accent else p.subText))
                    background = bg(if (act) p.accentSoft else p.surfaceAlt, 9, if (act) p.accent else p.border, if (act) 2 else 1)
                    setPadding(dp(8), dp(9), dp(8), dp(9))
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
            addView(themeRow)

            val modeRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }
            listOf("seller" to "Khusus Seller Center", "all" to "Semua Aplikasi").forEachIndexed { idx, (mode, label) ->
                val act = pillMode == mode
                modeRow.addView(TextView(this@MainActivity).apply {
                    text = label
                    textSize = 10.5f
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor(if (act) p.accent else p.subText))
                    background = bg(if (act) p.accentSoft else p.surfaceAlt, 9, if (act) p.accent else p.border, if (act) 2 else 1)
                    setPadding(dp(6), dp(9), dp(6), dp(9))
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
            addView(modeRow)

            val curAlpha = Prefs.getOverlayAlpha(this@MainActivity)
            val alphaRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            listOf(0.50f to "50%", 0.70f to "70%", 0.85f to "85%", 1.0f to "100%").forEachIndexed { idx, (valAlpha, label) ->
                val act = Math.abs(valAlpha - curAlpha) < 0.05f
                alphaRow.addView(TextView(this@MainActivity).apply {
                    text = label
                    textSize = 10.5f
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor(if (act) "#FFFFFF" else p.text))
                    background = bg(if (act) p.accent else p.surfaceAlt, 9, if (act) p.accent else p.border)
                    setPadding(dp(6), dp(8), dp(6), dp(8))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = if (idx < 3) dp(5) else 0
                    }
                    setOnClickListener {
                        Prefs.setOverlayAlpha(this@MainActivity, valAlpha)
                        OrderCollector.notifyStyleChanged()
                        rebuildScreen()
                    }
                })
            }
            addView(alphaRow)
        })

        col.addView(TextView(this).apply {
            text = "SRF Floating v2.2.0-r2 • URL /exec default kosong. OCR TikTok berjalan lokal di RAM hanya jika teks Accessibility belum memadai."
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(p.subText))
            setPadding(dp(8), dp(4), dp(8), dp(12))
        })
    }

    private fun triggerSyncNow() {
        val url = Prefs.getAppUrl(this)
        if (!url.contains("/exec")) {
            Toast.makeText(this, "Isi URL /exec di tab Setelan dulu.", Toast.LENGTH_SHORT).show()
            activeTab = "setelan"
            rebuildScreen()
            return
        }
        if (!OrderCollector.isOnline) {
            Toast.makeText(this, "Sedang Offline — antrean tersimpan lokal.", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "Sinkronisasi ke Google Sheet...", Toast.LENGTH_SHORT).show()
        scope.launch {
            val queue = Prefs.getPendingQueue(this@MainActivity)
            var totalSent = 0
            if (queue.isNotEmpty()) {
                val groups = queue.groupBy { it.platform to it.status }
                val remaining = queue.toMutableList()
                for ((key, items) in groups) {
                    val (pf, st) = key
                    val ids = items.map { it.orderId }.distinct()
                    if (SheetApiClient.sendStatusUpdate(url, pf, "", st, ids) is SheetApiClient.Result.Ok) {
                        val s = ids.map { it.uppercase() }.toSet()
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
                        Prefs.recordRecentUpdates(this@MainActivity, syncedLogs)
                        remaining.removeAll { it.platform == pf && it.status == st && it.orderId.uppercase() in s }
                        totalSent += ids.size
                    }
                }
                Prefs.savePendingQueue(this@MainActivity, remaining)
            }
            when (val cr = SheetApiClient.fetchFullCache(url)) {
                is SheetApiClient.CacheResult.Ok -> {
                    Prefs.saveCache(this@MainActivity, cr.items)
                    OrderCollector.invalidateCacheIndex()
                    Prefs.setLastSyncTs(this@MainActivity, System.currentTimeMillis())
                    val msg = if (totalSent > 0) "Terkirim $totalSent ID • Cache: ${cr.items.size}" else "Cache siap: ${cr.items.size} pesanan"
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                }
                is SheetApiClient.CacheResult.Err -> {
                    Toast.makeText(this@MainActivity, cr.message, Toast.LENGTH_SHORT).show()
                }
            }
            rebuildScreen()
        }
    }
}
