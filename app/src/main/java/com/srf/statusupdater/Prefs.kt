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
    val toko: String = "",
    val resi: String = "",
    val variasi: String = "",
    val waktu: Long = System.currentTimeMillis()
)

object Prefs {
    private const val NAME = "srf_status_updater_prefs"
    private const val CACHE_FILE = "cache_paket.json"
    const val DEFAULT_APP_URL =
        "https://script.google.com/macros/s/AKfycbzNiMVVjjj-rPXejrwoTE2w3mwWAUBKNZ2t8I-bxV02s5eOUR9xxQfZhrJC3O-7BMOL/exec"

    private const val K_URL = "app_url"
    private const val K_STATUS = "selected_status"
    private const val K_PLATFORM = "selected_platform"
    private const val K_PILL_MODE = "pill_mode" // seller | all
    private const val K_DARK_THEME = "dark_theme"
    private const val K_QUEUE = "pending_queue_json"
    private const val K_LAST_SYNC = "last_sync_ts"
    private const val K_SKIPPED = "skipped_dupes"

    private val gson = Gson()
    private fun sp(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    private fun cacheFile(ctx: Context) = File(ctx.filesDir, CACHE_FILE)

    fun getAppUrl(ctx: Context): String =
        sp(ctx).getString(K_URL, DEFAULT_APP_URL)?.trim().orEmpty().ifBlank { DEFAULT_APP_URL }
    fun setAppUrl(ctx: Context, url: String) = sp(ctx).edit().putString(K_URL, url.trim()).apply()

    fun getSelectedStatus(ctx: Context): String =
        sp(ctx).getString(K_STATUS, "Transit")?.trim().orEmpty().ifBlank { "Transit" }
    fun setSelectedStatus(ctx: Context, status: String) = sp(ctx).edit().putString(K_STATUS, status).apply()

    fun getSelectedPlatform(ctx: Context): String =
        sp(ctx).getString(K_PLATFORM, "Shopee")?.trim().orEmpty().ifBlank { "Shopee" }
    fun setSelectedPlatform(ctx: Context, platform: String) = sp(ctx).edit().putString(K_PLATFORM, platform).apply()

    // "seller" (Khusus Seller Center) | "all" (Semua Aplikasi)
    fun getPillMode(ctx: Context): String =
        sp(ctx).getString(K_PILL_MODE, "seller")?.trim().orEmpty().ifBlank { "seller" }
    fun setPillMode(ctx: Context, mode: String) = sp(ctx).edit().putString(K_PILL_MODE, mode).apply()

    // false = Terang, true = Gelap
    fun isDarkTheme(ctx: Context): Boolean = sp(ctx).getBoolean(K_DARK_THEME, false)
    fun setDarkTheme(ctx: Context, dark: Boolean) = sp(ctx).edit().putBoolean(K_DARK_THEME, dark).apply()

    fun getLastSyncTs(ctx: Context): Long = sp(ctx).getLong(K_LAST_SYNC, 0L)
    fun setLastSyncTs(ctx: Context, ts: Long) = sp(ctx).edit().putLong(K_LAST_SYNC, ts).apply()

    fun getSkippedDupes(ctx: Context): Int = sp(ctx).getInt(K_SKIPPED, 0)
    fun setSkippedDupes(ctx: Context, n: Int) = sp(ctx).edit().putInt(K_SKIPPED, n).apply()

    // Simpan cache di file internal (TANPA batas 800 baris — sanggup ribuan resi!)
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
}
