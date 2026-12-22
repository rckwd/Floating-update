package com.srf.statusupdater

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

object SheetApiClient {
    private val gson = Gson()
    private val textPlain = "text/plain; charset=UTF-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    sealed class Result {
        data class Ok(val summary: String, val updatedItems: List<UpdatedItem>) : Result()
        data class Err(val message: String) : Result()
    }

    sealed class CacheResult {
        data class Ok(val items: List<UpdatedItem>) : CacheResult()
        data class Err(val message: String) : CacheResult()
    }

    private fun JsonObject.str(vararg keys: String): String {
        for (k in keys) {
            val el = get(k)
            if (el != null && !el.isJsonNull) {
                val s = runCatching { el.asString.trim() }.getOrDefault("")
                if (s.isNotEmpty() && !s.equals("undefined", ignoreCase = true) && !s.equals("null", ignoreCase = true)) {
                    return s
                }
            }
        }
        return ""
    }

    private fun normalizeStatus(raw: String, bucketKey: String): String {
        val v = raw.lowercase()
        return when {
            v.contains("batal") || bucketKey == "batal" -> "Batal"
            v.contains("gagal") || v.contains("rts") || bucketKey == "gagal" || bucketKey == "rts" -> "Gagal"
            v.contains("retur") || bucketKey.startsWith("retur") -> "Retur"
            v.contains("terkirim") || bucketKey == "terkirim" -> "Terkirim"
            v.contains("selesai") || bucketKey == "selesai" -> "Selesai"
            v.contains("transit") || v.contains("kirim") || v.contains("keluar") || bucketKey == "transit" || bucketKey.startsWith("keluar") -> "Transit"
            else -> raw.ifBlank { "Transit" }
        }
    }

    private fun normalizeKonfirmasi(raw: String): String {
        val v = raw.trim().uppercase()
        return when {
            v.contains("SUDAH") -> "Sudah Kembali"
            v.contains("BELUM") -> "Belum Kembali"
            v == "-" || v == "—" || v.contains("TIDAK DIKIRIM") -> "-"
            else -> ""
        }
    }

    private fun toUpperSet(obj: JsonObject, key: String): Set<String> {
        val out = HashSet<String>()
        val el = obj.get(key) ?: return out
        if (el.isJsonArray) {
            el.asJsonArray.forEach { e ->
                runCatching { e.asString.trim().uppercase() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
            }
        }
        return out
    }

    suspend fun fetchFullCache(appUrl: String): CacheResult = withContext(Dispatchers.IO) {
        val url = appUrl.trim()
        if (!url.contains("/exec")) return@withContext CacheResult.Err("Link /exec belum valid.")
        try {
            val payload = mapOf("aksi" to "ambil_scanner", "semua" to true)
            val req = Request.Builder()
                .url(url)
                .post(gson.toJson(payload).toRequestBody(textPlain))
                .build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@withContext CacheResult.Err("HTTP ${res.code}")
                val raw = res.body?.string().orEmpty().trim()
                val root = runCatching { JsonParser.parseString(raw) }.getOrNull()
                    ?: return@withContext CacheResult.Err("Respons bukan JSON")

                val seen = HashSet<String>()
                val list = ArrayList<UpdatedItem>(1500)
                val now = System.currentTimeMillis()

                fun collect(arr: JsonElement?, bucketKey: String) {
                    if (arr == null || !arr.isJsonArray) return
                    arr.asJsonArray.forEach { el ->
                        if (!el.isJsonObject) return@forEach
                        val o = el.asJsonObject
                        val resi = o.str("resi", "noResi", "no_resi", "tracking", "awb")
                        val oidRaw = o.str("orderId", "idPesanan", "noPesanan")
                        val key = (oidRaw.ifBlank { resi }).uppercase()
                        if (key.isEmpty() || !seen.add(key)) return@forEach

                        val warna = o.str("warna")
                        val size = o.str("size")
                        val varText = listOf(warna, size).filter { it.isNotBlank() }.joinToString(" / ")
                            .ifBlank { o.str("variasi", "variant") }

                        val rawStatus = o.str("status", "statusPaket")
                        val st = normalizeStatus(rawStatus, bucketKey)
                        val konf = normalizeKonfirmasi(o.str("konfirmasiFisik", "konfirmasi", "fisik"))

                        list.add(
                            UpdatedItem(
                                orderId = key,
                                resi = resi,
                                sku = o.str("sku", "kodeProduk"),
                                variasi = varText,
                                qty = o.str("qty", "jumlah").ifBlank { "1" },
                                platform = o.str("platform", "marketplace").ifBlank { "Shopee" },
                                toko = o.str("toko", "namaToko"),
                                status = st,
                                hasil = konf.ifBlank { "Sinkron" },
                                waktu = now
                            )
                        )
                    }
                }

                if (root.isJsonArray) {
                    collect(root, "paket")
                } else if (root.isJsonObject) {
                    val ro = root.asJsonObject
                    listOf(
                        "batal", "gagal", "rts", "returPembeli", "retur",
                        "transit", "terkirim", "selesai",
                        "keluarHariIni", "keluar", "paket"
                    ).forEach { bucketKey -> collect(ro.get(bucketKey), bucketKey) }
                }
                CacheResult.Ok(list)
            }
        } catch (e: Exception) {
            CacheResult.Err("Offline: ${e.localizedMessage ?: "gagal tarik data"}")
        }
    }

    suspend fun sendStatusUpdate(
        appUrl: String,
        platform: String,
        toko: String,
        statusLabel: String,
        orderIds: List<String>
    ): Result = withContext(Dispatchers.IO) {
        val url = appUrl.trim()
        if (!url.contains("/exec")) {
            return@withContext Result.Err("Link /exec Apps Script belum valid.")
        }
        if (orderIds.isEmpty()) {
            return@withContext Result.Err("Belum ada ID Pesanan.")
        }

        val (aksi, statusValue) = when (statusLabel) {
            "Transit" -> "status" to "Transit"
            "Terkirim" -> "status" to "Terkirim"
            "Selesai" -> "status" to "Selesai"
            "Batal" -> "batal" to "BATAL"
            "Gagal" -> "gagal" to "GAGAL"
            "Retur" -> "retur" to "RETUR"
            else -> "status" to statusLabel
        }

        val items = orderIds.map { oid ->
            mapOf(
                "resi" to "",
                "orderId" to oid,
                "sku" to "",
                "warna" to "",
                "size" to "",
                "qty" to 1,
                "ekspedisi" to "",
                "alasan" to "",
                "status" to statusValue
            )
        }

        val payload = mapOf(
            "aksi" to aksi,
            "platform" to platform,
            "toko" to toko.trim(),
            "items" to items
        )

        try {
            val req = Request.Builder()
                .url(url)
                .post(gson.toJson(payload).toRequestBody(textPlain))
                .build()

            client.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty().trim()
                if (!res.isSuccessful) {
                    return@withContext Result.Err("HTTP ${res.code}")
                }
                val json = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull()
                    ?: return@withContext Result.Err("Respons bukan JSON")

                if (json.has("status") && json.get("status").asString.equals("error", ignoreCase = true)) {
                    val msg = if (json.has("message")) json.get("message").asString else "Error Apps Script"
                    return@withContext Result.Err(msg)
                }

                fun num(key: String): Int = if (json.has(key) && !json.get(key).isJsonNull) {
                    runCatching { json.get(key).asInt }.getOrDefault(0)
                } else 0

                val masukSet = toUpperSet(json, "masukIds")
                val tidakAdaSet = toUpperSet(json, "tidakAdaIds")
                val now = System.currentTimeMillis()

                val updatedList = orderIds.map { oidRaw ->
                    val oid = oidRaw.trim().uppercase()
                    val hasil = when {
                        oid in masukSet -> "Diperbarui"
                        oid in tidakAdaSet -> "Tidak Ada"
                        else -> "Sama"
                    }
                    UpdatedItem(
                        orderId = oid,
                        platform = platform,
                        toko = toko.trim(),
                        status = statusLabel,
                        hasil = hasil,
                        waktu = now
                    )
                }

                val summary = when (aksi) {
                    "status" -> "Update ${num("diperbarui")} • Sama ${num("sama")} • Tak ada ${num("tidakDitemukan")}"
                    "batal" -> "Batal ${num("baruBatal")} • Sudah ${num("sudahBatal")} • Tak ada ${num("tidakDitemukan")}"
                    else -> "Update ${num("diperbarui")} • Tak ada ${num("tidakDitemukan")}"
                }
                Result.Ok(summary, updatedList)
            }
        } catch (e: Exception) {
            Result.Err("Offline: ${e.localizedMessage ?: "error"}")
        }
    }
}
