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

    private val NON_UPDATABLE_KEYWORDS = listOf(
        "untuk diproses",
        "menunggu penyerahan",
        "menunggu pengaturan",
        "belum dibayar",
        "belum bayar",
        "siap dikirim",
        "perlu dikemas",
        "perlu dikirim"
    )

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

    /**
     * Deteksi tab status aktif:
     * 1. Cek `selectedLabels` (node tab dengan isSelected == true) lebih dulu.
     *    Hanya blokir jika TAB YANG SEDANG TERPILIH adalah tab non-update.
     * 2. Jangan blokir berdasarkan seluruh teks layar (`allLower`), karena menu tab bar atas
     *    Shopee/TikTok/Lazada selalu menampilkan label seperti "Perlu Dikirim" / "Belum Bayar".
     * 3. Cek judul/filter eksplisit di 25 baris teratas.
     * 4. Hitung frekuensi badge status kartu pada layar untuk menentukan status mayoritas.
     */
    fun detectStatusFromLines(lines: List<String>, selectedLabels: List<String>, platform: String): String? {
        val selLower = selectedLabels.map { it.trim().lowercase() }.filter { it.isNotEmpty() }

        // 1. Cek tab yang benar-benar sedang dipilih (isSelected)
        for (raw in selLower) {
            if (NON_UPDATABLE_KEYWORDS.any { raw.contains(it) }) {
                return "BLOKIR"
            }
            val s = mapStatusKeyword(raw, platform)
            if (s != null) return s
        }

        val allLower = lines.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val headerScope = allLower.take(25)

        // 2. Judul/filter spesifik yang memang hanya muncul di halaman khusus
        if (headerScope.any { it.contains("pengantaran gagal") || it.contains("pengiriman gagal") || it.contains("gagal kirim") }) {
            return "Gagal"
        }
        if (headerScope.any {
                it.contains("kelola pengembalian") || it.contains("pengembalian barang") ||
                    it.contains("pengembalian dana") || it.contains("sedang dikembalikan")
            }) {
            return "Retur"
        }
        if (headerScope.any { it == "pembatalan" || it.startsWith("pembatalan (") || it == "pembatalan baru" }) {
            return "Batal"
        }

        // 3. Penanda khusus isi kartu Lazada "Penjemputan Paket" / "Status Cetak" (tidak ada di tab bar biasa)
        val hasLazadaProcessCard = platform == "Lazada" && allLower.take(50).any {
            it.contains("penjemputan paket") || it.contains("status cetak")
        }

        // 4. Hitung frekuensi label status di isi layar (tanpa memblokir hanya karena teks tab bar)
        val counts = LinkedHashMap<String, Int>()
        val scope = allLower.take(90)
        for (l in scope) {
            val mapped = when {
                l.contains("pengantaran gagal") || l.contains("pengiriman gagal") || l.contains("gagal kirim") -> "Gagal"
                l == "kelola pengembalian" || l == "pengembalian barang" || l == "pengembalian dana" ||
                    l == "sedang dikembalikan" || l.startsWith("pengembalian (") -> "Retur"
                l == "dibatalkan" || l.startsWith("dibatalkan (") || l == "pembatalan" || l == "pembatalan baru" ||
                    l == "dibatalkan oleh pembeli" || l == "dibatalkan oleh tiktok" || l == "dibatalkan oleh penjual" ||
                    l == "pesanan dibatalkan" -> "Batal"
                l == "dikonfirmasi" || l == "selesai" || l == "terkonfirmasi" || l.startsWith("selesai (") -> "Selesai"
                l == "terkirim" || l == "telah dikirimkan" || l == "telah dikirim" || l == "pesanan terkirim" -> "Terkirim"
                l == "sedang transit" || l == "sudah kirim" || l == "sedang dikirim" ||
                    l == "dalam pengiriman" || (platform == "Lazada" && l == "pengiriman") -> "Transit"
                else -> null
            }
            if (mapped != null) counts[mapped] = (counts[mapped] ?: 0) + 1
        }

        val best = counts.maxByOrNull { it.value }?.key
        if (best != null) return best
        if (hasLazadaProcessCard) return "BLOKIR"
        return null
    }

    private fun mapStatusKeyword(raw: String, platform: String): String? {
        val l = raw.trim().lowercase()
        return when {
            l.contains("dibatalkan") || l.contains("pembatalan") || l.contains("canceled") || l.contains("batal") -> "Batal"
            l.contains("pengantaran gagal") || l.contains("pengiriman gagal") || l.contains("gagal kirim") || l == "gagal" -> "Gagal"
            l.contains("pengembalian") || l.contains("retur") || l.contains("dikembalikan") -> "Retur"
            l.contains("dikonfirmasi") || l.contains("selesai") || l.contains("terkonfirmasi") -> "Selesai"
            l.contains("terkirim") || l.contains("telah dikirim") -> "Terkirim"
            l.contains("sedang transit") || l.contains("sudah kirim") || l.contains("sedang dikirim") ||
                l.contains("dalam pengiriman") || l == "transit" ||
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
