package com.srf.statusupdater

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File

data class UpdatedItem(
    val orderId: String = "",
    val resi: String = "",
    val sku: String = "",
    val variasi: String = "",
    val qty: String = "1",
    val platform: String = "",
    val toko: String = "",
    val status: String = "",
    val hasil: String = "Diperbarui",
    val waktu: Long = System.currentTimeMillis()
)

data class PendingUpdate(
    val orderId: String = "",
    val platform: String = "",
    val status: String = "",
    val oldStatus: String = "",
    val toko: String = "",
    val resi: String = "",
    val variasi: String = "",
    val waktu: Long = System.currentTimeMillis()
)

data class RecentUpdate(
    val orderId: String = "",
    val platform: String = "",
    val toko: String = "",
    val resi: String = "",
    val variasi: String = "",
    val oldStatus: String = "",
    val newStatus: String = "",
    val hasil: String = "Tersinkron",
    val waktu: Long = System.currentTimeMillis()
)

object Prefs {
    private const val NAME = "srf_status_updater_prefs"
    private const val CACHE_FILE = "cache_paket.json"
    private const val RECENT_FILE = "recent_updates.json"
    const val DEFAULT_APP_URL = ""

    private const val K_URL = "app_url"
    private const val K_STATUS = "selected_status"
    private const val K_AUTO_STATUS = "auto_status"
    private const val K_PLATFORM = "selected_platform"
    private const val K_PILL_MODE = "pill_mode" // seller | all
    private const val K_DARK_THEME = "dark_theme"
    private const val K_OVERLAY_ALPHA = "overlay_alpha"
    private const val K_OVERLAY_X = "overlay_x"
    private const val K_OVERLAY_Y = "overlay_y"
    private const val K_QUEUE = "pending_queue_json"
    private const val K_LAST_SYNC = "last_sync_ts"
    private const val K_SKIPPED = "skipped_dupes"

    private val gson = Gson()
    private fun sp(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    private fun cacheFile(ctx: Context) = File(ctx.filesDir, CACHE_FILE)
    private fun recentFile(ctx: Context) = File(ctx.filesDir, RECENT_FILE)

    fun getAppUrl(ctx: Context): String =
        sp(ctx).getString(K_URL, DEFAULT_APP_URL)?.trim().orEmpty()
    fun setAppUrl(ctx: Context, url: String) = sp(ctx).edit().putString(K_URL, url.trim()).apply()

    fun getSelectedStatus(ctx: Context): String =
        sp(ctx).getString(K_STATUS, "Transit")?.trim().orEmpty().ifBlank { "Transit" }
    fun setSelectedStatus(ctx: Context, status: String) = sp(ctx).edit().putString(K_STATUS, status).apply()

    fun isAutoStatus(ctx: Context): Boolean = sp(ctx).getBoolean(K_AUTO_STATUS, true)
    fun setAutoStatus(ctx: Context, auto: Boolean) = sp(ctx).edit().putBoolean(K_AUTO_STATUS, auto).apply()

    fun getSelectedPlatform(ctx: Context): String =
        sp(ctx).getString(K_PLATFORM, "Shopee")?.trim().orEmpty().ifBlank { "Shopee" }
    fun setSelectedPlatform(ctx: Context, platform: String) = sp(ctx).edit().putString(K_PLATFORM, platform).apply()

    fun getPillMode(ctx: Context): String =
        sp(ctx).getString(K_PILL_MODE, "seller")?.trim().orEmpty().ifBlank { "seller" }
    fun setPillMode(ctx: Context, mode: String) = sp(ctx).edit().putString(K_PILL_MODE, mode).apply()

    fun isDarkTheme(ctx: Context): Boolean = sp(ctx).getBoolean(K_DARK_THEME, false)
    fun setDarkTheme(ctx: Context, dark: Boolean) = sp(ctx).edit().putBoolean(K_DARK_THEME, dark).apply()

    fun getOverlayAlpha(ctx: Context): Float =
        sp(ctx).getFloat(K_OVERLAY_ALPHA, 0.90f).coerceIn(0.35f, 1.0f)
    fun setOverlayAlpha(ctx: Context, alpha: Float) =
        sp(ctx).edit().putFloat(K_OVERLAY_ALPHA, alpha.coerceIn(0.35f, 1.0f)).apply()

    fun getOverlayX(ctx: Context): Int = sp(ctx).getInt(K_OVERLAY_X, -1)
    fun getOverlayY(ctx: Context): Int = sp(ctx).getInt(K_OVERLAY_Y, -1)
    fun setOverlayPos(ctx: Context, x: Int, y: Int) =
        sp(ctx).edit().putInt(K_OVERLAY_X, x).putInt(K_OVERLAY_Y, y).apply()

    fun getLastSyncTs(ctx: Context): Long = sp(ctx).getLong(K_LAST_SYNC, 0L)
    fun setLastSyncTs(ctx: Context, ts: Long) = sp(ctx).edit().putLong(K_LAST_SYNC, ts).apply()

    fun getSkippedDupes(ctx: Context): Int = sp(ctx).getInt(K_SKIPPED, 0)
    fun setSkippedDupes(ctx: Context, n: Int) = sp(ctx).edit().putInt(K_SKIPPED, n).apply()

    fun getCache(ctx: Context): List<UpdatedItem> {
        return runCatching {
            val f = cacheFile(ctx)
            if (!f.exists()) return emptyList()
            val raw = f.readText()
            val type = object : TypeToken<List<UpdatedItem>>() {}.type
            gson.fromJson<List<UpdatedItem>>(raw, type) ?: emptyList()
        }.getOrDefault(emptyList())
    }

    fun saveCache(ctx: Context, items: List<UpdatedItem>) {
        runCatching {
            cacheFile(ctx).writeText(gson.toJson(items))
        }
    }

    fun getPendingQueue(ctx: Context): List<PendingUpdate> {
        val raw = sp(ctx).getString(K_QUEUE, "[]").orEmpty()
        return runCatching {
            val type = object : TypeToken<List<PendingUpdate>>() {}.type
            gson.fromJson<List<PendingUpdate>>(raw, type) ?: emptyList()
        }.getOrDefault(emptyList())
    }

    fun savePendingQueue(ctx: Context, items: List<PendingUpdate>) {
        sp(ctx).edit().putString(K_QUEUE, gson.toJson(items.take(500))).apply()
    }

    fun clearPendingQueue(ctx: Context) {
        sp(ctx).edit().putString(K_QUEUE, "[]").apply()
    }

    fun getRecentUpdates(ctx: Context): List<RecentUpdate> {
        return runCatching {
            val f = recentFile(ctx)
            if (!f.exists()) return emptyList()
            val raw = f.readText()
            val type = object : TypeToken<List<RecentUpdate>>() {}.type
            gson.fromJson<List<RecentUpdate>>(raw, type) ?: emptyList()
        }.getOrDefault(emptyList())
    }

    fun recordRecentUpdates(ctx: Context, newItems: List<RecentUpdate>) {
        if (newItems.isEmpty()) return
        runCatching {
            val existing = getRecentUpdates(ctx).toMutableList()
            val newKeys = newItems.map { "${it.orderId.uppercase()}|${it.newStatus}" }.toSet()
            existing.removeAll { "${it.orderId.uppercase()}|${it.newStatus}" in newKeys }
            val merged = (newItems + existing).take(300)
            recentFile(ctx).writeText(gson.toJson(merged))
        }
    }

    fun clearRecentUpdates(ctx: Context) {
        runCatching {
            val f = recentFile(ctx)
            if (f.exists()) f.delete()
        }
    }
}
