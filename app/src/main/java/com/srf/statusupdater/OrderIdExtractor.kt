package com.srf.statusupdater

object OrderIdExtractor {
    private val RESI_PREFIX = Regex("^(SPXID|SP\\d|JP\\d|JX\\d|JT\\d|JZ\\d|CM\\d|GK\\d|ID\\d{10}|LXAD|LEX|LZD|00\\d{8})", RegexOption.IGNORE_CASE)

    private val SHOPEE_LABELED = Regex("No\\.?\\s*Pesanan\\s*:?\\s*#?\\s*([A-Z0-9]{12,18})", RegexOption.IGNORE_CASE)
    private val SHOPEE_HASH = Regex("#(2[4-9](?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])[A-Z0-9]{8,12})\\b")
    private val SHOPEE_FALLBACK = Regex("\\b(2[4-9](?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])[A-Z0-9]{8,12})\\b")

    private val TIKTOK_LABELED = Regex("ID\\s*Pesanan\\s*:?\\s*#?\\s*(\\d{15,20})", RegexOption.IGNORE_CASE)
    private val TIKTOK_HASH = Regex("#(\\d{15,20})\\b")
    private val TIKTOK_FALLBACK = Regex("\\b(\\d{17,19})\\b")

    private val LAZADA_LABELED = Regex("(?:Nomor|ID)\\s*Pesanan\\s*:?\\s*#?\\s*(\\d{10,20})", RegexOption.IGNORE_CASE)
    private val LAZADA_FALLBACK = Regex("\\b(\\d{14,18})\\b")

    val ALL_STATUSES = listOf("Transit", "Terkirim", "Selesai", "Batal", "Gagal", "Retur")

    fun detectPlatformFromPackage(pkg: String): String? {
        val p = pkg.lowercase()
        return when {
            p.contains("shopee") -> "Shopee"
            p.contains("tiktok") || p.contains("tokopedia") || p.contains("bytedance") ||
                p.contains("musically") || p.contains("ugc.trill") -> "TikTok"
            p.contains("lazada") -> "Lazada"
            else -> null
        }
    }

    fun detectStatusFromLines(lines: List<String>, selectedLabels: List<String>, platform: String): String? {
        for (raw in selectedLabels) {
            val s = mapStatusKeyword(raw, platform)
            if (s != null) return s
        }
        val headerScope = lines.take(25).map { it.trim().lowercase() }
        // BLOKIR tab proses/belum dikirim agar status lama TIDAK PERNAH kebawa ke layar ini!
        val isNonUpdatable = headerScope.any {
            it.contains("untuk diproses") ||
                it.contains("menunggu penyerahan") ||
                it.contains("menunggu pengaturan") ||
                it.contains("perlu dikirim") ||
                it.contains("belum dibayar") ||
                it.contains("belum bayar") ||
                it.contains("siap dikirim") ||
                it.contains("perlu dikemas")
        }
        // Cek dulu apakah ada tab/filter eksplisit yang memang valid
        val hasExplicitFailed = headerScope.any {
            it.contains("pengantaran gagal") || it.contains("pengiriman gagal") || it.contains("gagal kirim")
        }
        val hasExplicitReturn = headerScope.any {
            it.contains("kelola pengembalian") || it.contains("pengembalian barang") ||
                it.contains("pengembalian dana") || it.contains("sedang dikembalikan")
        }
        val hasExplicitCancel = headerScope.any {
            it == "pembatalan" || it.startsWith("pembatalan (") || it == "pembatalan baru"
        }
        if (isNonUpdatable && !hasExplicitFailed && !hasExplicitReturn && !hasExplicitCancel) {
            return "BLOKIR"
        }

        // PRIORITAS 1: Filter header TikTok/Shopee/Lazada yang spesifik
        // Jangan sampai tulisan "Dibatalkan" di dalam kartu menimpa filter "Pengantaran gagal"!
        if (headerScope.any { it.contains("pengantaran gagal") || it.contains("pengiriman gagal") || it.contains("gagal kirim") }) {
            return "Gagal"
        }
        if (headerScope.any { it.contains("kelola pengembalian") || it.contains("pengembalian barang") || it.contains("pengembalian dana") || it.contains("sedang dikembalikan") }) {
            return "Retur"
        }
        if (headerScope.any { it == "pembatalan" || it.startsWith("pembatalan (") || it == "pembatalan baru" }) {
            return "Batal"
        }

        val counts = LinkedHashMap<String, Int>()
        val scope = lines.take(70)
        for (raw in scope) {
            val l = raw.trim().lowercase()
            val mapped = when {
                l.contains("pengantaran gagal") || l.contains("pengiriman gagal") || l.contains("gagal kirim") -> "Gagal"
                l == "kelola pengembalian" || l == "pengembalian barang" || l == "pengembalian dana" ||
                    l == "sedang dikembalikan" -> "Retur"
                l == "dibatalkan" || l.startsWith("dibatalkan (") || l == "pembatalan" || l == "pembatalan baru" ||
                    l == "dibatalkan oleh pembeli" || l == "dibatalkan oleh tiktok" || l == "dibatalkan oleh penjual" -> "Batal"
                l == "dikonfirmasi" || l == "selesai" || l == "terkonfirmasi" -> "Selesai"
                l == "terkirim" || l == "telah dikirimkan" || l == "telah dikirim" -> "Terkirim"
                l == "sedang transit" || l == "sudah kirim" || l == "sedang dikirim" ||
                    (platform == "Lazada" && l == "pengiriman") -> "Transit"
                else -> null
            }
            if (mapped != null) counts[mapped] = (counts[mapped] ?: 0) + 1
        }
        if ((counts["Gagal"] ?: 0) > 0) return "Gagal"
        return counts.maxByOrNull { it.value }?.key
    }

