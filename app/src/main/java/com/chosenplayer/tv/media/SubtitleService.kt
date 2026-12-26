package com.chosenplayer.tv.media

import com.chosenplayer.tv.model.SubtitleItem
import com.chosenplayer.tv.sources.SharedHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/** Where subtitles are looked for. The last two answer in the format of Stremio addons and need no account. */
data class SubtitleSites(
    val wizdom: String = "https://wizdom.xyz",
    val wizdomLists: String = "https://json.wizdom.xyz",
    val ktuvit: String = "https://4b139a4b7f94-ktuvit-stremio.baby-beamup.club",
    /** Goes over SubDL, OpenSubtitles, YIFY, Podnapisi, Addic7ed and others at once. */
    val subSense: String = "https://subsense.nepiraw.com",
    val openSubtitles: List<String> = listOf("https://opensubtitles-v3.strem.io", "https://opensubtitles.strem.io")
)

class SubtitleService(private val filesDir: File, private val sites: SubtitleSites = SubtitleSites()) {
    // A site that does not answer must not hold the others
    private val http = SharedHttp.client.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()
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
            http.newCall(req).execute().use { resp ->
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
        episode: Int? = null,
        onFound: suspend (List<SubtitleItem>) -> Unit = {}
    ): List<SubtitleItem> = withContext(Dispatchers.IO) {
        val isSeries = season != null && episode != null && season > 0 && episode > 0
        val targetSeason = season ?: 0
        val targetEpisode = episode ?: 0
        var resolvedImdb = normalizeImdbId(imdbId)

        if (resolvedImdb.isEmpty() && queryTitle.trim().length >= 2) {
            val qEnc = URLEncoder.encode(queryTitle.trim(), "UTF-8")
            val acRaw = getStringSafe("${sites.wizdom}/api/search?action=autocomplete&search=$qEnc").trim()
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

        val imdb = resolvedImdb
        val path = if (isSeries) "subtitles/series/$imdb:$targetSeason:$targetEpisode.json" else "subtitles/movie/$imdb.json"
        val epTag = if (isSeries) "S%02dE%02d".format(Locale.US, targetSeason, targetEpisode) else ""
        coroutineScope {
            // The order here is the order on the screen
            val searches = listOf<() -> List<SubtitleItem>>(
                { searchWizdom(imdb, isSeries, targetSeason, targetEpisode) },
                { searchAddon("${sites.ktuvit}/$path", "Ktuvit", epTag) },
                { searchAddon("${sites.subSense}/$SUBSENSE_LANGUAGES/$path", "SubSense", epTag) },
                { sites.openSubtitles.firstNotNullOfOrNull { site -> searchAddon("$site/$path", "OpenSubtitles", epTag).ifEmpty { null } }.orEmpty() }
            ).map { ask -> async { runCatching(ask).getOrDefault(emptyList()) } }

            val found = arrayOfNulls<List<SubtitleItem>>(searches.size)
            suspend fun show(i: Int, list: List<SubtitleItem>) {
                found[i] = list
                if (list.isNotEmpty()) onFound(arrange(found.map { it.orEmpty() }))
            }
            withTimeoutOrNull(WAIT_FOR_FIRST_MS) { searches[0].await() }?.let { show(0, it) }
            for (i in searches.indices) if (found[i] == null) {
                if (i == 0 && !searches[0].isCompleted) continue
                show(i, searches[i].await())
            }
            if (found[0] == null) show(0, searches[0].await())
            arrange(found.map { it.orEmpty() })
        }
    }

    /** Hebrew first, then English, then the rest. Inside a language the order of the sites is kept, and what a machine translated is last. */
    private fun arrange(bySite: List<List<SubtitleItem>>): List<SubtitleItem> {
        val seen = HashSet<String>()
        val all = bySite.flatten().filter { item ->
            // The same file of OpenSubtitles is told by two sites
            val same = if (item.source == "OpenSubtitles") "${item.language}|${item.title.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }}" else item.downloadUrl
            seen.add(same) && seen.add(item.id)
        }
        val byLanguage = all.sortedBy { it.isMachine }.groupBy { it.language }
        return byLanguage["he"].orEmpty().take(80) + byLanguage["en"].orEmpty().take(30) +
            (byLanguage - "he" - "en").toSortedMap().values.flatMap { it.take(3) }
    }

    private fun searchWizdom(imdbId: String, isSeries: Boolean, season: Int, episode: Int): List<SubtitleItem> {
        val out = ArrayList<SubtitleItem>()
        val imdbEnc = URLEncoder.encode(imdbId, "UTF-8")
        val urls = ArrayList<String>()
        if (isSeries) {
            // For series, prefer json.wizdom.xyz (cleanly keyed by [season][episode]) AND by_id with season/episode
            urls.add("${sites.wizdomLists}/$imdbEnc.json")
            urls.add("${sites.wizdom}/api/search?action=by_id&imdb=$imdbEnc&season=$season&episode=$episode")
        } else {
            urls.add("${sites.wizdom}/api/search?action=by_id&imdb=$imdbEnc")
            urls.add("${sites.wizdomLists}/$imdbEnc.json")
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
                        source = "Wizdom",
                        downloadUrl = "${sites.wizdom}/api/files/sub/${URLEncoder.encode(subId, "UTF-8")}",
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

    /** The answer of a Stremio addon: `{"subtitles":[{"id","url","lang", and sometimes the name of the file}]}`. */
    private fun searchAddon(url: String, site: String, epTag: String): List<SubtitleItem> {
        val body = getStringSafe(url).trim()
        if (!body.startsWith("{")) return emptyList()
        val rows = runCatching { JSONObject(body).optJSONArray("subtitles") }.getOrNull() ?: return emptyList()
        return (0 until rows.length()).mapNotNull { i ->
            val row = rows.optJSONObject(i) ?: return@mapNotNull null
            val link = row.optString("url").trim().replace(" ", "%20")
            val language = languageCode(row.optString("lang"))
            if (!link.startsWith("http") || language.isEmpty()) return@mapNotNull null
            val id = row.optString("id").ifBlank { "$i" }
            val origin = row.optString("source").lowercase(Locale.ROOT)
            // These are listed as Hebrew but are not
            if (origin == "gestdown" && language == "he") return@mapNotNull null
            val name = listOf(row.optString("subtitleFileName"), row.optString("fileName"), row.optString("movieReleaseName"), row.optString("releaseName"), id)
                .first { it.isNotBlank() }
                .removePrefix("[KTUVIT]").replace(Regex("(?i)\\.(srt|vtt|ass|ssa|sub)$"), "").replace(Regex("\\s+"), " ").trim()
            SubtitleItem(
                id = "$site $id",
                title = if (epTag.isEmpty() || seTagRegex.containsMatchIn(name)) name else "$epTag · $name",
                language = language,
                source = ORIGINS[origin] ?: site,
                downloadUrl = link,
                isMachine = origin == "ai" || (origin == "subtitlecat" && language != "en")
            )
        }
    }

    /** "heb" and "he" are the same language, and the sites use both ways. */
    private fun languageCode(raw: String): String {
        val code = raw.trim().lowercase(Locale.ROOT)
        return when {
            code == "iw" || code.startsWith("he") -> "he"
            code == "pob" || code == "pt-br" -> "pt-BR"
            code.length == 3 -> TWO_LETTERS[code] ?: code
            else -> code
        }
    }

    suspend fun downloadToUtf8Srt(item: SubtitleItem): File = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(item.downloadUrl)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0.0.0 Safari/537.36")
            .build()
        val rawBytes = http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException(BAD_FILE)
            resp.body?.bytes() ?: throw IllegalStateException(BAD_FILE)
        }

        val srtBytes = if (rawBytes.size >= 2 && rawBytes[0] == 0x50.toByte() && rawBytes[1] == 0x4B.toByte()) {
            extractFirstSrtFromZip(rawBytes) ?: throw IllegalStateException(BAD_FILE)
        } else {
            rawBytes
        }

        val decoded = asSrt(decodeSubtitleSmart(srtBytes, item.language))
        // Some sites answer with a page or a note instead of the file, and some files are not in the language they are listed in
        if (!decoded.contains("-->")) throw IllegalStateException(BAD_FILE)
        if (item.language == "he" && decoded.none { it in 'א'..'ת' }) throw IllegalStateException(BAD_FILE)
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

    private fun decodeSubtitleSmart(bytes: ByteArray, language: String): String {
        fun starts(vararg b: Int) = bytes.size >= b.size && b.indices.all { bytes[it] == b[it].toByte() }
        if (starts(0xEF, 0xBB, 0xBF)) return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        if (starts(0xFF, 0xFE) || starts(0xFE, 0xFF)) return String(bytes, Charsets.UTF_16)
        val utf8 = String(bytes, Charsets.UTF_8)
        if (!utf8.contains('\uFFFD')) return utf8
        val page = when (language) {
            "he" -> "windows-1255"
            "ar", "fa", "ur" -> "windows-1256"
            "ru", "uk", "bg", "sr", "mk", "be" -> "windows-1251"
            "el" -> "windows-1253"
            "tr" -> "windows-1254"
            "pl", "cs", "sk", "hu", "ro", "hr", "sl", "bs", "sq" -> "windows-1250"
            else -> "windows-1252"
        }
        return runCatching { String(bytes, Charset.forName(page)) }.getOrDefault(utf8)
    }

    /** The player is told that the file is SRT, so the web format is rewritten. */
    private fun asSrt(text: String): String {
        if (!text.trimStart().startsWith("WEBVTT")) return text
        val out = StringBuilder(text.length + 1024)
        var n = 0
        for (block in text.replace("\r\n", "\n").split(Regex("\n{2,}"))) {
            val lines = block.lines()
            val at = lines.indexOfFirst { "-->" in it }
            if (at < 0) continue
            val times = VTT_TIME.findAll(lines[at]).take(2).map { it.value }.toList()
            if (times.size < 2) continue
            val (from, to) = times.map { t -> (if (t.count { it == ':' } == 1) "00:$t" else t).replace('.', ',') }
            out.append(++n).append('\n').append(from).append(" --> ").append(to).append('\n')
            lines.drop(at + 1).forEach { out.append(it).append('\n') }
            out.append('\n')
        }
        return out.toString()
    }

    private companion object {
        const val WAIT_FOR_FIRST_MS = 6_000L
        const val BAD_FILE = "The site did not give this file. Choose another one"
        /** `{"languages":["he","en"],"maxSubtitles":30}`, 30 for each language. */
        const val SUBSENSE_LANGUAGES = "%7B%22languages%22%3A%5B%22he%22%2C%22en%22%5D%2C%22maxSubtitles%22%3A30%7D"
        val VTT_TIME = Regex("(?:\\d+:)?\\d{1,2}:\\d{2}\\.\\d{3}")
        val ORIGINS = mapOf(
            "opensubtitles" to "OpenSubtitles", "subdl" to "SubDL", "subsource" to "SubSource", "yts-subs" to "YIFY",
            "podnapisi" to "Podnapisi", "addic7ed" to "Addic7ed", "gestdown" to "Addic7ed", "subtitlecat" to "SubtitleCat", "animetosho" to "AnimeTosho"
        )
        val TWO_LETTERS: Map<String, String> by lazy {
            Locale.getISOLanguages().associateBy { runCatching { Locale(it).isO3Language }.getOrDefault(it) } + mapOf(
                "fre" to "fr", "ger" to "de", "dut" to "nl", "gre" to "el", "cze" to "cs", "per" to "fa", "rum" to "ro", "chi" to "zh",
                "ice" to "is", "mac" to "mk", "slo" to "sk", "alb" to "sq", "arm" to "hy", "geo" to "ka", "may" to "ms", "ind" to "id"
            )
        }
    }
}
