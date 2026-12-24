package com.chosenplayer.tv.media

import com.chosenplayer.tv.model.ImdbMeta
import com.chosenplayer.tv.sources.SharedHttp
import com.chosenplayer.tv.storage.AppStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class ImdbService(private val storage: AppStorage) {
    private val cache = ConcurrentHashMap<String, ImdbMeta>().apply {
        putAll(storage.loadImdbCache())
    }

    fun cleanMediaTitle(raw: String): String {
        var s = raw.trim()
        s = s.replace(Regex("^(?:[A-Z]{2,3}|VIP|4K|UHD|FHD|HD)\\s*[|:_\\-]+\\s*", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("\\(\\d{4}\\)|\\[[^\\]]*]"), " ")
        s = s.replace(Regex("\\b(?:1080p|720p|2160p|4k|uhd|fhd|hd|web-dl|webrip|bluray|hevc|x265|x264|dual|multi|sub|heb|eng)\\b", RegexOption.IGNORE_CASE), " ")
        return s.replace(Regex("\\s+"), " ").trim()
    }

    suspend fun lookup(rawTitle: String, isSeries: Boolean): ImdbMeta? = withContext(Dispatchers.IO) {
        val cleaned = cleanMediaTitle(rawTitle)
        if (cleaned.length < 2) return@withContext null
        val key = "${if (isSeries) "s" else "m"}:${cleaned.lowercase(Locale.ROOT)}"
        cache[key]?.let { return@withContext it }

        try {
            val firstChar = cleaned.first().lowercaseChar().takeIf { it in 'a'..'z' || it in '0'..'9' } ?: 'a'
            val qEnc = URLEncoder.encode(cleaned, "UTF-8").replace("+", "%20")
            val url = "https://v3.sg.media-imdb.com/suggestion/$firstChar/$qEnc.json"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 13; Android TV) AppleWebKit/537.36")
                .build()
            val body = SharedHttp.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                resp.body?.string() ?: return@withContext null
            }
            val arr = JSONObject(body).optJSONArray("d") ?: return@withContext null
            var best: JSONObject? = null
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = item.optString("id", "")
                if (!id.startsWith("tt")) continue
                val qid = item.optString("qid", "")
                if (best == null) best = item
                if (isSeries && qid.contains("Series", ignoreCase = true)) { best = item; break }
                if (!isSeries && qid.equals("movie", ignoreCase = true)) { best = item; break }
            }
            val hit = best ?: return@withContext null
            val imdbId = hit.optString("id", "")
            val title = hit.optString("l", cleaned)
            val year = hit.optString("y", "")
            val cast = hit.optString("s", "")
            val poster = hit.optJSONObject("i")?.optString("imageUrl", "") ?: ""

            var rating = ""
            var plot = ""
            var genres = ""
            runCatching {
                val pageReq = Request.Builder()
                    .url("https://www.imdb.com/title/$imdbId/")
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .build()
                SharedHttp.client.newCall(pageReq).execute().use { r ->
                    val html = r.body?.string() ?: ""
                    val ldMatch = Regex("<script type=\"application/ld\\+json\">(.*?)</script>", RegexOption.DOT_MATCHES_ALL).find(html)
                    if (ldMatch != null) {
                        val ld = JSONObject(ldMatch.groupValues[1])
                        rating = ld.optJSONObject("aggregateRating")?.optString("ratingValue", "") ?: ""
                        plot = ld.optString("description", "")
                        val gArr = ld.optJSONArray("genre")
                        if (gArr != null) {
                            val gs = ArrayList<String>()
                            for (gi in 0 until gArr.length()) gs.add(gArr.optString(gi))
                            genres = gs.joinToString(" · ")
                        }
                    }
                }
            }

            val meta = ImdbMeta(
                imdbId = imdbId,
                title = title,
                year = year,
                rating = rating,
                genres = genres,
                cast = cast,
                plot = plot,
                posterUrl = poster
            )
            cache[key] = meta
            storage.saveImdbCache(cache)
            meta
        } catch (_: Exception) {
            null
        }
    }
}
