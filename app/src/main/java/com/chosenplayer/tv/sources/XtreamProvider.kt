package com.chosenplayer.tv.sources

import android.net.Uri
import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import com.chosenplayer.tv.epg.ChannelNormalizer
import com.chosenplayer.tv.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.InputStreamReader
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.SimpleTimeZone
import java.util.TimeZone

class XtreamProvider(
    private val serverId: String,
    rawUrl: String,
    rawUsername: String,
    rawPassword: String
) : SourceProvider {

    override val type: SourceType = SourceType.XTREAM
    override var expiryText: String = ""
        private set

    private val baseUrl: String
    private val username: String
    private val password: String
    override val providerEpgUrls: List<String>

    private val liveCatMap = LinkedHashMap<String, String>()
    private val vodCatMap = LinkedHashMap<String, String>()
    private val seriesCatMap = LinkedHashMap<String, String>()

    @Volatile private var cachedLive: List<ChannelItem> = emptyList()
    @Volatile private var cachedVod: List<VodItem>? = null
    @Volatile private var cachedSeries: List<SeriesItem>? = null

    init {
        var uTrim = rawUrl.trim().replace("\n", "").replace("\r", "")
        if (uTrim.isNotEmpty() && !uTrim.startsWith("http://", true) && !uTrim.startsWith("https://", true)) {
            uTrim = "http://$uTrim"
        }
        var parsedUser = rawUsername.trim()
        var parsedPass = rawPassword.trim()

        // If user pasted a full get.php or player_api.php link with query params, extract base + credentials safely
        val parsedUri = runCatching { Uri.parse(uTrim) }.getOrNull()
        if (parsedUri != null && !parsedUri.scheme.isNullOrBlank() && !parsedUri.authority.isNullOrBlank()) {
            if (parsedUser.isEmpty()) parsedUri.getQueryParameter("username")?.let { parsedUser = it.trim() }
            if (parsedPass.isEmpty()) parsedUri.getQueryParameter("password")?.let { parsedPass = it.trim() }
            var path = (parsedUri.path ?: "").trimEnd('/')
            for (suffix in listOf("/player_api.php", "/get.php", "/xmltv.php")) {
                if (path.endsWith(suffix, ignoreCase = true)) {
                    path = path.substring(0, path.length - suffix.length)
                }
            }
            baseUrl = "${parsedUri.scheme}://${parsedUri.authority}$path".trimEnd('/')
        } else {
            baseUrl = uTrim.trimEnd('/')
        }

        username = parsedUser
        password = parsedPass
        val uEnc = URLEncoder.encode(username, "UTF-8")
        val pEnc = URLEncoder.encode(password, "UTF-8")
        providerEpgUrls = listOf("$baseUrl/xmltv.php?username=$uEnc&password=$pEnc")
    }

    private fun apiUrl(action: String?, extra: String = ""): String {
        val uEnc = URLEncoder.encode(username, "UTF-8")
        val pEnc = URLEncoder.encode(password, "UTF-8")
        val actPart = if (action.isNullOrBlank()) "" else "&action=$action"
        return "$baseUrl/player_api.php?username=$uEnc&password=$pEnc$actPart$extra"
    }

    private fun nextStringSafe(reader: JsonReader): String {
        return when (reader.peek()) {
            JsonToken.NULL -> { reader.nextNull(); "" }
            JsonToken.STRING -> reader.nextString()
            JsonToken.NUMBER -> reader.nextString()
            JsonToken.BOOLEAN -> reader.nextBoolean().toString()
            else -> { reader.skipValue(); "" }
        }
    }

    private fun nextCategoryIdsSafe(reader: JsonReader): List<String> {
        val out = ArrayList<String>()
        when (reader.peek()) {
            JsonToken.BEGIN_ARRAY -> {
                reader.beginArray()
                while (reader.hasNext()) {
                    val v = nextStringSafe(reader).trim()
                    if (v.isNotEmpty() && v != "0") out.add(v)
                }
                reader.endArray()
            }
            JsonToken.STRING, JsonToken.NUMBER -> {
                val v = nextStringSafe(reader).trim()
                if (v.isNotEmpty() && v != "0") out.add(v)
            }
            else -> reader.skipValue()
        }
        return out
    }

    private suspend fun <T> streamJsonArray(url: String, client: OkHttpClient = SharedHttp.longReadClient, parseItem: (JsonReader) -> T?): List<T> =
        withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "VLC/3.0.20 LibVLC/3.0.20")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                val body = resp.body ?: return@use emptyList()
                val reader = JsonReader(InputStreamReader(body.byteStream(), Charsets.UTF_8))
                reader.isLenient = true
                val out = ArrayList<T>()
                try {
                    if (reader.peek() != JsonToken.BEGIN_ARRAY) return@use emptyList()
                    reader.beginArray()
                    while (reader.hasNext()) {
                        if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                            parseItem(reader)?.let { out.add(it) }
                        } else {
                            reader.skipValue()
                        }
                    }
                    reader.endArray()
                } catch (_: Exception) {
                } finally {
                    runCatching { reader.close() }
                }
                out
            }
        }

    private suspend fun getTextFastArchive(url: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "VLC/3.0.20 LibVLC/3.0.20")
            .build()
        SharedHttp.archiveIndexClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            resp.body?.string() ?: ""
        }
    }

    private suspend fun getText(url: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "VLC/3.0.20 LibVLC/3.0.20")
            .build()
        SharedHttp.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            resp.body?.string() ?: ""
        }
    }

    override suspend fun readAccount(): AccountInfo? {
        val info = JSONObject(getText(apiUrl(null)).trim()).optJSONObject("user_info") ?: return null
        val max = info.optString("max_connections").trim().toIntOrNull()?.takeIf { it > 0 }
        val active = info.optString("active_cons").trim().toIntOrNull()?.takeIf { max != null && it >= 0 }
        return AccountInfo(info.optString("status").takeIf { it != "null" } ?: "", active, max.takeIf { active != null })
    }

    // The archive is asked for by the clock on the wall of the server, and not by the time of the world
    @Volatile private var serverZone: TimeZone? = null

    /** The clock comes with the answer to the login. A server that was not asked yet, or does not tell, is taken as UTC. */
    internal suspend fun learnClock() {
        if (serverZone != null) return
        try {
            readClock(JSONObject(getTextFastArchive(apiUrl(null)).trim()))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private fun readClock(login: JSONObject) {
        serverZone = login.optJSONObject("server_info")?.let { zoneOf(it.optString("timezone"), it.optString("time_now"), it.optLong("timestamp_now")) } ?: TimeZone.getTimeZone("UTC")
    }

    internal fun isAccount(user: String, pass: String): Boolean = user == username && pass == password

    /** For a list of channels that came from this server as M3U: how many hours are kept, by the id of the channel. Throws when it does not answer. */
    internal suspend fun readArchiveHours(): Map<String, Int> {
        readClock(JSONObject(getTextFastArchive(apiUrl(null)).trim()))
        return loadLiveStreamsForUrl(apiUrl("get_live_streams"), client = SharedHttp.archiveIndexClient).filter { it.hasArchive }.associate { it.id to it.archiveHours }
    }

    override suspend fun connect(onProgress: (String) -> Unit) {
        if (baseUrl.isBlank() || (!baseUrl.startsWith("http://", true) && !baseUrl.startsWith("https://", true))) {
            throw IllegalArgumentException("Invalid Xtream server URL")
        }
        if (username.isBlank() || password.isBlank()) {
            throw IllegalArgumentException("Username and password are required")
        }

        onProgress("Authenticating Xtream...")
        val body = getText(apiUrl(null)).trim()
        if (!body.startsWith("{")) throw IllegalStateException("Server did not return valid Xtream JSON")
        val root = JSONObject(body)
        val userInfo = root.optJSONObject("user_info")
            ?: throw IllegalStateException("Xtream authentication failed")
        val status = userInfo.optString("status", "")
        if (status.isNotEmpty() && !status.equals("Active", ignoreCase = true)) {
            throw IllegalStateException("Account status: $status")
        }
        readClock(root)
        val expSec = userInfo.optString("exp_date", "").toLongOrNull() ?: 0L
        if (expSec > 0L) {
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            expiryText = fmt.format(Date(expSec * 1000L))
        }

        onProgress("Loading categories...")
        getCategories("live")

        onProgress("Loading live channels...")
        cachedLive = loadAllLiveStreams()
    }

    override suspend fun getCategories(mediaType: String): List<CategoryInfo> {
        val action = when (mediaType) {
            "vod" -> "get_vod_categories"
            "series" -> "get_series_categories"
            else -> "get_live_categories"
        }
        val map = LinkedHashMap<String, String>()
        val list = streamJsonArray(apiUrl(action)) { r ->
            var id = ""
            var name = ""
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "category_id" -> id = nextStringSafe(r).trim()
                    "category_name" -> name = nextStringSafe(r).trim()
                    else -> r.skipValue()
                }
            }
            r.endObject()
            if (id.isNotEmpty()) {
                val finalName = name.ifEmpty { "Category $id" }
                map[id] = finalName
                CategoryInfo(id = id, name = finalName, mediaType = mediaType)
            } else null
        }
        when (mediaType) {
            "vod" -> { vodCatMap.clear(); vodCatMap.putAll(map) }
            "series" -> { seriesCatMap.clear(); seriesCatMap.putAll(map) }
            else -> { liveCatMap.clear(); liveCatMap.putAll(map) }
        }
        return list
    }

    private suspend fun loadLiveStreamsForUrl(
        url: String, fallbackCatId: String = "", client: OkHttpClient = SharedHttp.longReadClient
    ): List<ChannelItem> {
        val uEnc = URLEncoder.encode(username, "UTF-8")
        val pEnc = URLEncoder.encode(password, "UTF-8")
        return streamJsonArray(url, client) { r ->
            var id = ""
            var name = ""
            var catId = ""
            var catIds: List<String> = emptyList()
            var epgId = ""
            var logo = ""
            var tvArchive = 0
            var archiveDays = 0
            var streamType = ""
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "stream_id" -> id = nextStringSafe(r).trim()
                    "name" -> name = nextStringSafe(r).trim()
                    "category_id" -> catId = nextStringSafe(r).trim()
                    "category_ids" -> catIds = nextCategoryIdsSafe(r)
                    "epg_channel_id" -> epgId = nextStringSafe(r).trim()
                    "stream_icon" -> logo = nextStringSafe(r).trim()
                    "tv_archive" -> tvArchive = nextStringSafe(r).toIntOrNull() ?: 0
                    "tv_archive_duration" -> archiveDays = nextStringSafe(r).toIntOrNull() ?: 0
                    "stream_type" -> streamType = nextStringSafe(r).trim()
                    else -> r.skipValue()
                }
            }
            r.endObject()
            if (id.isEmpty()) return@streamJsonArray null
            val allCats = LinkedHashSet<String>()
            if (catId.isNotEmpty() && catId != "0") allCats.add(catId)
            allCats.addAll(catIds)
            if (fallbackCatId.isNotEmpty() && fallbackCatId != "*") allCats.add(fallbackCatId)
            val primaryCat = allCats.firstOrNull() ?: catId.ifBlank { fallbackCatId }
            val finalName = name.ifBlank { "Channel $id" }
            val catName = liveCatMap[primaryCat] ?: allCats.firstNotNullOfOrNull { liveCatMap[it] } ?: ""
            val isRadio = streamType.contains("radio", ignoreCase = true) ||
                catName.contains("radio", ignoreCase = true) ||
                catName.contains("רדיו")
            val hasArchive = tvArchive == 1 || archiveDays > 0
            ChannelItem(
                serverId = serverId,
                id = id,
                name = finalName,
                categoryId = primaryCat,
                categoryIds = allCats.toList(),
                categoryName = catName,
                logoUrl = logo,
                streamUrl = "$baseUrl/live/$uEnc/$pEnc/$id.ts",
                tvgId = epgId,
                tvgName = finalName,
                countryHint = ChannelNormalizer.detectCountry(finalName, catName, epgId),
                isSports = !isRadio && ChannelNormalizer.isSportsChannel(finalName, catName),
                isRadio = isRadio,
                hasArchive = hasArchive,
                archiveHours = if (hasArchive) (if (archiveDays > 0) archiveDays * 24 else 72) else 0
            )
        }
    }

    private suspend fun loadAllLiveStreams(): List<ChannelItem> = loadLiveStreamsForUrl(apiUrl("get_live_streams"))

    override suspend fun getLiveChannels(categoryId: String): List<ChannelItem> {
        if (cachedLive.isEmpty()) cachedLive = loadAllLiveStreams()
        if (categoryId.isBlank() || categoryId == "*") return cachedLive
        val filtered = cachedLive.filter { it.categoryId == categoryId || categoryId in it.categoryIds }
        if (filtered.isNotEmpty()) return filtered
        // On-demand per-category fallback for huge Xtream servers (e.g. line.bure.online) where bulk list was partial or category_id differed
        val fetched = runCatching {
            loadLiveStreamsForUrl(apiUrl("get_live_streams", "&category_id=${URLEncoder.encode(categoryId, "UTF-8")}"), fallbackCatId = categoryId)
        }.getOrDefault(emptyList())
        if (fetched.isNotEmpty()) {
            val existingById = cachedLive.associateBy { it.id }.toMutableMap()
            for (ch in fetched) {
                val prev = existingById[ch.id]
                if (prev == null) {
                    existingById[ch.id] = ch
                } else {
                    val mergedCats = (prev.categoryIds + prev.categoryId + ch.categoryIds + categoryId).filter { it.isNotBlank() }.distinct()
                    existingById[ch.id] = prev.copy(categoryIds = mergedCats)
                }
            }
            cachedLive = existingById.values.toList()
        }
        return fetched
    }

    private suspend fun ensureVodCache(): List<VodItem> {
        cachedVod?.let { return it }
        if (vodCatMap.isEmpty()) runCatching { getCategories("vod") }
        val uEnc = URLEncoder.encode(username, "UTF-8")
        val pEnc = URLEncoder.encode(password, "UTF-8")
        val list = streamJsonArray(apiUrl("get_vod_streams")) { r ->
            var id = ""
            var name = ""
            var oName = ""
            var title = ""
            var catId = ""
            var ext = "mp4"
            var poster = ""
            var rating = ""
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "stream_id" -> id = nextStringSafe(r).trim()
                    "name" -> name = nextStringSafe(r).trim()
                    "o_name" -> oName = nextStringSafe(r).trim()
                    "title" -> title = nextStringSafe(r).trim()
                    "category_id" -> catId = nextStringSafe(r).trim()
                    "container_extension" -> ext = nextStringSafe(r).trim().trimStart('.').ifBlank { "mp4" }
                    "stream_icon" -> poster = nextStringSafe(r).trim()
                    "rating" -> rating = nextStringSafe(r).trim()
                    else -> r.skipValue()
                }
            }
            r.endObject()
            if (id.isEmpty()) return@streamJsonArray null
            val displayName = SharedHttp.pickCleanTitle(name, oName, title, fallback = "Movie #$id")
            VodItem(
                serverId = serverId,
                id = id,
                name = displayName,
                originalName = SharedHttp.pickCleanTitle(oName, title, fallback = displayName),
                categoryId = catId,
                categoryName = vodCatMap[catId] ?: "",
                posterUrl = poster,
                rating = rating,
                streamUrl = "$baseUrl/movie/$uEnc/$pEnc/$id.$ext",
                containerExtension = ext
            )
        }
        cachedVod = list
        return list
    }

    private suspend fun ensureSeriesCache(): List<SeriesItem> {
        cachedSeries?.let { return it }
        if (seriesCatMap.isEmpty()) runCatching { getCategories("series") }
        val list = streamJsonArray(apiUrl("get_series")) { r ->
            var id = ""
            var name = ""
            var oName = ""
            var title = ""
            var catId = ""
            var cover = ""
            var year = ""
            var rating = ""
            var plot = ""
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "series_id" -> id = nextStringSafe(r).trim()
                    "id", "stream_id" -> if (id.isEmpty()) id = nextStringSafe(r).trim()
                    "name" -> name = nextStringSafe(r).trim()
                    "o_name" -> oName = nextStringSafe(r).trim()
                    "title" -> title = nextStringSafe(r).trim()
                    "category_id" -> catId = nextStringSafe(r).trim()
                    "cover" -> cover = nextStringSafe(r).trim()
                    "releaseDate" -> year = nextStringSafe(r).trim().take(4)
                    "rating" -> rating = nextStringSafe(r).trim()
                    "plot" -> plot = nextStringSafe(r).trim()
                    else -> r.skipValue()
                }
            }
            r.endObject()
            if (id.isEmpty()) return@streamJsonArray null
            val displayName = SharedHttp.pickCleanTitle(name, oName, title, fallback = "Series #$id")
            SeriesItem(
                serverId = serverId,
                id = id,
                name = displayName,
                originalName = SharedHttp.pickCleanTitle(oName, title, fallback = displayName),
                categoryId = catId,
                categoryName = seriesCatMap[catId] ?: "",
                posterUrl = cover,
                year = year,
                rating = rating,
                description = plot
            )
        }
        cachedSeries = list
        return list
    }

    override suspend fun getVodItems(categoryId: String, page: Int): Pair<List<VodItem>, Boolean> {
        val all = ensureVodCache()
        val scoped = if (categoryId.isBlank() || categoryId == "*") all else all.filter { it.categoryId == categoryId }
        val pageSize = 80
        val start = ((page - 1).coerceAtLeast(0)) * pageSize
        if (start >= scoped.size) return emptyList<VodItem>() to false
        val end = (start + pageSize).coerceAtMost(scoped.size)
        return scoped.subList(start, end) to (end < scoped.size)
    }

    override suspend fun getSeriesItems(categoryId: String, page: Int): Pair<List<SeriesItem>, Boolean> {
        val all = ensureSeriesCache()
        val scoped = if (categoryId.isBlank() || categoryId == "*") all else all.filter { it.categoryId == categoryId }
        val pageSize = 80
        val start = ((page - 1).coerceAtLeast(0)) * pageSize
        if (start >= scoped.size) return emptyList<SeriesItem>() to false
        val end = (start + pageSize).coerceAtMost(scoped.size)
        return scoped.subList(start, end) to (end < scoped.size)
    }

    private fun relevanceRank(name: String, origName: String, qLower: String): Int {
        val n = name.lowercase(Locale.ROOT)
        val o = origName.lowercase(Locale.ROOT)
        return when {
            n == qLower || o == qLower -> 0
            n.startsWith(qLower) || o.startsWith(qLower) -> 1
            n.contains(qLower) || o.contains(qLower) -> 2
            else -> 3
        }
    }

    override suspend fun searchVod(query: String): List<VodItem> {
        val qLower = query.trim().lowercase(Locale.ROOT)
        val tokens = qLower.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        return ensureVodCache().filter { item ->
            val hay = "${item.name} ${item.originalName}".lowercase(Locale.ROOT)
            tokens.all { hay.contains(it) }
        }.sortedWith(compareBy<VodItem> { relevanceRank(it.name, it.originalName, qLower) }.thenBy { it.name.lowercase(Locale.ROOT) })
            .take(150)
    }

    override suspend fun searchSeries(query: String): List<SeriesItem> {
        val qLower = query.trim().lowercase(Locale.ROOT)
        val tokens = qLower.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        return ensureSeriesCache().filter { item ->
            val hay = "${item.name} ${item.originalName}".lowercase(Locale.ROOT)
            tokens.all { hay.contains(it) }
        }.sortedWith(compareBy<SeriesItem> { relevanceRank(it.name, it.originalName, qLower) }.thenBy { it.name.lowercase(Locale.ROOT) })
            .take(150)
    }

    private val seriesInfoCache = HashMap<String, JSONObject>()

    private suspend fun getTextWithUa(url: String, ua: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", ua)
            .build()
        SharedHttp.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            resp.body?.string() ?: ""
        }
    }

    private suspend fun getSeriesInfoJson(seriesId: String): JSONObject? {
        seriesInfoCache[seriesId]?.let { return it }
        val url = apiUrl("get_series_info", "&series_id=$seriesId")
        val uas = listOf(
            "VLC/3.0.20 LibVLC/3.0.20",
            "IPTVSmartersPro",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        )
        for (ua in uas) {
            var raw = runCatching { getTextWithUa(url, ua) }.getOrDefault("")
                .trim().trimStart('\uFEFF').trim()
            val firstBrace = raw.indexOf('{')
            val lastBrace = raw.lastIndexOf('}')
            if (firstBrace >= 0 && lastBrace > firstBrace) {
                raw = raw.substring(firstBrace, lastBrace + 1)
                val obj = runCatching { JSONObject(raw) }.getOrNull()
                if (obj != null && (obj.has("episodes") || obj.has("seasons") || obj.has("info"))) {
                    seriesInfoCache[seriesId] = obj
                    return obj
                }
            }
        }
        return null
    }

    private fun extractEpisodeObjects(container: Any?): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        when (container) {
            is org.json.JSONArray -> {
                for (i in 0 until container.length()) {
                    container.optJSONObject(i)?.let { out.add(it) }
                }
            }
            is JSONObject -> {
                val keys = container.keys()
                while (keys.hasNext()) {
                    container.optJSONObject(keys.next())?.let { out.add(it) }
                }
            }
        }
        return out
    }

    private fun parseXtreamEpisodeObjects(seriesId: String, seasonNum: Int, objs: List<JSONObject>): List<EpisodeItem> {
        val uEnc = URLEncoder.encode(username, "UTF-8")
        val pEnc = URLEncoder.encode(password, "UTF-8")
        val list = ArrayList<EpisodeItem>(objs.size)
        objs.forEachIndexed { i, e ->
            val epId = e.optString("id", e.optString("stream_id", "")).trim()
            if (epId.isEmpty()) return@forEachIndexed
            val epNum = e.optString("episode_num", e.optString("episode", "")).toIntOrNull() ?: (i + 1)
            val title = SharedHttp.pickCleanTitle(e.optString("title", ""), e.optString("name", ""), fallback = "Episode $epNum")
            val ext = e.optString("container_extension", "mp4").trim().trimStart('.').ifBlank { "mp4" }
            val directSrc = e.optString("direct_source", "").trim()
            val url = if (directSrc.startsWith("http://", true) || directSrc.startsWith("https://", true)) directSrc
            else "$baseUrl/series/$uEnc/$pEnc/$epId.$ext"
            list.add(
                EpisodeItem(
                    serverId = serverId,
                    seriesId = seriesId,
                    seasonNumber = seasonNum,
                    seasonId = seasonNum.toString(),
                    episodeNumber = epNum,
                    id = epId,
                    title = title,
                    streamUrl = url,
                    containerExtension = ext
                )
            )
        }
        return list.sortedBy { it.episodeNumber }
    }

    override suspend fun getSeasons(series: SeriesItem): List<SeasonItem> {
        val obj = getSeriesInfoJson(series.id) ?: return emptyList()
        val list = ArrayList<SeasonItem>()
        val epsRaw = obj.opt("episodes")
        if (epsRaw is JSONObject) {
            val keys = epsRaw.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val num = Regex("\\d+").find(k)?.value?.toIntOrNull() ?: (list.size + 1)
                val epObjs = extractEpisodeObjects(epsRaw.opt(k))
                val eps = parseXtreamEpisodeObjects(series.id, num, epObjs)
                if (eps.isNotEmpty()) {
                    list.add(SeasonItem(id = k, seasonNumber = num, name = "Season $num (${eps.size})", preloadedEpisodes = eps))
                }
            }
        } else if (epsRaw is org.json.JSONArray) {
            val flatBySeason = LinkedHashMap<Int, ArrayList<JSONObject>>()
            for (i in 0 until epsRaw.length()) {
                val elem = epsRaw.opt(i) ?: continue
                if (elem is org.json.JSONArray) {
                    val num = i + 1
                    val eps = parseXtreamEpisodeObjects(series.id, num, extractEpisodeObjects(elem))
                    if (eps.isNotEmpty()) {
                        list.add(SeasonItem(id = num.toString(), seasonNumber = num, name = "Season $num (${eps.size})", preloadedEpisodes = eps))
                    }
                } else if (elem is JSONObject) {
                    if (elem.has("id") || elem.has("stream_id")) {
                        val sNum = elem.optString("season", elem.optString("season_num", "1")).toIntOrNull()?.coerceAtLeast(1) ?: 1
                        flatBySeason.getOrPut(sNum) { ArrayList() }.add(elem)
                    } else {
                        val num = i + 1
                        val eps = parseXtreamEpisodeObjects(series.id, num, extractEpisodeObjects(elem))
                        if (eps.isNotEmpty()) {
                            list.add(SeasonItem(id = num.toString(), seasonNumber = num, name = "Season $num (${eps.size})", preloadedEpisodes = eps))
                        }
                    }
                }
            }
            for ((sNum, epObjs) in flatBySeason) {
                val eps = parseXtreamEpisodeObjects(series.id, sNum, epObjs)
                if (eps.isNotEmpty()) {
                    list.add(SeasonItem(id = sNum.toString(), seasonNumber = sNum, name = "Season $sNum (${eps.size})", preloadedEpisodes = eps))
                }
            }
        }
        return list.sortedBy { it.seasonNumber }
    }

    override suspend fun getEpisodes(series: SeriesItem, season: SeasonItem): List<EpisodeItem> {
        return season.preloadedEpisodes
    }

    override suspend fun getRadioChannels(): List<ChannelItem> {
        val out = ArrayList<ChannelItem>()
        val seen = HashSet<String>()

        // 1. Radio streams already labeled inside get_live_streams
        for (ch in cachedLive) {
            if (ch.isRadio && seen.add(ch.id)) {
                val grp = ch.categoryName.ifBlank { ch.countryHint.ifBlank { "Radio" } }
                out.add(ch.copy(categoryId = grp, categoryName = grp, isRadio = true))
            }
        }

        // 2. Also query dedicated get_radio_streams if supported by panel
        val uEnc = URLEncoder.encode(username, "UTF-8")
        val pEnc = URLEncoder.encode(password, "UTF-8")
        val extra = runCatching {
            streamJsonArray(apiUrl("get_radio_streams")) { r ->
                var id = ""
                var name = ""
                var catId = ""
                var logo = ""
                r.beginObject()
                while (r.hasNext()) {
                    when (r.nextName()) {
                        "stream_id" -> id = nextStringSafe(r).trim()
                        "name" -> name = nextStringSafe(r).trim()
                        "category_id" -> catId = nextStringSafe(r).trim()
                        "stream_icon" -> logo = nextStringSafe(r).trim()
                        else -> r.skipValue()
                    }
                }
                r.endObject()
                if (id.isEmpty()) return@streamJsonArray null
                val finalName = name.ifBlank { "Radio $id" }
                val country = ChannelNormalizer.detectCountry(finalName, liveCatMap[catId] ?: "", "")
                val grp = (liveCatMap[catId] ?: "").ifBlank { country.ifBlank { "Radio" } }
                ChannelItem(
                    serverId = serverId,
                    id = id,
                    name = finalName,
                    categoryId = grp,
                    categoryName = grp,
                    logoUrl = logo,
                    streamUrl = "$baseUrl/live/$uEnc/$pEnc/$id.ts",
                    tvgName = finalName,
                    countryHint = country,
                    isRadio = true
                )
            }
        }.getOrDefault(emptyList())

        for (ch in extra) {
            if (seen.add(ch.id)) out.add(ch)
        }
        return out
    }

    override suspend fun resolveLiveUrl(channel: ChannelItem): Pair<String, Map<String, String>> =
        channel.streamUrl to emptyMap()

    override suspend fun resolveVodUrl(item: VodItem): Pair<String, Map<String, String>> =
        item.streamUrl to emptyMap()

    override suspend fun resolveEpisodeUrl(episode: EpisodeItem): Pair<String, Map<String, String>> =
        episode.streamUrl to emptyMap()

    override suspend fun fetchChannelShortEpg(channel: ChannelItem): List<EpgProgram> =
        parseXtreamEpgAction("get_short_epg", "&stream_id=${channel.id}&limit=14")

    override val tellsPast: Boolean get() = true

    override suspend fun fetchPast(channel: ChannelItem, sinceMs: Long): Map<String, List<EpgProgram>> {
        val now = System.currentTimeMillis()
        val answer = getTextFastArchive(apiUrl("get_simple_data_table", "&stream_id=${channel.id}"))
        return mapOf(channel.id to parseEpgListings(answer, now))
    }

    override suspend fun fetchCatchupPrograms(channel: ChannelItem): List<EpgProgram> {
        val all = parseXtreamEpgAction("get_simple_data_table", "&stream_id=${channel.id}")
        val now = System.currentTimeMillis()
        return all.filter { it.endUtcMs <= now }.sortedByDescending { it.startUtcMs }
    }

    private suspend fun parseXtreamEpgAction(action: String, extra: String): List<EpgProgram> {
        return try {
            parseEpgListings(getText(apiUrl(action, extra)))
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseEpgListings(raw: String, startedBeforeMs: Long = Long.MAX_VALUE): List<EpgProgram> {
        val arr = JSONObject(raw).optJSONArray("epg_listings") ?: return emptyList()
        val out = ArrayList<EpgProgram>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val startTs = o.optString("start_timestamp", "").toLongOrNull()?.times(1000L) ?: continue
            val stopTs = o.optString("stop_timestamp", "").toLongOrNull()?.times(1000L) ?: continue
            if (startTs > startedBeforeMs) continue
            val title = decodeBase64Safe(o.optString("title", ""))
            val desc = decodeBase64Safe(o.optString("description", ""))
            if (title.isNotEmpty() && stopTs > startTs) {
                out.add(EpgProgram(startTs, stopTs, title, desc, "", "Provider"))
            }
        }
        return out.sortedBy { it.startUtcMs }
    }

    override suspend fun resolveCatchupUrl(channel: ChannelItem, program: EpgProgram): Pair<String, Map<String, String>>? {
        if (!channel.hasArchive) return null
        val mins = ((program.endUtcMs - program.startUtcMs) / 60000L).coerceAtLeast(10L)
        val fmt = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply {
            timeZone = serverZone ?: TimeZone.getTimeZone("UTC")
        }
        val startStr = fmt.format(Date(program.startUtcMs))
        val url = "$baseUrl/timeshift/${URLEncoder.encode(username, "UTF-8")}/${URLEncoder.encode(password, "UTF-8")}/$mins/$startStr/${channel.id}.ts"
        return url to emptyMap()
    }

    private fun decodeBase64Safe(raw: String): String {
        if (raw.isBlank()) return ""
        return try {
            String(Base64.decode(raw, Base64.DEFAULT), Charsets.UTF_8).trim()
        } catch (_: Exception) {
            raw.trim()
        }
    }

    internal companion object {
        private const val QUARTER_MS = 15 * 60_000L

        /** [timeNow] is the clock of the server at [timestampSec]. When the two do not fit the name of the zone, the clock is right. */
        fun zoneOf(name: String, timeNow: String, timestampSec: Long): TimeZone? {
            val named = name.trim().takeIf { it.isNotEmpty() && it in TimeZone.getAvailableIDs() }?.let { TimeZone.getTimeZone(it) }
            val clock = runCatching {
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(timeNow.trim())!!.time
            }.getOrNull()
            if (clock == null || timestampSec <= 0L) return named
            val offset = Math.round((clock - timestampSec * 1000L) / QUARTER_MS.toDouble()) * QUARTER_MS
            if (offset !in -14 * 3_600_000L..14 * 3_600_000L) return named
            if (named != null && named.getOffset(timestampSec * 1000L).toLong() == offset) return named
            return SimpleTimeZone(offset.toInt(), "server")
        }
    }
}
