package com.srf.statusupdater

import android.content.Context
import java.util.concurrent.CopyOnWriteArraySet

data class SessionEntry(
    val orderId: String,
    val platform: String,
    val status: String,
    val oldStatus: String = "",
    val oldKonfirmasi: String = "",
    val targetKonfirmasi: String = "",
    val toko: String = "",
    val sku: String = "",
    val variasi: String = "",
    val resi: String = "",
    val matchState: String = "missing", // "update" | "same" | "protected" | "blocked" | "missing"
    val waktu: Long = System.currentTimeMillis()
)

object OrderCollector {
    interface Listener {
        fun onChanged()
    }

    private val RANK = mapOf(
        "dicetak" to 0,
        "cetak" to 0,
        "keluar" to 1,
        "transit" to 2,
        "dikirim" to 3,
        "terkirim" to 4,
        "selesai" to 5
    )

    private val listeners = CopyOnWriteArraySet<Listener>()
    private val lock = Any()
    private val sessionIdSet = LinkedHashSet<String>()
    private val sessionEntries = ArrayList<SessionEntry>()
    @Volatile private var cacheIndex: Map<String, UpdatedItem>? = null

    @Volatile var appContext: Context? = null
    @Volatile var isRecording: Boolean = false
    @Volatile var isOnline: Boolean = true
        private set
    @Volatile var isInSellerCenter: Boolean = false
        private set
    @Volatile var activePlatform: String = "Shopee"
    @Volatile var activeStatus: String = "Transit"
    @Volatile var isAutoStatus: Boolean = true
    @Volatile var lastMessage: String = "Ketuk ▶ untuk mulai baca ID"
    @Volatile var isSending: Boolean = false
    @Volatile var styleVersion: Int = 0
    @Volatile var onAutoFlushRequested: (() -> Unit)? = null

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        appContext = app
        isAutoStatus = Prefs.isAutoStatus(app)
        activeStatus = Prefs.getSelectedStatus(app).ifBlank { "Transit" }
        activePlatform = Prefs.getSelectedPlatform(app).ifBlank { "Shopee" }
    }

    fun invalidateCacheIndex() {
        cacheIndex = null
        refreshSessionMatches()
    }

    private fun getCacheIndex(): Map<String, UpdatedItem> {
        cacheIndex?.let { return it }
        val ctx = appContext ?: return emptyMap()
        val built = Prefs.getCache(ctx).associateBy { it.orderId.trim().uppercase() }
        cacheIndex = built
        return built
    }

    fun addListener(l: Listener) { listeners.add(l) }
    fun removeListener(l: Listener) { listeners.remove(l) }

    fun notifyChanged() {
        listeners.forEach { runCatching { it.onChanged() } }
    }

    fun notifyStyleChanged() {
        styleVersion++
        notifyChanged()
    }

    fun setOnline(online: Boolean) {
        val changed = isOnline != online
        isOnline = online
        if (changed) {
            lastMessage = if (online) "Online • Siap kirim" else "Offline • Simpan antrean lokal"
            notifyChanged()
            if (online) onAutoFlushRequested?.invoke()
        }
    }

    fun setInSellerCenter(inSeller: Boolean) {
        if (isInSellerCenter != inSeller) {
            isInSellerCenter = inSeller
            notifyChanged()
        }
    }

    fun setRecordingState(enabled: Boolean) {
        isRecording = enabled
        val modeTxt = if (isAutoStatus) "Auto" else "Manual"
        lastMessage = if (enabled) {
            "Membaca $activePlatform ($modeTxt: $activeStatus) • ${sessionCount()} ID"
        } else {
            "Dijeda • ${sessionCount()} ID"
        }
        notifyChanged()
    }

    fun setPlatform(platform: String) {
        if (activePlatform != platform) {
            activePlatform = platform
            appContext?.let { Prefs.setSelectedPlatform(it, platform) }
            // Jangan reset status ke BLOKIR saat ganti platform!
            if (isAutoStatus) {
                activeStatus = "Auto"
            }
            notifyChanged()
        }
    }

    fun setAutoMode(auto: Boolean) {
        if (isAutoStatus != auto) {
            isAutoStatus = auto
            appContext?.let { Prefs.setAutoStatus(it, auto) }
            if (auto) {
                activeStatus = "Auto"
                lastMessage = "Mode AUTO aktif • ikuti tab layar"
            } else {
                val fallback = if (activeStatus == "BLOKIR" || activeStatus == "Auto") {
                    appContext?.let { Prefs.getSelectedStatus(it) }?.ifBlank { "Transit" } ?: "Transit"
                } else {
                    activeStatus
                }
                activeStatus = fallback
                lastMessage = "Mode MANUAL: $activeStatus"
            }
            notifyChanged()
        }
    }

    fun setStatus(status: String) {
        if (activeStatus != status) {
            activeStatus = status
            notifyChanged()
        }
    }

    /** Dipakai saat user tap chip status secara manual di floating bar. */
    fun selectManualStatus(status: String) {
        isAutoStatus = false
        activeStatus = status
        appContext?.let {
            Prefs.setAutoStatus(it, false)
            Prefs.setSelectedStatus(it, status)
        }
        // Perbarui status item sesi saat user sengaja mengganti target manual
        val idx = getCacheIndex()
        synchronized(lock) {
            for (i in sessionEntries.indices) {
                val e = sessionEntries[i]
                val cached = idx[e.orderId.uppercase()]
                val (mState, tKonf) = evaluateTransition(cached, status)
                sessionEntries[i] = e.copy(
                    status = status,
                    oldStatus = cached?.status.orEmpty(),
                    oldKonfirmasi = cached?.hasil.orEmpty(),
                    targetKonfirmasi = tKonf,
                    matchState = mState
                )
            }
        }
        lastMessage = "Manual dikunci: $status"
        notifyChanged()
    }

    fun setMessage(msg: String) {
        lastMessage = msg
        notifyChanged()
    }

    fun setSendingState(sending: Boolean) {
        isSending = sending
        notifyChanged()
    }

    private fun norm(s: String): String = s.trim().lowercase()

    private fun evaluateTransition(cached: UpdatedItem?, targetStatus: String): Pair<String, String> {
        if (cached == null) return "missing" to ""

        val oldSt = norm(cached.status)
        val oldKonf = norm(cached.hasil)
        val newSt = norm(targetStatus)

        if (newSt.isEmpty() || newSt == "blokir" || newSt == "auto") return "blocked" to ""

        // Kunci permanen jika fisik sudah kembali ke gudang
        if (oldKonf.contains("sudah kembali")) return "protected" to ""

        val isOldDicetak = oldSt.contains("cetak") || oldSt.contains("print")
        val isOldKeluar = oldSt.contains("keluar")

        // 1. Aturan BATAL
        if (newSt == "batal") {
            return when {
                oldSt == "batal" -> "same" to ""
                isOldDicetak -> "update" to "-"
                isOldKeluar -> "update" to "Belum Kembali"
                else -> "blocked" to ""
            }
        }

        // 2. Aturan GAGAL KIRIM
        if (newSt == "gagal") {
            return when {
                oldSt == "gagal" -> "same" to ""
                oldSt in setOf("transit", "dikirim", "terkirim") -> "update" to "Belum Kembali"
                else -> "blocked" to ""
            }
        }

        // 3. Aturan RETUR
        if (newSt == "retur") {
            return when {
                oldSt == "retur" -> "same" to ""
                oldSt in setOf("transit", "dikirim", "terkirim", "selesai") -> "update" to "Belum Kembali"
                else -> "blocked" to ""
            }
        }

        // 4. Urutan normal: hanya boleh NAIK
        if (isOldDicetak) return "protected" to ""

        val newRank = RANK[newSt] ?: return "blocked" to ""
        if (newRank < 2) return "blocked" to ""

        val oldRank = RANK[oldSt] ?: return "blocked" to ""
        return when {
            newRank == oldRank -> "same" to ""
            newRank > oldRank -> "update" to ""
            else -> "blocked" to ""
        }
    }

    /** Re-evaluasi kecocokan terhadap cache terbaru tanpa menimpa status per-ID. */
    private fun refreshSessionMatches() {
        val idx = getCacheIndex()
        synchronized(lock) {
            for (i in sessionEntries.indices) {
                val e = sessionEntries[i]
                val cached = idx[e.orderId.uppercase()]
                val (mState, tKonf) = evaluateTransition(cached, e.status)
                sessionEntries[i] = e.copy(
                    oldStatus = cached?.status.orEmpty(),
                    oldKonfirmasi = cached?.hasil.orEmpty(),
                    targetKonfirmasi = tKonf,
                    toko = cached?.toko.orEmpty().ifBlank { e.toko },
                    sku = cached?.sku.orEmpty().ifBlank { e.sku },
                    variasi = cached?.variasi.orEmpty().ifBlank { e.variasi },
                    resi = cached?.resi.orEmpty().ifBlank { e.resi },
                    matchState = mState
                )
            }
        }
    }

    fun addIds(newIds: Collection<String>, statusOverride: String = activeStatus): Int {
        if (newIds.isEmpty()) return 0
        if (statusOverride.isBlank() || statusOverride == "BLOKIR" || statusOverride == "Auto") return 0
        val pf = activePlatform
        val idx = getCacheIndex()
        var added = 0
        synchronized(lock) {
            for (raw in newIds) {
                val oid = raw.trim().uppercase()
                if (oid.isEmpty()) continue
                if (sessionIdSet.add(oid)) {
                    val cached = idx[oid]
                    val (mState, tKonf) = evaluateTransition(cached, statusOverride)
                    sessionEntries.add(
                        0,
                        SessionEntry(
                            orderId = oid,
                            platform = pf,
                            status = statusOverride,
                            oldStatus = cached?.status.orEmpty(),
                            oldKonfirmasi = cached?.hasil.orEmpty(),
                            targetKonfirmasi = tKonf,
                            toko = cached?.toko.orEmpty(),
                            sku = cached?.sku.orEmpty(),
                            variasi = cached?.variasi.orEmpty(),
                            resi = cached?.resi.orEmpty(),
                            matchState = mState,
                            waktu = System.currentTimeMillis()
                        )
                    )
                    added++
                }
            }
        }
        if (added > 0) {
            val snap = sessionSnapshot()
            val upd = snap.count { it.matchState == "update" }
            val same = snap.count { it.matchState == "same" }
            val rej = snap.count { it.matchState != "update" && it.matchState != "same" }
            lastMessage = "+$added ID ($statusOverride) • $upd upd • $same sama • $rej tolak"
            notifyChanged()
        }
        return added
    }

    fun commitSessionToLocal(): Pair<Int, Int> {
        val ctx = appContext ?: return 0 to 0
        refreshSessionMatches()
        val items = sessionSnapshot()
        if (items.isEmpty()) {
            lastMessage = "Belum ada ID di sesi."
            notifyChanged()
            return 0 to 0
        }

        val currentQueue = Prefs.getPendingQueue(ctx).toMutableList()
        val queueKeys = currentQueue.map { "${it.orderId.uppercase()}|${it.status}" }.toMutableSet()

        var added = 0
        var skipped = 0
        var rejected = 0
        val now = System.currentTimeMillis()

        for (entry in items) {
            if (entry.matchState != "update") {
                if (entry.matchState == "same") skipped++ else rejected++
                continue
            }
            val oid = entry.orderId.uppercase()
            val targetStatus = entry.status
            val qKey = "$oid|$targetStatus"
            if (qKey in queueKeys) {
                skipped++
                continue
            }
            queueKeys.add(qKey)
            currentQueue.add(
                0,
                PendingUpdate(
                    orderId = oid,
                    platform = entry.platform,
                    status = targetStatus,
                    oldStatus = entry.oldStatus,
                    toko = entry.toko,
                    resi = entry.resi,
                    variasi = entry.variasi,
                    waktu = now
                )
            )
            added++
        }

        Prefs.savePendingQueue(ctx, currentQueue)
        if (skipped + rejected > 0) {
            Prefs.setSkippedDupes(ctx, Prefs.getSkippedDupes(ctx) + skipped + rejected)
        }
        lastMessage = "Disimpan: +$added antrean • $skipped sama • $rejected tolak"
        notifyChanged()
        return added to (skipped + rejected)
    }

    fun sessionSnapshot(): List<SessionEntry> = synchronized(lock) { sessionEntries.toList() }
    fun sessionCount(): Int = synchronized(lock) { sessionIdSet.size }

    fun queueCount(): Int {
        val ctx = appContext
        return if (ctx != null) Prefs.getPendingQueue(ctx).size else 0
    }

    fun clearSession() {
        synchronized(lock) {
            sessionIdSet.clear()
            sessionEntries.clear()
        }
        lastMessage = "Sesi dibersihkan."
        notifyChanged()
    }

    fun clear() {
        clearSession()
        appContext?.let { Prefs.clearPendingQueue(it) }
    }
}
