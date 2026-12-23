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

    // Urutan normal: TIDAK BOLEH turun!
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
    @Volatile var lastMessage: String = "Ketuk ▶ untuk baca & auto-cocok"
    @Volatile var isSending: Boolean = false
    @Volatile var styleVersion: Int = 0
    @Volatile var onAutoFlushRequested: (() -> Unit)? = null

    fun init(ctx: Context) {
        appContext = ctx.applicationContext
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
            lastMessage = if (online) "Online • Siap Sync" else "Offline • Simpan lokal dulu"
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
        lastMessage = if (enabled) {
            "Mencatat $activePlatform • ${sessionCount()} ID"
        } else {
            "Dijeda • ${sessionCount()} ID tersimpan"
        }
        notifyChanged()
    }

    fun setPlatform(platform: String) {
        if (activePlatform != platform) {
            activePlatform = platform
            activeStatus = "BLOKIR"
            refreshSessionMatches()
            notifyChanged()
        }
    }

    fun setStatus(status: String) {
        if (activeStatus != status) {
            activeStatus = status
            refreshSessionMatches()
            notifyChanged()
        }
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

    /**
     * Evaluasi transisi status sesuai aturan bisnis SRF Floating v2.0.7:
     * Returns Pair(matchState, targetKonfirmasi)
     * - missing: tidak ada di cache lokal -> WAJIB DITOLAK (nol data baru)
     * - protected: sudah "Sudah Kembali" (terkunci permanen) atau Dicetak non-Batal
     * - blocked: melanggar urutan naik / asal tidak diizinkan untuk Batal/Gagal/Retur
     * - same: status sudah sama persis
     * - update: VALID dan boleh masuk antrean update!
     */
    private fun evaluateTransition(cached: UpdatedItem?, targetStatus: String): Pair<String, String> {
        if (cached == null) return "missing" to ""

        val oldSt = norm(cached.status)
        val oldKonf = norm(cached.hasil)
        val newSt = norm(targetStatus)

        if (newSt.isEmpty() || newSt == "blokir") return "blocked" to ""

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

        // 2. Aturan GAGAL KIRIM (hanya dari Transit, Dikirim, Terkirim)
        if (newSt == "gagal") {
            return when {
                oldSt == "gagal" -> "same" to ""
                oldSt in setOf("transit", "dikirim", "terkirim") -> "update" to "Belum Kembali"
                else -> "blocked" to ""
            }
        }

        // 3. Aturan RETUR (hanya dari Transit, Dikirim, Terkirim, Selesai)
        if (newSt == "retur") {
            return when {
                oldSt == "retur" -> "same" to ""
                oldSt in setOf("transit", "dikirim", "terkirim", "selesai") -> "update" to "Belum Kembali"
                else -> "blocked" to ""
            }
        }

        // 4. Urutan normal: hanya boleh NAIK (Transit/Dikirim/Terkirim/Selesai)
        // Dicetak dilindungi: hanya boleh diubah ke Batal -
        if (isOldDicetak) return "protected" to ""

        val newRank = RANK[newSt] ?: return "blocked" to ""
        if (newRank < 2) return "blocked" to "" // Aplikasi ini tidak mengubah ke Dicetak/Keluar

        val oldRank = RANK[oldSt]
        if (oldRank == null) {
            // Jika status lama sudah Batal / Gagal / Retur, tidak boleh kembali ke alur normal
            return "blocked" to ""
        }
        return when {
            newRank == oldRank -> "same" to ""
            newRank > oldRank -> "update" to ""
            else -> "blocked" to "" // Tidak boleh turun!
        }
    }

    private fun refreshSessionMatches() {
        val idx = getCacheIndex()
        val st = activeStatus
        synchronized(lock) {
            for (i in sessionEntries.indices) {
                val e = sessionEntries[i]
                val cached = idx[e.orderId.uppercase()]
                val (mState, tKonf) = evaluateTransition(cached, st)
                sessionEntries[i] = e.copy(
                    status = st,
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

    fun addIds(newIds: Collection<String>): Int {
        if (newIds.isEmpty()) return 0
        val pf = activePlatform
        val st = activeStatus
        val idx = getCacheIndex()
        var added = 0
        synchronized(lock) {
            for (raw in newIds) {
                val oid = raw.trim().uppercase()
                if (oid.isEmpty()) continue
                if (sessionIdSet.add(oid)) {
                    val cached = idx[oid]
                    val (mState, tKonf) = evaluateTransition(cached, st)
                    sessionEntries.add(
                        0,
                        SessionEntry(
                            orderId = oid,
                            platform = pf,
                            status = st,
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
            lastMessage = "+$added baca • $upd upd • $same sama • $rej tolak"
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
            val targetStatus = activeStatus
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
        lastMessage = "Antrean: +$added upd • $skipped sama • $rejected tolak"
        notifyChanged()
        return added to (skipped + rejected)
    }

    fun sessionSnapshot(): List<SessionEntry> = synchronized(lock) { sessionEntries.toList() }
    fun sessionCount(): Int = synchronized(lock) { sessionIdSet.size }

    fun queueCount(): Int {
        val ctx = appContext
        return if (ctx != null) Prefs.getPendingQueue(ctx).size else 0
    }

    fun snapshot(): List<String> = synchronized(lock) { sessionIdSet.toList() }
    fun count(): Int = sessionCount()

    fun clearSession() {
        synchronized(lock) {
            sessionIdSet.clear()
            sessionEntries.clear()
        }
        lastMessage = "Daftar sesi dibersihkan."
        notifyChanged()
    }

    fun clear() {
        clearSession()
        appContext?.let { Prefs.clearPendingQueue(it) }
    }
}
