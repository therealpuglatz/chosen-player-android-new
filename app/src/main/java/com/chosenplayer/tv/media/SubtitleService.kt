package com.chosenplayer.tv.media

import com.chosenplayer.tv.model.SubtitleItem
import com.chosenplayer.tv.sources.SharedHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.ZipInputStream

class SubtitleService(private val filesDir: File) {
    private val subsDir = File(filesDir, "subtitles").apply { mkdirs() }
    private val seTagRegex = Regex("""(?i)(?:S(\d{1,2})\s*[._\- ]?\s*E(\d{1,3})|\b(\d{1,2})x(\d{1,3})\b)""")

    private fun normalizeImdbId(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return ""
        val digits = s.removePrefix("tt").removePrefix("TT").filter { it.isDigit() }
        if (digits.isEmpty()) return ""
        return "tt" + digits.padStart(7, '0')
    }

    private fun getStringSafe(url: String): String {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0.0.0 Safari/537.36")
                .header("Accept", "application/json, text/plain, */*")
                .build()
            SharedHttp.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) "" else (resp.body?.string() ?: "")
            }
        } catch (_: Exception) {
            ""
        }
    }

    // Strict check: if text contains any SxxEyy / NxNN marker, at least one marker MUST equal target (season, episode)
    private fun titleMatchesEpisode(title: String, targetSeason: Int, targetEpisode: Int): Boolean {
        val matches = seTagRegex.findAll(title).toList()
        if (matches.isEmpty()) return true
        return matches.any { m ->
            val s = (m.groupValues[1].ifEmpty { m.groupValues[3] }).toIntOrNull()
            val e = (m.groupValues[2].ifEmpty { m.groupValues[4] }).toIntOrNull()
            s == targetSeason && e == targetEpisode
        }
    }

    private fun rowMatchesEpisode(row: JSONObject, versionTitle: String, targetSeason: Int, targetEpisode: Int): Boolean {
        // 1. Check explicit JSON fields if the server provided them
        val rowSeason = row.optString("season", row.optString("season_number", "")).trim().toIntOrNull()
        val rowEpisode = row.optString("episode", row.optString("episode_number", "")).trim().toIntOrNull()
        if (rowSeason != null && rowSeason > 0 && rowSeason != targetSeason) return false
        if (rowEpisode != null && rowEpisode > 0 && rowEpisode != targetEpisode) return false

        // 2. Check SxxEyy / NxNN tags in the release name
        if (!titleMatchesEpisode(versionTitle, targetSeason, targetEpisode)) return false

        return true
    }

    suspend fun search(
        imdbId: String,
        queryTitle: String = "",
        season: Int? = null,
        episode: Int? = null
    ): List<SubtitleItem> = withContext(Dispatchers.IO) {
        val isSeries = season != null && episode != null && season > 0 && episode > 0
        val targetSeason = season ?: 0
        val targetEpisode = episode ?: 0
        var resolvedImdb = normalizeImdbId(imdbId)

        if (resolvedImdb.isEmpty() && queryTitle.trim().length >= 2) {
            val qEnc = URLEncoder.encode(queryTitle.trim(), "UTF-8")
            val acRaw = getStringSafe("https://wizdom.xyz/api/search?action=autocomplete&search=$qEnc").trim()
            if (acRaw.startsWith("[")) {
                runCatching {
                    val arr = JSONArray(acRaw)
                    if (arr.length() > 0) {
                        val first = arr.optJSONObject(0)
                        val found = first?.optString("imdb", first.optString("imdb_id", "")) ?: ""
                        if (found.isNotBlank()) resolvedImdb = normalizeImdbId(found)
                    }
                }
            }
        }

        if (resolvedImdb.isEmpty()) return@withContext emptyList()

        val wizdomResults = searchWizdom(resolvedImdb, isSeries, targetSeason, targetEpisode)
        val osResults = ArrayList<SubtitleItem>()
        osResults.addAll(searchOpenSubtitles("https://opensubtitles-v3.strem.io", "OpenSubtitles v3", resolvedImdb, isSeries, targetSeason, targetEpisode))
        if (osResults.isEmpty()) {
            osResults.addAll(searchOpenSubtitles("https://opensubtitles.strem.io", "OpenSubtitles", resolvedImdb, isSeries, targetSeason, targetEpisode))
        }

        val merged = ArrayList<SubtitleItem>(wizdomResults.size + osResults.size)
        val seen = HashSet<String>()
        for (item in wizdomResults) {
            if (seen.add(item.downloadUrl)) merged.add(item)
        }
        for (item in osResults) {
            if (seen.add(item.downloadUrl)) merged.add(item)
        }
        merged
    }

    private fun searchWizdom(imdbId: String, isSeries: Boolean, season: Int, episode: Int): List<SubtitleItem> {
        val out = ArrayList<SubtitleItem>()
        val imdbEnc = URLEncoder.encode(imdbId, "UTF-8")
        val urls = ArrayList<String>()
        if (isSeries) {
            // For series, prefer json.wizdom.xyz (cleanly keyed by [season][episode]) AND by_id with season/episode
            urls.add("https://json.wizdom.xyz/$imdbEnc.json")
            urls.add("https://wizdom.xyz/api/search?action=by_id&imdb=$imdbEnc&season=$season&episode=$episode")
        } else {
            urls.add("https://wizdom.xyz/api/search?action=by_id&imdb=$imdbEnc")
            urls.add("https://json.wizdom.xyz/$imdbEnc.json")
        }

        for (url in urls) {
            val raw = getStringSafe(url).trim()
            if (raw.isEmpty()) continue
            val parsed = runCatching { JSONTokener(raw).nextValue() }.getOrNull() ?: continue
            val rows = extractWizdomRows(parsed, isSeries, season, episode)
            for (row in rows) {
                val subId = row.optString("id", row.optString("sub_id", "")).trim()
                if (subId.isEmpty()) continue
                val version = row.optString("versioname", "")
                    .ifBlank { row.optString("version", "") }
                    .ifBlank { row.optString("release", "") }
                    .ifBlank { row.optString("name", "") }
                    .ifBlank { "Wizdom Hebrew #$subId" }
                    .trim()

                // Strictly reject rows belonging to other episodes when searching for a specific series episode!
                if (isSeries && !rowMatchesEpisode(row, version, season, episode)) continue

                val score = row.optString("score", "").trim()
                val epTag = if (isSeries) "S%02dE%02d · ".format(season, episode) else ""
                val label = (if (version.contains("S%02dE%02d".format(season, episode), ignoreCase = true)) version else "$epTag$version") +
                    if (score.isNotEmpty() && score != "0") "  (★$score)" else ""

                out.add(
                    SubtitleItem(
                        id = "wiz_$subId",
                        title = label,
                        language = "he",
                        source = "Wizdom (IL)",
                        downloadUrl = "https://wizdom.xyz/api/files/sub/${URLEncoder.encode(subId, "UTF-8")}",
                        isZip = true
                    )
                )
            }
            if (out.isNotEmpty()) break
        }
        return out.take(25)
    }

    private fun extractWizdomRows(parsed: Any?, isSeries: Boolean, season: Int, episode: Int): List<JSONObject> {
        val rows = ArrayList<JSONObject>()
        when (parsed) {
            is JSONArray -> {
                for (i in 0 until parsed.length()) parsed.optJSONObject(i)?.let { rows.add(it) }
            }
            is JSONObject -> {
                val subsObj = parsed.opt("subs")
                when (subsObj) {
                    is JSONArray -> {
                        for (i in 0 until subsObj.length()) subsObj.optJSONObject(i)?.let { rows.add(it) }
                    }
                    is JSONObject -> {
                        if (isSeries && season > 0 && episode > 0) {
                            // Try both unpadded ("1") and zero-padded ("01") season & episode keys
                            val seasonKeys = listOf(season.toString(), "%02d".format(season))
                            val epKeys = listOf(episode.toString(), "%02d".format(episode))
                            var seasonObj: JSONObject? = null
                            for (sk in seasonKeys) {
                                seasonObj = subsObj.optJSONObject(sk)
                                if (seasonObj != null) break
                            }
                            if (seasonObj != null) {
                                for (ek in epKeys) {
                                    val epArr = seasonObj.optJSONArray(ek)
                                    if (epArr != null) {
                                        for (i in 0 until epArr.length()) epArr.optJSONObject(i)?.let { rows.add(it) }
                                        break
                                    }
                                    val epSingle = seasonObj.optJSONObject(ek)
                                    if (epSingle != null) {
                                        rows.add(epSingle)
                                        break
                                    }
                                }
                            }
                            // IMPORTANT: Never flatten all seasons/episodes if target episode isn't found!
                        } else if (!isSeries) {
                            val keys = subsObj.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                when (val v = subsObj.opt(k)) {
                                    is JSONArray -> for (i in 0 until v.length()) v.optJSONObject(i)?.let { rows.add(it) }
                                    is JSONObject -> rows.add(v)
                                }
                            }
                        }
                    }
                }
            }
        }
        return rows
    }

    private fun searchOpenSubtitles(
        baseUrl: String,
        sourceLabel: String,
        imdbId: String,
        isSeries: Boolean,
        season: Int,
        episode: Int
    ): List<SubtitleItem> {
        val path = if (isSeries) "subtitles/series/$imdbId:$season:$episode.json" else "subtitles/movie/$imdbId.json"
        val body = getStringSafe("$baseUrl/$path").trim()
        if (!body.startsWith("{")) return emptyList()
        val arr = runCatching { JSONObject(body).optJSONArray("subtitles") }.getOrNull() ?: return emptyList()
        val langPriority = mapOf("he" to 0, "heb" to 0, "en" to 1, "eng" to 1)
        val temp = ArrayList<SubtitleItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val rawLang = o.optString("lang", "").trim()
            val dl = o.optString("url", "").trim()
            val id = o.optString("id", "os_$i")
            if (dl.startsWith("http")) {
                val normLang = when {
                    rawLang.startsWith("heb", true) || rawLang.equals("he", true) -> "he"
                    rawLang.startsWith("eng", true) || rawLang.equals("en", true) -> "en"
                    else -> rawLang.lowercase(Locale.ROOT)
                }
                val epTag = if (isSeries) "S%02dE%02d · ".format(season, episode) else ""
                temp.add(
                    SubtitleItem(
                        id = "os_${sourceLabel}_$id",
                        title = "${epTag}$sourceLabel (${normLang.uppercase(Locale.ROOT)}) #$id",
                        language = normLang,
                        source = sourceLabel,
                        downloadUrl = dl,
                        isZip = false
                    )
                )
            }
        }
        temp.sortBy { langPriority[it.language] ?: 5 }
        return temp.take(25)
    }

    suspend fun downloadToUtf8Srt(item: SubtitleItem): File = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(item.downloadUrl)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0.0.0 Safari/537.36")
            .build()
        val rawBytes = SharedHttp.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Subtitle HTTP ${resp.code}")
            resp.body?.bytes() ?: throw IllegalStateException("Empty subtitle response")
        }

        val srtBytes = if (rawBytes.size >= 2 && rawBytes[0] == 0x50.toByte() && rawBytes[1] == 0x4B.toByte()) {
            extractFirstSrtFromZip(rawBytes) ?: throw IllegalStateException("No .srt file inside ZIP")
        } else {
            rawBytes
        }

        val decoded = decodeSubtitleSmart(srtBytes)
        val outFile = File(subsDir, "active_${System.currentTimeMillis()}.srt")
        subsDir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(5)?.forEach { it.delete() }
        outFile.writeText(decoded, Charsets.UTF_8)
        outFile
    }

    private fun extractFirstSrtFromZip(zipBytes: ByteArray): ByteArray? {
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && (entry.name.endsWith(".srt", true) || entry.name.endsWith(".vtt", true))) {
                    return zis.readBytes()
                }
                entry = zis.nextEntry
            }
        }
        return null
    }

    private fun decodeSubtitleSmart(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        val utf8 = String(bytes, Charsets.UTF_8)
        if (!utf8.contains('\uFFFD')) return utf8
        return try {
            String(bytes, Charset.forName("windows-1255"))
        } catch (_: Exception) {
            utf8
        }
    }
}
