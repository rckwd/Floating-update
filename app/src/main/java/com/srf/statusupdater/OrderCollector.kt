package com.srf.statusupdater

import android.content.Context
import java.util.concurrent.CopyOnWriteArraySet

object OrderCollector {
    interface Listener {
        fun onChanged()
    }

    private val listeners = CopyOnWriteArraySet<Listener>()
    private val lock = Any()
    private val ids = LinkedHashSet<String>()

    @Volatile var appContext: Context? = null
    @Volatile var isRecording: Boolean = false
    @Volatile var isOnline: Boolean = true
        private set
    @Volatile var isInSellerCenter: Boolean = false
        private set
    @Volatile var activePlatform: String = "Shopee"
    @Volatile var activeStatus: String = "Transit"
    @Volatile var lastMessage: String = "Auto-aktif khusus Seller Center"
    @Volatile var isSending: Boolean = false
    @Volatile var styleVersion: Int = 0
    @Volatile var onAutoFlushRequested: (() -> Unit)? = null

    fun init(ctx: Context) {
        appContext = ctx.applicationContext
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
            lastMessage = if (online) "Online • Menyingkronkan..." else "Offline • Simpan lokal dulu"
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
        lastMessage = if (enabled) "Scan aktif ($activePlatform • $activeStatus)" else "Dijeda."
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

    /**
     * Enqueue IDs ke antrean lokal dengan anti-duplikat terhadap cache lokal.
     * Kompatibel untuk Aksesibilitas maupun OCR TikTok.
     */
    fun addIds(newIds: Collection<String>): Int {
        if (newIds.isEmpty()) return 0
        val ctx = appContext
        val pf = activePlatform
        val st = activeStatus
        var added = 0
        var skipped = 0

        if (ctx != null) {
            val cacheMap = Prefs.getCache(ctx).associateBy { it.orderId.uppercase() }
            val currentQueue = Prefs.getPendingQueue(ctx).toMutableList()
            val queueKeys = currentQueue.map { "${it.orderId.uppercase()}|${it.status}" }.toMutableSet()

            for (raw in newIds) {
                val oid = raw.trim().uppercase()
                if (oid.isEmpty()) continue

                val cached = cacheMap[oid]
                if (cached != null && cached.status.equals(st, ignoreCase = true)) {
                    skipped++
                    continue
                }
                val qKey = "$oid|$st"
                if (qKey in queueKeys) continue

                queueKeys.add(qKey)
                currentQueue.add(
                    0,
                    PendingUpdate(
                        orderId = oid,
                        platform = pf,
                        status = st,
                        toko = cached?.toko.orEmpty(),
                        resi = cached?.resi.orEmpty(),
                        variasi = cached?.variasi.orEmpty(),
                        waktu = System.currentTimeMillis()
                    )
                )
                synchronized(lock) { ids.add(oid) }
                added++
            }

            if (added > 0) {
                Prefs.savePendingQueue(ctx, currentQueue)
                if (skipped > 0) Prefs.setSkippedDupes(ctx, Prefs.getSkippedDupes(ctx) + skipped)
                lastMessage = "+$added lokal" + if (skipped > 0) " • $skipped sama" else ""
                notifyChanged()
                if (isOnline) onAutoFlushRequested?.invoke()
            } else if (skipped > 0) {
                Prefs.setSkippedDupes(ctx, Prefs.getSkippedDupes(ctx) + skipped)
                lastMessage = "$skipped ID sudah sama (dilewati)"
                notifyChanged()
            }
            return added
        }

        synchronized(lock) {
            for (raw in newIds) {
                val clean = raw.trim().uppercase()
                if (clean.isNotEmpty() && ids.add(clean)) added++
            }
        }
        if (added > 0) notifyChanged()
        return added
    }

    fun queueCount(): Int {
        val ctx = appContext
        return if (ctx != null) Prefs.getPendingQueue(ctx).size else synchronized(lock) { ids.size }
    }

    fun snapshot(): List<String> = synchronized(lock) { ids.toList() }
    fun count(): Int = queueCount()

    fun clear() {
        synchronized(lock) { ids.clear() }
        appContext?.let { Prefs.clearPendingQueue(it) }
        lastMessage = "Antrean direset."
        notifyChanged()
    }
}
