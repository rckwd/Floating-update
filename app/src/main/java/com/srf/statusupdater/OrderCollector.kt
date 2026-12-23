package com.srf.statusupdater

import android.content.Context
import java.util.concurrent.CopyOnWriteArraySet

data class SessionEntry(
    val orderId: String,
    val platform: String,
    val status: String,
    val oldStatus: String = "",
    val toko: String = "",
    val sku: String = "",
    val variasi: String = "",
    val resi: String = "",
    val matchState: String = "new", // "update" | "same" | "new"
    val waktu: Long = System.currentTimeMillis()
)

object OrderCollector {
    interface Listener {
        fun onChanged()
    }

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

    private fun computeMatch(cached: UpdatedItem?, targetStatus: String): String {
        if (cached == null) return "new"
        return if (cached.status.equals(targetStatus, ignoreCase = true)) "same" else "update"
    }

    private fun refreshSessionMatches() {
        val idx = getCacheIndex()
        val st = activeStatus
        synchronized(lock) {
            for (i in sessionEntries.indices) {
                val e = sessionEntries[i]
                val cached = idx[e.orderId.uppercase()]
                sessionEntries[i] = e.copy(
                    status = st,
                    oldStatus = cached?.status.orEmpty(),
                    toko = cached?.toko.orEmpty().ifBlank { e.toko },
                    sku = cached?.sku.orEmpty().ifBlank { e.sku },
                    variasi = cached?.variasi.orEmpty().ifBlank { e.variasi },
                    resi = cached?.resi.orEmpty().ifBlank { e.resi },
                    matchState = computeMatch(cached, st)
                )
            }
        }
    }

    /**
     * Tangkap ID ke sesi Floating & langsung auto-cocokkan ke cache lokal (RAM) detik itu juga!
     * Anti-duplikat sesi: kalau user scroll balik ke atas, ID yang sudah pernah dibaca TIDAK dicatat ulang.
     */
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
                    sessionEntries.add(
                        0,
                        SessionEntry(
                            orderId = oid,
                            platform = pf,
                            status = st,
                            oldStatus = cached?.status.orEmpty(),
                            toko = cached?.toko.orEmpty(),
                            sku = cached?.sku.orEmpty(),
                            variasi = cached?.variasi.orEmpty(),
                            resi = cached?.resi.orEmpty(),
                            matchState = computeMatch(cached, st),
                            waktu = System.currentTimeMillis()
                        )
                    )
                    added++
                }
            }
        }
        if (added > 0) {
            val upd = sessionSnapshot().count { it.matchState != "same" }
            val same = sessionSnapshot().count { it.matchState == "same" }
            lastMessage = "+$added baru • $upd update • $same sama"
            notifyChanged()
        }
        return added
    }

    /**
     * Masukkan hanya ID yang berubah/baru ke antrean lokal (manual tombol Cocokkan).
     */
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
        val now = System.currentTimeMillis()

        for (entry in items) {
            val oid = entry.orderId.uppercase()
            val targetStatus = activeStatus
            if (entry.matchState == "same") {
                skipped++
                continue
            }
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
        if (skipped > 0) {
            Prefs.setSkippedDupes(ctx, Prefs.getSkippedDupes(ctx) + skipped)
        }
        lastMessage = "Masuk antrean: +$added update • $skipped sama"
        notifyChanged()
        return added to skipped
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