    private fun mapStatusKeyword(raw: String, platform: String): String? {
        val l = raw.trim().lowercase()
        return when {
            l.contains("dibatalkan") || l.contains("pembatalan") || l.contains("canceled") -> "Batal"
            l.contains("pengantaran gagal") || l.contains("pengiriman gagal") || l.contains("gagal kirim") -> "Gagal"
            l.contains("pengembalian") || l.contains("retur") || l.contains("dikembalikan") -> "Retur"
            l.contains("dikonfirmasi") || l.contains("selesai") || l.contains("terkonfirmasi") -> "Selesai"
            l.contains("terkirim") || l.contains("telah dikirim") -> "Terkirim"
            l.contains("sedang transit") || l.contains("sudah kirim") ||
                (platform == "Shopee" && l == "dikirim") || (platform == "Lazada" && l == "pengiriman") -> "Transit"
            else -> null
        }
    }

    fun extract(rawLines: List<String>, platform: String): List<String> {
        if (rawLines.isEmpty()) return emptyList()
        val found = LinkedHashSet<String>()
        val joined = rawLines.joinToString("\n")
        val joinedUpper = joined.uppercase()

        when (platform) {
            "Shopee" -> {
                SHOPEE_LABELED.findAll(joined).forEach { m ->
                    val id = m.groupValues[1].uppercase()
                    if (!RESI_PREFIX.containsMatchIn(id) && id.any { it.isDigit() }) found.add(id)
                }
                for (i in rawLines.indices) {
                    val line = rawLines[i].trim()
                    if (line.matches(Regex("^No\\.?\\s*Pesanan\\s*:?$", RegexOption.IGNORE_CASE)) && i + 1 < rawLines.size) {
                        val next = rawLines[i + 1].trim().removePrefix("#").trim().uppercase()
                        val m = Regex("^([A-Z0-9]{12,18})$").find(next)
                        if (m != null && !RESI_PREFIX.containsMatchIn(next) && next.any { it.isDigit() }) {
                            found.add(m.groupValues[1])
                        }
                    }
                }
                SHOPEE_HASH.findAll(joinedUpper).forEach { m ->
                    val id = m.groupValues[1]
                    if (!RESI_PREFIX.containsMatchIn(id) && id.any { it.isLetter() }) found.add(id)
                }
                if (found.isEmpty()) {
                    SHOPEE_FALLBACK.findAll(joinedUpper).forEach { m ->
                        val id = m.groupValues[1]
                        if (!RESI_PREFIX.containsMatchIn(id) && id.any { it.isLetter() }) found.add(id)
                    }
                }
            }

            "TikTok" -> {
                TIKTOK_LABELED.findAll(joined).forEach { m -> found.add(m.groupValues[1]) }
                TIKTOK_HASH.findAll(joined).forEach { m -> found.add(m.groupValues[1]) }
                for (i in rawLines.indices) {
                    val line = rawLines[i].trim()
                    if (line.matches(Regex("^ID\\s*Pesanan\\s*:?$", RegexOption.IGNORE_CASE)) && i + 1 < rawLines.size) {
                        val m = Regex("#?\\s*(\\d{15,20})").find(rawLines[i + 1])
                        if (m != null) found.add(m.groupValues[1])
                    }
                }
                if (found.isEmpty()) {
                    TIKTOK_FALLBACK.findAll(joined).forEach { m -> found.add(m.groupValues[1]) }
                }
            }

            "Lazada" -> {
                LAZADA_LABELED.findAll(joined).forEach { m -> found.add(m.groupValues[1]) }
                for (i in rawLines.indices) {
                    val line = rawLines[i].trim()
                    if (line.matches(Regex("^(?:Nomor|ID)\\s*Pesanan\\s*:?$", RegexOption.IGNORE_CASE)) && i + 1 < rawLines.size) {
                        val m = Regex("#?\\s*(\\d{10,20})").find(rawLines[i + 1])
                        if (m != null) found.add(m.groupValues[1])
                    }
                }
                if (found.isEmpty()) {
                    LAZADA_FALLBACK.findAll(joined).forEach { m -> found.add(m.groupValues[1]) }
                }
            }
        }
        return found.toList()
    }
}
