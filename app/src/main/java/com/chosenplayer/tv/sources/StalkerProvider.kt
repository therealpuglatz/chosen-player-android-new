package com.chosenplayer.tv.sources

import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import java.io.IOException
import java.io.InputStreamReader
import java.io.InterruptedIOException

import com.chosenplayer.tv.epg.ChannelNormalizer
import com.chosenplayer.tv.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger

class StalkerProvider(
    private val serverId: String,
    rawUrl: String,
    rawMac: String
) : SourceProvider {

    override val type: SourceType = SourceType.STALKER
    override var expiryText: String = ""
        private set
    override val providerEpgUrls: List<String> = emptyList()

    private var endpointUrl: String = normalizeEndpoint(rawUrl)
    private val mac: String = normalizeMacAddress(rawMac)
    private var token: String = ""
    private var handshakeRandom: String = ""
    private val cookieMap = LinkedHashMap<String, String>()

    private val genreMap = LinkedHashMap<String, String>()
    private val vodCatMap = LinkedHashMap<String, String>()
    private val seriesCatMap = LinkedHashMap<String, String>()
    @Volatile private var cachedLive: List<ChannelItem> = emptyList()
    private val knownVod = LinkedHashMap<String, VodItem>()
    private val knownSeries = LinkedHashMap<String, SeriesItem>()
    private val knownSeriesInlineEpisodes = LinkedHashMap<String, List<EpisodeItem>>()
    @Volatile private var seriesUsesVodModule: Boolean = false
    @Volatile private var lastDiagError: String = ""

    // Ministra 5 lists the files of every movie and episode. A number of a movie is then never a number of a file:
    // asking for it brings nothing, or somebody else's file
    @Volatile private var portalListsFiles: Boolean = false
    // Older portals want the address that is written in the list instead of the number of the file
    @Volatile private var fileNumbersRefused: Boolean = false
    @Volatile private var lastLinkError: String = ""
    // The portal never answers these, and every question costs the viewer many seconds
    private val unansweredCmds: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())
    private val recipeLock = Any()
    private var learnedVodVariant: Int = -1
    private var learnedEpVariant: Int = -1
    private var learnedEpModule: String = ""
    private var learnedVodUsesFileLookup: Boolean = false
    private var learnedEpUsesFileLookup: Boolean = false
    private var preferredSavedEndpoint: String = ""
    private var consecutiveVodFailures: Int = 0
    @Volatile var onRecipeChanged: ((ServerRecipe) -> Unit)? = null

    fun applySavedRecipe(recipe: ServerRecipe?) {
        if (recipe == null) return
        synchronized(recipeLock) {
            if (recipe.consecutiveFailures >= 2) return
            if (recipe.resolvedEndpoint.isNotBlank()) preferredSavedEndpoint = recipe.resolvedEndpoint.trim()
            seriesUsesVodModule = recipe.seriesUsesVodModule
            learnedVodVariant = recipe.vodVariant
            learnedVodUsesFileLookup = recipe.vodUsesFileLookup
            learnedEpVariant = recipe.epVariant
            learnedEpModule = recipe.epModule
            learnedEpUsesFileLookup = recipe.epUsesFileLookup
            consecutiveVodFailures = recipe.consecutiveFailures
        }
    }

    fun exportRecipe(): ServerRecipe = synchronized(recipeLock) {
        ServerRecipe(
            serverId = serverId,
            resolvedEndpoint = endpointUrl,
            seriesUsesVodModule = seriesUsesVodModule,
            vodVariant = learnedVodVariant,
            vodUsesFileLookup = learnedVodUsesFileLookup,
            epVariant = learnedEpVariant,
            epModule = learnedEpModule,
            epUsesFileLookup = learnedEpUsesFileLookup,
            consecutiveFailures = consecutiveVodFailures,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    private fun notifyRecipeChanged() {
        val cb = onRecipeChanged ?: return
        runCatching { cb(exportRecipe()) }
    }

    private fun recordRecipeSuccess() {
        synchronized(recipeLock) { consecutiveVodFailures = 0 }
        notifyRecipeChanged()
    }

    fun recordRecipeFailureAndSelfHeal() {
        synchronized(recipeLock) {
            consecutiveVodFailures++
            if (consecutiveVodFailures >= 2) {
                learnedVodVariant = -1
                learnedEpVariant = -1
                learnedEpModule = ""
                learnedVodUsesFileLookup = false
                learnedEpUsesFileLookup = false
                consecutiveVodFailures = 0
            }
        }
        notifyRecipeChanged()
    }

    companion object {
        private const val MAG_UA = "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 MAG250 stbapp ver: 4 rev: 1812"

        fun normalizeEndpoint(input: String): String {
            var trimmed = input.trim()
            if (!trimmed.startsWith("http://", true) && !trimmed.startsWith("https://", true)) {
                trimmed = "http://$trimmed"
            }
            val uri = URI(trimmed)
            val origin = "${uri.scheme}://${uri.authority}"
            var path = (uri.path ?: "").trimEnd('/')
            if (path.endsWith("/c", ignoreCase = true)) {
                path = path.substring(0, path.length - 2)
            }
            if (!path.endsWith(".php", ignoreCase = true)) {
                path += "/portal.php"
            }
            return origin + path
        }

        fun probeRoutes(input: String): List<String> {
            val first = normalizeEndpoint(input)
            val uri = URI(first)
            val origin = "${uri.scheme}://${uri.authority}"
            var basePath = uri.path.substringBeforeLast('/', "")
            if (basePath.endsWith("/server", ignoreCase = true)) {
                basePath = basePath.substring(0, basePath.length - 7)
            }
            val list = LinkedHashSet<String>()
            list.add(first)
            for (root in listOf(basePath, "", "/stalker_portal", "/ministra")) {
                for (script in listOf("/portal.php", "/server/load.php")) {
                    list.add(origin + root + script)
                }
            }
            return list.toList()
        }

        fun normalizeMacAddress(raw: String): String {
            val cleaned = raw.trim().replace("-", ":").replace(" ", "").lowercase(Locale.ROOT)
            if (cleaned.length == 12 && cleaned.all { it in '0'..'9' || it in 'a'..'f' }) {
                return cleaned.chunked(2).joinToString(":")
            }
            return cleaned
        }

        private fun encodeQuery(value: String): String =
            URLEncoder.encode(value, "UTF-8").replace("+", "%20")

        private fun hexHash(algo: String, input: String): String {
            val bytes = MessageDigest.getInstance(algo).digest(input.toByteArray(Charsets.UTF_8))
            return bytes.joinToString("") { "%02X".format(it) }
        }
    }

    private fun computePortalReferer(): String {
        var dir = endpointUrl.substringBeforeLast('/', "")
        if (endpointUrl.endsWith("/server/load.php", ignoreCase = true)) {
            dir = dir.substringBeforeLast('/', dir)
        }
        return if (dir.startsWith("http", ignoreCase = true)) "$dir/c/" else ""
    }

    private fun buildHeaders(): Map<String, String> {
        val macEnc = encodeQuery(mac)
        val mergedCookies = LinkedHashMap<String, String>()
        mergedCookies["mac"] = macEnc
        mergedCookies["stb_lang"] = "en"
        mergedCookies["timezone"] = "UTC"
        synchronized(cookieMap) {
            for ((k, v) in cookieMap) {
                if (k.equals("mac", true)) continue
                mergedCookies[k] = v
            }
        }
        val cookies = mergedCookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        val map = LinkedHashMap<String, String>()
        map["User-Agent"] = MAG_UA
        map["X-User-Agent"] = "Model: MAG250; Link: Ethernet"
        val ref = computePortalReferer()
        if (ref.isNotEmpty()) map["Referer"] = ref
        map["Cookie"] = cookies
        if (token.isNotEmpty()) map["Authorization"] = "Bearer $token"
        return map
    }

    private fun buildStreamHeaders(): Map<String, String> {
        // Include portal Referer/Cookie/Authorization so ChosenExoPlayer's retry ladder can use them if CDN demands portal auth
        return buildHeaders()
    }

    private fun buildApiUrl(type: String, action: String, vararg params: Pair<String, String>): String {
        val sb = StringBuilder(endpointUrl)
        sb.append(if (endpointUrl.contains('?')) '&' else '?')
        sb.append("type=").append(encodeQuery(type))
        sb.append("&action=").append(encodeQuery(action))
        sb.append("&JsHttpRequest=1-xml")
        for ((k, v) in params) {
            sb.append('&').append(encodeQuery(k)).append('=').append(encodeQuery(v))
        }
        return sb.toString()
    }

    private fun absorbSetCookies(setCookies: List<String>) {
        if (setCookies.isEmpty()) return
        synchronized(cookieMap) {
            for (sc in setCookies) {
                val pair = sc.substringBefore(';').trim()
                val eq = pair.indexOf('=')
                if (eq > 0) {
                    val ck = pair.substring(0, eq).trim()
                    val cv = pair.substring(eq + 1).trim()
                    if (ck.isNotEmpty() && !cv.equals("deleted", true)) {
                        cookieMap[ck] = cv
                    }
                }
            }
        }
    }

    private suspend fun callJs(type: String, action: String, vararg params: Pair<String, String>): Any? =
        callJsWithClient(
            if (action == "get_all_channels") SharedHttp.noRedirectLongClient else SharedHttp.noRedirectClient,
            type,
            action,
            *params
        )

    private suspend fun callJsFast(type: String, action: String, vararg params: Pair<String, String>): Any? =
        callJsWithClient(SharedHttp.noRedirectFastClient, type, action, *params)

    private suspend fun callJsArchiveFast(type: String, action: String, vararg params: Pair<String, String>): Any? =
        callJsWithClient(SharedHttp.noRedirectArchiveClient, type, action, *params)

    private suspend fun callJsWithClient(
        httpClient: okhttp3.OkHttpClient,
        type: String,
        action: String,
        vararg params: Pair<String, String>
    ): Any? =
        withContext(Dispatchers.IO) {
            val reqBuilder = Request.Builder().url(buildApiUrl(type, action, *params))
            for ((k, v) in buildHeaders()) reqBuilder.header(k, v)
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                absorbSetCookies(resp.headers("Set-Cookie"))
                if (resp.code >= 300) {
                    lastDiagError = "HTTP ${resp.code} on $action"
                    throw IllegalStateException("Portal HTTP ${resp.code} ($action)")
                }
                var body = resp.body?.string()?.trim()?.trimStart('\uFEFF')?.trim() ?: ""
                if (body.isEmpty()) return@use null
                if (Regex("^(authorization failed|authentication failed|access denied|unauthorized|forbidden)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)) {
                    lastDiagError = body.take(48)
                    throw IllegalStateException("Device rejected by portal ($lastDiagError)")
                }
                val firstObj = body.indexOf('{')
                val firstArr = body.indexOf('[')
                val startIdx = when {
                    firstObj >= 0 && (firstArr < 0 || firstObj < firstArr) -> firstObj
                    firstArr >= 0 -> firstArr
                    else -> -1
                }
                if (startIdx >= 0) {
                    val closeChar = if (body[startIdx] == '[') ']' else '}'
                    val endIdx = body.lastIndexOf(closeChar)
                    if (endIdx > startIdx) body = body.substring(startIdx, endIdx + 1)
                }
                val parsed = runCatching { JSONTokener(body).nextValue() }.getOrNull() ?: return@use null
                if (parsed is JSONObject) {
                    val jsVal = if (parsed.has("js")) parsed.opt("js") else parsed
                    if (action == "handshake" && jsVal is JSONObject && !jsVal.has("token") && jsVal.optJSONObject("data")?.has("token") == true) {
                        jsVal.optJSONObject("data")
                    } else {
                        jsVal
                    }
                } else {
                    parsed
                }
            }
        }

    // Handles JSONArray, {"data": JSONArray}, {"data": JSONObject (PHP associative array)}, or keyed JSONObject
    private fun extractArray(js: Any?): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        when (js) {
            is JSONArray -> {
                for (i in 0 until js.length()) js.optJSONObject(i)?.let { out.add(it) }
            }
            is JSONObject -> {
                val data = js.opt("data")
                when (data) {
                    is JSONArray -> {
                        for (i in 0 until data.length()) data.optJSONObject(i)?.let { out.add(it) }
                    }
                    is JSONObject -> {
                        val keys = data.keys()
                        while (keys.hasNext()) {
                            data.optJSONObject(keys.next())?.let { out.add(it) }
                        }
                    }
                    else -> {
                        // Some portals return keyed category/item objects directly inside "js"
                        if (!js.has("total_items") && !js.has("max_page_items")) {
                            val keys = js.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                js.optJSONObject(k)?.let { obj ->
                                    if (obj.has("id") || obj.has("title") || obj.has("name")) out.add(obj)
                                }
                            }
                        }
                    }
                }
            }
        }
        return out
    }

    private suspend fun fetchProfileFull(): JSONObject? {
        val macUpper = mac.uppercase(Locale.ROOT)
        val sn = hexHash("MD5", macUpper).take(13)
        val devId = hexHash("SHA-256", macUpper)
        val sig = hexHash("SHA-256", sn + macUpper + devId)
        val metricsJson = JSONObject().apply {
            put("mac", macUpper)
            put("sn", sn)
            put("model", "MAG250")
            put("type", "STB")
            put("uid", "")
            put("random", handshakeRandom)
        }.toString()

        val full = runCatching {
            callJs(
                "stb", "get_profile",
                "hd" to "1",
                "ver" to "ImageDescription: 0.2.18-r14-pub-250; ImageDate: Fri Jan 15 15:20:44 EET 2016; PORTAL version: 5.1.0; API Version: JS API version: 328; STB API version: 134; Player Engine version: 0x566",
                "num_banks" to "2",
                "sn" to sn,
                "stb_type" to "MAG250",
                "image_version" to "218",
                "video_out" to "hdmi",
                "device_id" to devId,
                "device_id2" to devId,
                "signature" to sig,
                "auth_second_step" to "1",
                "hw_version" to "1.7-BD-00",
                "not_valid_token" to "0",
                "metrics" to metricsJson,
                "api_signature" to "263"
            ) as? JSONObject
        }.getOrNull()

        return full ?: runCatching {
            callJs("stb", "get_profile", "stb_type" to "MAG250", "hd" to "1") as? JSONObject
        }.getOrNull()
    }

    private suspend fun refreshSession() {
        val prevToken = token
        val prevRandom = handshakeRandom
        token = ""
        handshakeRandom = ""
        val ok = runCatching {
            val hello = callJs("stb", "handshake", "token" to "") as? JSONObject
            val tok = hello?.optString("token", "")?.trim() ?: ""
            if (tok.isNotEmpty()) {
                token = tok
                handshakeRandom = hello?.optString("random", "") ?: ""
                fetchProfileFull()
                true
            } else {
                false
            }
        }.getOrDefault(false)
        if (!ok && token.isEmpty()) {
            token = prevToken
            handshakeRandom = prevRandom
        }
    }

    private fun checkProfileBlocked(profile: JSONObject?) {
        if (profile == null) return
        val inner = profile.optJSONObject("data") ?: profile
        for (obj in listOf(profile, inner)) {
            val b = obj.optString("blocked", "").trim()
            if (b == "1" || b.equals("true", true)) {
                lastDiagError = "MAC blocked by portal"
                throw IllegalStateException("MAC/device blocked or rejected by portal.")
            }
        }
    }

    override suspend fun connect(onProgress: (String) -> Unit) {
        onProgress("Stalker handshake...")
        val originalRoute = endpointUrl
        val routes = probeRoutes(originalRoute).toMutableList()
        val savedEp = synchronized(recipeLock) { preferredSavedEndpoint }
        if (savedEp.isNotBlank()) {
            routes.removeAll { it.equals(savedEp, ignoreCase = true) }
            routes.add(0, savedEp)
        }
        var connectedRoute: String? = null
        var lastErr = "Portal unreachable"
        var bestChannels: List<ChannelItem> = emptyList()

        for (route in routes) {
            endpointUrl = route
            token = ""
            handshakeRandom = ""
            synchronized(cookieMap) { cookieMap.clear() }
            try {
                val hello = callJs("stb", "handshake", "token" to "") as? JSONObject
                val tok = hello?.optString("token", "")?.trim() ?: ""
                if (tok.isEmpty()) {
                    lastErr = "${URI(route).path}: no token"
                    continue
                }
                token = tok
                handshakeRandom = hello?.optString("random", "") ?: ""

                onProgress("Loading MAG250 profile...")
                val profile = fetchProfileFull()
                checkProfileBlocked(profile)
                runCatching { callJs("stb", "get_localization") }

                val accInfo = runCatching { callJs("account_info", "get_main_info") as? JSONObject }.getOrNull()
                val profData = profile?.optJSONObject("data") ?: profile
                val accData = accInfo?.optJSONObject("data") ?: accInfo
                val exp = accData?.optString("phone", "")?.ifBlank { null }
                    ?: accData?.optString("end_date", "")?.ifBlank { null }
                    ?: profData?.optString("expire_billing_date", "")?.ifBlank { null }
                    ?: profData?.optString("end_date", "")?.ifBlank { null }
                if (!exp.isNullOrBlank()) expiryText = exp.take(24)

                onProgress("Loading live genres...")
                val cats = getCategories("live")

                onProgress("Loading live channels...")
                val chs = loadAllLiveChannels()

                if (chs.isNotEmpty() || cats.isNotEmpty()) {
                    connectedRoute = route
                    bestChannels = chs
                    synchronized(recipeLock) { preferredSavedEndpoint = route }
                    notifyRecipeChanged()
                    break
                }
                lastErr = "${URI(route).path}: 0 channels (${lastDiagError.ifBlank { "check MAC" }})"
            } catch (e: Exception) {
                lastErr = e.message ?: "Handshake error"
            }
        }

        if (connectedRoute == null) {
            endpointUrl = originalRoute
            throw IllegalStateException("Stalker connect failed: $lastErr")
        }
        cachedLive = bestChannels
    }

    override suspend fun getCategories(mediaType: String): List<CategoryInfo> {
        val (type, action) = when (mediaType) {
            "vod" -> "vod" to "get_categories"
            "series" -> "series" to "get_categories"
            else -> "itv" to "get_genres"
        }
        var rows = runCatching { extractArray(callJs(type, action)) }.getOrDefault(emptyList())
        if (rows.isEmpty() && mediaType == "live") {
            rows = runCatching { extractArray(callJs("itv", "get_categories")) }.getOrDefault(emptyList())
        }
        if (rows.isEmpty()) {
            refreshSession()
            rows = runCatching { extractArray(callJs(type, action)) }.getOrDefault(emptyList())
            if (rows.isEmpty() && mediaType == "live") {
                rows = runCatching { extractArray(callJs("itv", "get_categories")) }.getOrDefault(emptyList())
            }
        }
        if (rows.isEmpty() && mediaType != "live") {
            rows = runCatching { extractArray(callJs(type, "get_genres")) }.getOrDefault(emptyList())
        }
        // Fallback for portals (like zen4k/fusion4k) that return only dummy "*"/"0" under series and keep Series inside type="vod"
        if (mediaType == "series") {
            val realRows = rows.filter { r ->
                val id = r.optString("id", "").trim()
                id.isNotEmpty() && id != "*" && id != "0"
            }
            if (realRows.isNotEmpty()) {
                rows = realRows
                seriesUsesVodModule = false
            } else {
                val vodRows = runCatching { extractArray(callJs("vod", "get_categories")) }.getOrDefault(emptyList())
                    .ifEmpty { runCatching { extractArray(callJs("vod", "get_genres")) }.getOrDefault(emptyList()) }
                rows = vodRows.filter { r ->
                    val id = r.optString("id", "").trim()
                    if (id.isEmpty() || id == "*" || id == "0") return@filter false
                    val t = r.optString("title", r.optString("name", "")).lowercase(Locale.ROOT)
                    val al = r.optString("alias", "").lowercase(Locale.ROOT)
                    t.contains("series") || t.contains("tv show") || t.contains("tv-show") ||
                        t.contains("serial") || t.contains("seasons") || t.contains("anime") ||
                        t.contains("drama") || t.contains("episode") || t.contains("סדרות") || al.contains("series")
                }
                if (rows.isNotEmpty()) seriesUsesVodModule = true
            }
        }

        val list = ArrayList<CategoryInfo>()
        val map = LinkedHashMap<String, String>()
        for (r in rows) {
            val id = r.optString("id", "").trim()
            val title = r.optString("title", r.optString("name", "")).trim()
            if (id.isNotEmpty() && id != "*" && id != "0") {
                val finalTitle = title.ifEmpty { "Category $id" }
                list.add(CategoryInfo(id = id, name = finalTitle, mediaType = mediaType))
                map[id] = finalTitle
            }
        }
        when (mediaType) {
            "vod" -> { vodCatMap.clear(); vodCatMap.putAll(map) }
            "series" -> { seriesCatMap.clear(); seriesCatMap.putAll(map) }
            else -> { genreMap.clear(); genreMap.putAll(map) }
        }
        return list
    }

    private fun nextJsonStringSafe(reader: JsonReader): String {
        return when (reader.peek()) {
            JsonToken.NULL -> { reader.nextNull(); "" }
            JsonToken.STRING, JsonToken.NUMBER -> reader.nextString()
            JsonToken.BOOLEAN -> reader.nextBoolean().toString()
            else -> { reader.skipValue(); "" }
        }
    }

    private fun readChannelFromJsonReader(reader: JsonReader): ChannelItem? {
        var id = ""
        var name = ""
        var title = ""
        var cmd = ""
        var cmdsUrl = ""
        var tvGenreId = ""
        var genreId = ""
        var categoryId = ""
        var genreName = ""
        var logo = ""
        var logoUri = ""
        var tvArchive = ""
        var tvArchiveDur = 0

        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "id" -> id = nextJsonStringSafe(reader).trim()
                "name" -> name = nextJsonStringSafe(reader).trim()
                "title" -> title = nextJsonStringSafe(reader).trim()
                "cmd" -> cmd = nextJsonStringSafe(reader).trim()
                "cmds" -> {
                    if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                        reader.beginArray()
                        while (reader.hasNext()) {
                            if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    if (reader.nextName() == "url") {
                                        val u = nextJsonStringSafe(reader).trim()
                                        if (cmdsUrl.isEmpty() && u.isNotEmpty()) cmdsUrl = u
                                    } else {
                                        reader.skipValue()
                                    }
                                }
                                reader.endObject()
                            } else {
                                reader.skipValue()
                            }
                        }
                        reader.endArray()
                    } else {
                        reader.skipValue()
                    }
                }
                "tv_genre_id" -> tvGenreId = nextJsonStringSafe(reader).trim()
                "genre_id" -> genreId = nextJsonStringSafe(reader).trim()
                "category_id" -> categoryId = nextJsonStringSafe(reader).trim()
                "genre_name", "category_name" -> if (genreName.isEmpty()) genreName = nextJsonStringSafe(reader).trim() else reader.skipValue()
                "logo" -> logo = nextJsonStringSafe(reader).trim()
                "logo_uri" -> logoUri = nextJsonStringSafe(reader).trim()
                "tv_archive" -> tvArchive = nextJsonStringSafe(reader).trim()
                "tv_archive_duration" -> tvArchiveDur = nextJsonStringSafe(reader).trim().toIntOrNull() ?: 0
                else -> reader.skipValue()
            }
        }
        reader.endObject()

        val finalCmd = cmd.ifEmpty { cmdsUrl }
        if (finalCmd.isEmpty()) return null
        val finalId = id.ifEmpty { "cmd-" + hexHash("SHA-256", finalCmd).take(16) }
        val finalName = name.ifEmpty { title.ifEmpty { "Channel $finalId" } }
        val finalCat = tvGenreId.ifEmpty { genreId.ifEmpty { categoryId } }
        val catName = genreMap[finalCat] ?: genreName
        val hasArchive = tvArchive == "1" || tvArchive.equals("true", true) || tvArchiveDur > 0
        val archHours = when {
            !hasArchive -> 0
            tvArchiveDur <= 0 -> 72
            tvArchiveDur <= 14 -> tvArchiveDur * 24
            else -> tvArchiveDur
        }
        return ChannelItem(
            serverId = serverId,
            id = finalId,
            name = finalName,
            categoryId = finalCat,
            categoryIds = if (finalCat.isNotEmpty()) listOf(finalCat) else emptyList(),
            categoryName = catName,
            logoUrl = resolveAbsoluteUrl(logo.ifEmpty { logoUri }),
            cmd = finalCmd,
            tvgName = finalName,
            countryHint = ChannelNormalizer.detectCountry(finalName, catName, ""),
            isSports = ChannelNormalizer.isSportsChannel(finalName, catName),
            hasArchive = hasArchive,
            archiveHours = archHours
        )
    }

    private fun streamChannelsContainer(reader: JsonReader, out: ArrayList<ChannelItem>, seen: HashSet<String>) {
        when (reader.peek()) {
            JsonToken.BEGIN_ARRAY -> {
                reader.beginArray()
                while (reader.hasNext()) {
                    if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                        readChannelFromJsonReader(reader)?.let { ch ->
                            if (seen.add(ch.id)) out.add(ch)
                        }
                    } else {
                        reader.skipValue()
                    }
                }
                reader.endArray()
            }
            JsonToken.BEGIN_OBJECT -> {
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    if (key == "js" || key == "data") {
                        streamChannelsContainer(reader, out, seen)
                    } else if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                        readChannelFromJsonReader(reader)?.let { ch ->
                            if (seen.add(ch.id)) out.add(ch)
                        }
                    } else {
                        reader.skipValue()
                    }
                }
                reader.endObject()
            }
            else -> reader.skipValue()
        }
    }

    private suspend fun fetchAllChannelsStreaming(): List<ChannelItem> = withContext(Dispatchers.IO) {
        val reqBuilder = Request.Builder().url(buildApiUrl("itv", "get_all_channels"))
        for ((k, v) in buildHeaders()) reqBuilder.header(k, v)
        SharedHttp.noRedirectLongClient.newCall(reqBuilder.build()).execute().use { resp ->
            absorbSetCookies(resp.headers("Set-Cookie"))
            if (resp.code >= 300) {
                lastDiagError = "HTTP ${resp.code} on get_all_channels"
                return@use emptyList()
            }
            val body = resp.body ?: return@use emptyList()
            val out = ArrayList<ChannelItem>()
            val seen = HashSet<String>()
            val reader = JsonReader(InputStreamReader(body.byteStream(), Charsets.UTF_8))
            reader.isLenient = true
            try {
                streamChannelsContainer(reader, out, seen)
            } catch (_: Throwable) {
            } finally {
                runCatching { reader.close() }
            }
            out
        }
    }

    private suspend fun loadAllLiveChannels(): List<ChannelItem> {
        var streamed = runCatching { fetchAllChannelsStreaming() }.getOrDefault(emptyList())
        if (streamed.isEmpty()) {
            refreshSession()
            streamed = runCatching { fetchAllChannelsStreaming() }.getOrDefault(emptyList())
        }
        if (streamed.isNotEmpty()) return streamed

        val list = ArrayList<ChannelItem>()
        val seen = HashSet<String>()
        for (genreParam in listOf("*", "0")) {
            for (page in 1..40) {
                val js = runCatching {
                    callJs("itv", "get_ordered_list", "genre" to genreParam, "p" to page.toString(), "sortby" to "number")
                }.getOrNull()
                val rows = extractArray(js)
                if (rows.isEmpty()) break
                val before = seen.size
                for (r in rows) {
                    val ch = mapChannel(r, "")
                    if (ch != null && seen.add(ch.id)) list.add(ch)
                }
                if (seen.size == before) break
            }
            if (list.isNotEmpty()) break
        }

        if (list.isEmpty() && genreMap.isNotEmpty()) {
            for (gid in genreMap.keys.take(6)) {
                for (page in 1..5) {
                    val rows = runCatching {
                        extractArray(callJs("itv", "get_ordered_list", "genre" to gid, "p" to page.toString(), "sortby" to "number"))
                    }.getOrDefault(emptyList())
                    if (rows.isEmpty()) break
                    val before = seen.size
                    for (r in rows) {
                        val ch = mapChannel(r, gid)
                        if (ch != null && seen.add(ch.id)) list.add(ch)
                    }
                    if (seen.size == before || rows.size < 14) break
                }
            }
        }
        return list
    }

    private fun mapChannel(r: JSONObject, fallbackCatId: String): ChannelItem? {
        var cmd = r.optString("cmd", "").trim()
        if (cmd.isEmpty()) {
            val cmdsArr = r.optJSONArray("cmds")
            if (cmdsArr != null && cmdsArr.length() > 0) {
                cmd = cmdsArr.optJSONObject(0)?.optString("url", "")?.trim().orEmpty()
            }
        }
        val id = r.optString("id", "").trim()
        if (id.isEmpty() || cmd.isEmpty()) return null
        val name = r.optString("name", r.optString("title", "Channel $id")).trim()
        val catId = r.optString("tv_genre_id", r.optString("genre_id", r.optString("category_id", fallbackCatId))).trim()
            .ifEmpty { fallbackCatId }
        val catName = genreMap[catId] ?: r.optString("genre_name", r.optString("category_name", ""))
        val hasArchive = r.optString("tv_archive", "0") == "1" || r.optInt("tv_archive_duration", 0) > 0
        val archDur = r.optInt("tv_archive_duration", 0)
        return ChannelItem(
            serverId = serverId,
            id = id,
            name = name,
            categoryId = catId,
            categoryIds = if (catId.isNotEmpty()) listOf(catId) else emptyList(),
            categoryName = catName,
            logoUrl = resolveAbsoluteUrl(r.optString("logo", r.optString("logo_uri", ""))),
            cmd = cmd,
            tvgName = name,
            countryHint = ChannelNormalizer.detectCountry(name, catName, ""),
            isSports = ChannelNormalizer.isSportsChannel(name, catName),
            hasArchive = hasArchive,
            archiveHours = if (hasArchive) (if (archDur > 0) archDur else 72) else 0
        )
    }

    override suspend fun getLiveChannels(categoryId: String): List<ChannelItem> {
        if (cachedLive.isEmpty()) cachedLive = loadAllLiveChannels()
        if (categoryId.isBlank() || categoryId == "*") return cachedLive
        val filtered = cachedLive.filter { it.categoryId == categoryId || categoryId in it.categoryIds }
        if (filtered.isNotEmpty()) return filtered
        val extra = ArrayList<ChannelItem>()
        val seen = HashSet<String>()
        for (attempt in 0..1) {
            for (page in 1..40) {
                val rows = runCatching {
                    extractArray(callJs("itv", "get_ordered_list", "genre" to categoryId, "p" to page.toString(), "sortby" to "number"))
                }.getOrDefault(emptyList())
                if (rows.isEmpty()) break
                val before = seen.size
                for (r in rows) {
                    val ch = mapChannel(r, categoryId)
                    if (ch != null && seen.add(ch.id)) extra.add(ch)
                }
                if (seen.size == before || rows.size < 14) break
            }
            if (extra.isNotEmpty()) break
            if (attempt == 0) refreshSession()
        }
        if (extra.isNotEmpty()) {
            val merged = LinkedHashMap<String, ChannelItem>()
            for (c in cachedLive) merged[c.id] = c
            for (c in extra) merged.putIfAbsent(c.id, c)
            cachedLive = merged.values.toList()
        }
        return extra
    }

    private fun matchesSearchTokens(name: String, origName: String, tokens: List<String>): Boolean {
        if (tokens.isEmpty()) return true
        val hay = "$name $origName".lowercase(Locale.ROOT)
        return tokens.all { hay.contains(it) }
    }

    private fun relevanceScore(name: String, origName: String, qLower: String): Int {
        val n = name.lowercase(Locale.ROOT)
        val o = origName.lowercase(Locale.ROOT)
        return when {
            n == qLower || o == qLower -> 0
            n.startsWith(qLower) || o.startsWith(qLower) -> 1
            n.contains(qLower) || o.contains(qLower) -> 2
            else -> 3
        }
    }

    private suspend fun fetchVodPages(catParam: String, page: Int, withZeroIds: Boolean): Pair<List<VodItem>, Boolean> {
        val collected = ArrayList<VodItem>()
        val seen = HashSet<String>()
        var hasMore = false
        for (p in page..(page + 2)) {
            val js = runCatching {
                if (withZeroIds) {
                    callJs(
                        "vod", "get_ordered_list",
                        "category" to catParam,
                        "movie_id" to "0",
                        "season_id" to "0",
                        "episode_id" to "0",
                        "p" to p.toString(),
                        "sortby" to "added"
                    )
                } else {
                    callJs("vod", "get_ordered_list", "category" to catParam, "p" to p.toString(), "sortby" to "added")
                }
            }.getOrNull()
            val rows = extractArray(js)
            if (rows.isEmpty()) { hasMore = false; break }
            val total = (js as? JSONObject)?.optInt("total_items", 0) ?: 0
            for (r in rows) {
                mapVod(r)?.let {
                    if (seen.add(it.id)) {
                        collected.add(it)
                        synchronized(knownVod) { knownVod[it.id] = it }
                    }
                }
            }
            val pageSize = (js as? JSONObject)?.optInt("max_page_items", 0)?.takeIf { it > 0 } ?: rows.size
            hasMore = if (total > 0 && pageSize > 0) p * pageSize < total else rows.size >= 10
            if (!hasMore) break
        }
        return collected to hasMore
    }

    override suspend fun getVodItems(categoryId: String, page: Int): Pair<List<VodItem>, Boolean> {
        if (vodCatMap.isEmpty()) runCatching { getCategories("vod") }
        val isAll = categoryId.isBlank() || categoryId == "*"
        val catCandidates = LinkedHashSet<String>()
        if (isAll) {
            catCandidates.add("*")
            catCandidates.add("0")
        } else {
            catCandidates.add(categoryId)
        }

        suspend fun tryAllVariants(): Pair<List<VodItem>, Boolean> {
            for (c in catCandidates) {
                val r1 = fetchVodPages(c, page, withZeroIds = false)
                if (r1.first.isNotEmpty()) return r1
                val r2 = fetchVodPages(c, page, withZeroIds = true)
                if (r2.first.isNotEmpty()) return r2
            }
            // If portal refuses "*" and "0" for "All Categories", pull from the first real VOD categories!
            if (isAll && vodCatMap.isNotEmpty()) {
                val fallback = ArrayList<VodItem>()
                val seen = HashSet<String>()
                for (realCat in vodCatMap.keys.take(3)) {
                    val r = fetchVodPages(realCat, 1, withZeroIds = false).first.ifEmpty {
                        fetchVodPages(realCat, 1, withZeroIds = true).first
                    }
                    for (it in r) if (seen.add(it.id)) fallback.add(it)
                    if (fallback.size >= 40) break
                }
                if (fallback.isNotEmpty()) return fallback to true
            }
            return emptyList<VodItem>() to false
        }

        var result = tryAllVariants()
        if (result.first.isEmpty()) {
            refreshSession()
            if (vodCatMap.isEmpty()) runCatching { getCategories("vod") }
            result = tryAllVariants()
        }
        return result
    }

    private suspend fun fetchSeriesPages(reqType: String, catParam: String, page: Int, withZeroIds: Boolean, requireSeriesFlag: Boolean): Pair<List<SeriesItem>, Boolean> {
        val collected = ArrayList<SeriesItem>()
        val seen = HashSet<String>()
        var hasMore = false
        for (p in page..(page + 2)) {
            val js = runCatching {
                if (withZeroIds) {
                    callJs(
                        reqType, "get_ordered_list",
                        "category" to catParam,
                        "movie_id" to "0",
                        "season_id" to "0",
                        "episode_id" to "0",
                        "p" to p.toString(),
                        "sortby" to "added"
                    )
                } else {
                    callJs(reqType, "get_ordered_list", "category" to catParam, "p" to p.toString(), "sortby" to "added")
                }
            }.getOrNull()
            val rows = extractArray(js)
            if (rows.isEmpty()) { hasMore = false; break }
            val total = (js as? JSONObject)?.optInt("total_items", 0) ?: 0
            for (r in rows) {
                if (requireSeriesFlag) {
                    val isSer = r.optString("is_series", "0") == "1" ||
                        r.optInt("is_series", 0) == 1 ||
                        (r.optJSONArray("series")?.length() ?: 0) > 0
                    if (!isSer) continue
                }
                mapSeries(r)?.let {
                    if (seen.add(it.id)) {
                        collected.add(it)
                        synchronized(knownSeries) { knownSeries[it.id] = it }
                    }
                }
            }
            val pageSize = (js as? JSONObject)?.optInt("max_page_items", 0)?.takeIf { it > 0 } ?: rows.size
            hasMore = if (total > 0 && pageSize > 0) p * pageSize < total else rows.size >= 10
            if (!hasMore) break
        }
        return collected to hasMore
    }

    override suspend fun getSeriesItems(categoryId: String, page: Int): Pair<List<SeriesItem>, Boolean> {
        if (seriesCatMap.isEmpty()) runCatching { getCategories("series") }
        val isAll = categoryId.isBlank() || categoryId == "*"
        val catCandidates = LinkedHashSet<String>()
        if (isAll) {
            catCandidates.add("*")
            catCandidates.add("0")
        } else {
            catCandidates.add(categoryId)
        }

        suspend fun tryAllVariants(): Pair<List<SeriesItem>, Boolean> {
            val primaryType = if (seriesUsesVodModule) "vod" else "series"
            val secondaryType = if (seriesUsesVodModule) "series" else "vod"

            // If series live in VOD categories, query type=vod directly for specific categories (and is_series=1 for All)
            for (c in catCandidates) {
                val reqFlag = primaryType == "vod" && isAll
                val r1 = fetchSeriesPages(primaryType, c, page, withZeroIds = false, requireSeriesFlag = reqFlag)
                if (r1.first.isNotEmpty()) {
                    // Verify category filter wasn't ignored by the portal when a specific category was requested
                    val matchesRequestedCat = isAll || r1.first.any { it.categoryId.isEmpty() || it.categoryId == c }
                    if (matchesRequestedCat) return r1
                }
                val r2 = fetchSeriesPages(primaryType, c, page, withZeroIds = true, requireSeriesFlag = reqFlag)
                if (r2.first.isNotEmpty()) {
                    val matchesRequestedCat = isAll || r2.first.any { it.categoryId.isEmpty() || it.categoryId == c }
                    if (matchesRequestedCat) return r2
                }
            }

            if (isAll && seriesCatMap.isNotEmpty()) {
                val fallback = ArrayList<SeriesItem>()
                val seen = HashSet<String>()
                for (realCat in seriesCatMap.keys.take(3)) {
                    val r = fetchSeriesPages(primaryType, realCat, 1, withZeroIds = false, requireSeriesFlag = false).first.ifEmpty {
                        fetchSeriesPages(primaryType, realCat, 1, withZeroIds = true, requireSeriesFlag = false).first
                    }
                    for (it in r) if (seen.add(it.id)) fallback.add(it)
                    if (fallback.size >= 40) break
                }
                if (fallback.isNotEmpty()) return fallback to true
            }

            // Secondary module fallback
            for (c in catCandidates) {
                val reqFlag = secondaryType == "vod" && isAll
                val rAlt = fetchSeriesPages(secondaryType, c, page, withZeroIds = false, requireSeriesFlag = reqFlag)
                if (rAlt.first.isNotEmpty()) return rAlt
            }
            return emptyList<SeriesItem>() to false
        }

        var result = tryAllVariants()
        if (result.first.isEmpty()) {
            refreshSession()
            if (seriesCatMap.isEmpty()) runCatching { getCategories("series") }
            result = tryAllVariants()
        }
        return result
    }

    override suspend fun searchVod(query: String): List<VodItem> {
        val q = query.trim()
        if (q.length < 2) return emptyList()
        val qLower = q.lowercase(Locale.ROOT)
        val tokens = qLower.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val out = ArrayList<VodItem>()
        val seen = HashSet<String>()

        for (catParam in listOf("*", "0")) {
            for (page in 1..4) {
                val rows = runCatching {
                    extractArray(callJs("vod", "get_ordered_list", "category" to catParam, "search" to q, "p" to page.toString(), "sortby" to "added"))
                }.getOrDefault(emptyList())
                if (rows.isEmpty()) break
                var matchedOnPage = 0
                for (r in rows) {
                    val item = mapVod(r) ?: continue
                    synchronized(knownVod) { knownVod[item.id] = item }
                    if (matchesSearchTokens(item.name, item.originalName, tokens)) {
                        matchedOnPage++
                        if (seen.add(item.id)) out.add(item)
                    }
                }
                if (matchedOnPage == 0) break
            }
            if (out.isNotEmpty()) break
        }

        val cachedMatches = synchronized(knownVod) {
            knownVod.values.filter { matchesSearchTokens(it.name, it.originalName, tokens) }
        }
        for (item in cachedMatches) {
            if (seen.add(item.id)) out.add(item)
        }

        return out.sortedWith(compareBy<VodItem> { relevanceScore(it.name, it.originalName, qLower) }.thenBy { it.name.lowercase(Locale.ROOT) })
            .take(150)
    }

    override suspend fun searchSeries(query: String): List<SeriesItem> {
        val q = query.trim()
        if (q.length < 2) return emptyList()
        val qLower = q.lowercase(Locale.ROOT)
        val tokens = qLower.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val out = ArrayList<SeriesItem>()
        val seen = HashSet<String>()

        for (catParam in listOf("*", "0")) {
            for (page in 1..4) {
                val rows = runCatching {
                    extractArray(
                        callJs(
                            "series", "get_ordered_list",
                            "category" to catParam,
                            "search" to q,
                            "p" to page.toString(),
                            "sortby" to "added"
                        )
                    )
                }.getOrDefault(emptyList())
                if (rows.isEmpty()) break
                var matchedOnPage = 0
                for (r in rows) {
                    val item = mapSeries(r) ?: continue
                    synchronized(knownSeries) { knownSeries[item.id] = item }
                    if (matchesSearchTokens(item.name, item.originalName, tokens)) {
                        matchedOnPage++
                        if (seen.add(item.id)) out.add(item)
                    }
                }
                if (matchedOnPage == 0) break
            }
            if (out.isNotEmpty()) break
        }

        if (out.isEmpty()) {
            for (catParam in listOf("*", "0")) {
                for (page in 1..3) {
                    val rows = runCatching {
                        extractArray(
                            callJs(
                                "series", "get_ordered_list",
                                "category" to catParam,
                                "movie_id" to "0",
                                "season_id" to "0",
                                "episode_id" to "0",
                                "search" to q,
                                "p" to page.toString(),
                                "sortby" to "added"
                            )
                        )
                    }.getOrDefault(emptyList())
                    if (rows.isEmpty()) break
                    var matchedOnPage = 0
                    for (r in rows) {
                        val item = mapSeries(r) ?: continue
                        synchronized(knownSeries) { knownSeries[item.id] = item }
                        if (matchesSearchTokens(item.name, item.originalName, tokens)) {
                            matchedOnPage++
                            if (seen.add(item.id)) out.add(item)
                        }
                    }
                    if (matchedOnPage == 0) break
                }
                if (out.isNotEmpty()) break
            }
        }

        if (out.isEmpty()) {
            for (page in 1..3) {
                val rows = runCatching {
                    extractArray(callJs("vod", "get_ordered_list", "category" to "*", "search" to q, "p" to page.toString(), "sortby" to "added"))
                }.getOrDefault(emptyList())
                if (rows.isEmpty()) break
                var matchedOnPage = 0
                for (r in rows) {
                    val isSer = r.optString("is_series", "0") == "1" ||
                        r.optInt("is_series", 0) == 1 ||
                        (r.optJSONArray("series")?.length() ?: 0) > 0 ||
                        seriesCatMap.containsKey(r.optString("category_id", r.optString("cat_id", "")))
                    if (!isSer) continue
                    val item = mapSeries(r) ?: continue
                    synchronized(knownSeries) { knownSeries[item.id] = item }
                    if (matchesSearchTokens(item.name, item.originalName, tokens)) {
                        matchedOnPage++
                        if (seen.add(item.id)) out.add(item)
                    }
                }
                if (matchedOnPage == 0) break
            }
        }

        val cachedMatches = synchronized(knownSeries) {
            knownSeries.values.filter { matchesSearchTokens(it.name, it.originalName, tokens) }
        }
        for (item in cachedMatches) {
            if (seen.add(item.id)) out.add(item)
        }

        return out.sortedWith(compareBy<SeriesItem> { relevanceScore(it.name, it.originalName, qLower) }.thenBy { it.name.lowercase(Locale.ROOT) })
            .take(150)
    }

    private fun isFlagTrue(r: JSONObject, key: String): Boolean {
        val s = r.optString(key, "0").trim()
        return s == "1" || s.equals("true", true)
    }

    private fun isRowValidSeasonForSeries(r: JSONObject, seriesId: String): Boolean {
        val baseId = seriesId.substringBefore(':').trim()
        val vid = r.optString("video_id", r.optString("movie_id", "")).trim()
        if (vid.isNotEmpty() && vid != seriesId && vid != baseId) return false
        if (isFlagTrue(r, "is_season") || isFlagTrue(r, "is_episode")) return true
        if (vid.isNotEmpty() && (vid == seriesId || vid == baseId)) return true
        val rid = r.optString("id", "").trim()
        if (rid.startsWith("$seriesId:") || rid.startsWith("$baseId:") || rid == seriesId || rid == baseId) return true
        val serArr = r.optJSONArray("series")
        if (serArr != null && serArr.length() > 0) return true
        val nameLow = r.optString("name", r.optString("title", "")).lowercase(Locale.ROOT)
        if (nameLow.contains("season") || nameLow.contains("עונה") || nameLow.contains("episode") || nameLow.contains("פרק") || Regex("^s\\d{1,2}\\b").containsMatchIn(nameLow)) {
            return true
        }
        return false
    }

    private fun isLikelyCatalogDump(rows: List<JSONObject>, targetMovieId: String): Boolean {
        if (rows.isEmpty()) return false
        val baseId = targetMovieId.substringBefore(':').trim()
        // If ANY row explicitly looks like a season, episode, or belongs to our target series -> NEVER a catalog dump!
        if (rows.any { r ->
                val v = r.optString("video_id", r.optString("movie_id", "")).trim()
                val rid = r.optString("id", "").trim()
                val nameLow = r.optString("name", r.optString("title", "")).lowercase(Locale.ROOT)
                val hasSeriesList = (r.optJSONArray("series")?.length() ?: 0) > 0
                v == targetMovieId || v == baseId ||
                    rid.startsWith("$targetMovieId:") || rid.startsWith("$baseId:") ||
                    isFlagTrue(r, "is_season") || isFlagTrue(r, "is_episode") ||
                    hasSeriesList ||
                    nameLow.startsWith("season ") || nameLow.contains("עונה") ||
                    Regex("^s\\d{1,2}(\\s|e\\d|$)").containsMatchIn(nameLow)
            }
        ) return false
        val catalogLikeCount = rows.count { r ->
            val rid = r.optString("id", "").trim()
            rid != targetMovieId && rid != baseId && (r.has("category_id") || r.has("screenshot_uri") || r.has("rating_imdb"))
        }
        return catalogLikeCount >= 2 && catalogLikeCount * 2 >= rows.size
    }

    private fun parsePreloadedEpisodesFromRow(seriesId: String, seasonId: String, seasonNum: Int, seasonCmd: String, r: JSONObject): List<EpisodeItem> {
        val preloaded = ArrayList<EpisodeItem>()
        val rawField = r.opt("series") ?: r.opt("episodes") ?: r.opt("files") ?: return preloaded
        val elements = ArrayList<Any>()
        when (rawField) {
            is JSONArray -> {
                for (i in 0 until rawField.length()) rawField.opt(i)?.let { elements.add(it) }
            }
            is JSONObject -> {
                val keys = rawField.keys()
                while (keys.hasNext()) rawField.opt(keys.next())?.let { elements.add(it) }
            }
        }
        elements.forEachIndexed { ei, elem ->
            if (elem is JSONObject) {
                val epId = elem.optString("id", "").trim().ifEmpty { "${seasonId}_ep_${ei + 1}" }
                val epNum = elem.optInt("episode", elem.optInt("series_number", elem.optInt("number", ei + 1)))
                val epTitle = SharedHttp.pickCleanTitle(
                    elem.optString("name", ""),
                    elem.optString("title", ""),
                    fallback = "Episode $epNum"
                )
                val epCmd = elem.optString("cmd", "").trim().ifEmpty { seasonCmd }
                preloaded.add(
                    EpisodeItem(
                        serverId = serverId,
                        seriesId = seriesId,
                        seasonNumber = seasonNum,
                        seasonId = seasonId,
                        episodeNumber = epNum,
                        id = epId,
                        title = epTitle,
                        cmd = epCmd
                    )
                )
            } else {
                val epNumStr = elem.toString().trim()
                val epNum = epNumStr.toIntOrNull() ?: (ei + 1)
                preloaded.add(
                    EpisodeItem(
                        serverId = serverId,
                        seriesId = seriesId,
                        seasonNumber = seasonNum,
                        seasonId = seasonId,
                        episodeNumber = epNum,
                        id = "${seasonId}_ep_$epNum",
                        title = "Episode $epNum",
                        cmd = seasonCmd
                    )
                )
            }
        }
        return preloaded.sortedBy { it.episodeNumber }
    }

    override suspend fun getSeasons(series: SeriesItem): List<SeasonItem> {
        val modules = if (seriesUsesVodModule) listOf("vod", "series") else listOf("series", "vod")

        val idCandidates = LinkedHashSet<String>().apply {
            add(series.id)
            val baseId = series.id.substringBefore(':').trim()
            if (baseId.isNotEmpty()) add(baseId)
        }.toList()

        suspend fun fetchSeasonRows(): List<JSONObject> {
            for (mod in modules) {
                for (movieIdParam in idCandidates) {
                    val paramSets = listOf(
                        arrayOf("movie_id" to movieIdParam, "season_id" to "0", "episode_id" to "0", "sortby" to "added"),
                        arrayOf("category" to series.categoryId.ifBlank { "*" }, "movie_id" to movieIdParam, "season_id" to "0", "episode_id" to "0", "sortby" to "added"),
                        arrayOf("movie_id" to movieIdParam, "season_id" to "0", "episode_id" to "0")
                    )
                    for (baseArgs in paramSets) {
                        val collected = ArrayList<JSONObject>()
                        val seenIds = HashSet<String>()
                        for (page in 1..4) {
                            val cand = runCatching {
                                extractArray(callJs(mod, "get_ordered_list", *baseArgs, "p" to page.toString()))
                            }.getOrDefault(emptyList())
                            if (cand.isEmpty() || isLikelyCatalogDump(cand, movieIdParam)) break
                            var added = 0
                            for (r in cand) {
                                val key = r.optString("id", "") + "|" + r.optString("name", r.optString("title", ""))
                                if (seenIds.add(key)) { collected.add(r); added++ }
                            }
                            if (added == 0 || cand.size < 14) break
                        }
                        if (collected.isNotEmpty()) {
                            if (mod == "vod") seriesUsesVodModule = true
                            return collected
                        }
                    }
                }
            }
            return emptyList()
        }

        var rows = fetchSeasonRows()
        if (rows.isEmpty()) {
            refreshSession()
            rows = fetchSeasonRows()
        }

        val validRows = rows.filter { isRowValidSeasonForSeries(it, series.id) }.ifEmpty { rows }

        val looksLikeDirectEpisodes = validRows.isNotEmpty() &&
            validRows.all { it.optString("is_episode", "0") == "1" || (it.optString("is_season", "0") != "1" && it.optInt("series_number", 0) > 0 && it.opt("series") == null) }
        if (looksLikeDirectEpisodes) {
            val eps = validRows.mapIndexed { idx, r ->
                val num = r.optInt("series_number", r.optInt("episode", idx + 1))
                EpisodeItem(
                    serverId = serverId,
                    seriesId = series.id,
                    seasonNumber = 1,
                    seasonId = "0",
                    episodeNumber = num,
                    id = r.optString("id", "").trim().ifEmpty { "${series.id}_ep_$num" },
                    title = SharedHttp.pickCleanTitle(r.optString("name", ""), r.optString("title", ""), fallback = "Episode $num"),
                    cmd = r.optString("cmd", "").trim().ifEmpty { series.cmd.trim() }
                )
            }.sortedBy { it.episodeNumber }
            return listOf(SeasonItem(id = "0", seasonNumber = 1, name = "Season 1 (${eps.size})", cmd = series.cmd.trim(), preloadedEpisodes = eps))
        }

        val out = ArrayList<SeasonItem>()
        validRows.forEachIndexed { idx, r ->
            val rawId = r.optString("id", "").trim()
            val seasonId = rawId.ifEmpty { "s_${series.id}_${idx + 1}" }
            val name = SharedHttp.pickCleanTitle(r.optString("name", ""), r.optString("title", ""), fallback = "Season ${idx + 1}")
            val num = r.optInt("season_number", 0).takeIf { it > 0 }
                ?: Regex("\\d+").find(name)?.value?.toIntOrNull()
                ?: (idx + 1)
            val seasonCmd = r.optString("cmd", "").trim().ifEmpty { series.cmd.trim() }
            val preloaded = parsePreloadedEpisodesFromRow(series.id, seasonId, num, seasonCmd, r)

            out.add(
                SeasonItem(
                    id = seasonId,
                    seasonNumber = num,
                    name = if (preloaded.isNotEmpty()) "$name (${preloaded.size})" else name,
                    cmd = seasonCmd,
                    preloadedEpisodes = preloaded
                )
            )
        }

        if (out.isEmpty()) {
            val inlineEps = synchronized(knownSeriesInlineEpisodes) {
                knownSeriesInlineEpisodes[series.id] ?: knownSeriesInlineEpisodes[series.id.substringBefore(':')]
            }
            if (!inlineEps.isNullOrEmpty()) {
                out.add(SeasonItem(id = "1", seasonNumber = 1, name = "Season 1 (${inlineEps.size})", cmd = series.cmd.trim(), preloadedEpisodes = inlineEps))
                return out
            }
        }

        if (out.isEmpty() && series.cmd.isNotBlank()) {
            val directEp = EpisodeItem(
                serverId = serverId,
                seriesId = series.id,
                seasonNumber = 1,
                seasonId = "1",
                episodeNumber = 1,
                id = series.id,
                title = series.name,
                cmd = series.cmd.trim()
            )
            out.add(SeasonItem(id = "1", seasonNumber = 1, name = "Season 1 (1)", cmd = series.cmd.trim(), preloadedEpisodes = listOf(directEp)))
        }

        return out
    }

    override suspend fun getEpisodes(series: SeriesItem, season: SeasonItem): List<EpisodeItem> {
        if (season.preloadedEpisodes.isNotEmpty()) return season.preloadedEpisodes

        val modules = if (seriesUsesVodModule) listOf("vod", "series") else listOf("series", "vod")

        suspend fun fetchEps(): List<EpisodeItem> {
            val collected = ArrayList<EpisodeItem>()
            val seen = HashSet<String>()
            for (reqType in modules) {
                for (page in 1..8) {
                    val rows = runCatching {
                        extractArray(
                            callJs(reqType, "get_ordered_list", "movie_id" to series.id, "season_id" to season.id, "episode_id" to "0", "p" to page.toString(), "sortby" to "added")
                        )
                    }.getOrDefault(emptyList())
                    if (rows.isEmpty() || isLikelyCatalogDump(rows, series.id)) break
                    var added = 0
                    rows.forEachIndexed { idx, r ->
                        if (r.optString("is_season", "0") == "1") return@forEachIndexed
                        val rawId = r.optString("id", "").trim()
                        val epId = rawId.ifEmpty { "${season.id}_p${page}_$idx" }
                        val num = r.optInt("series_number", r.optInt("episode", r.optInt("episode_number", collected.size + 1)))
                        val epTitle = SharedHttp.pickCleanTitle(
                            r.optString("name", ""),
                            r.optString("o_name", ""),
                            r.optString("title", ""),
                            fallback = "Episode $num"
                        )
                        val epCmd = r.optString("cmd", "").trim().ifEmpty { season.cmd }
                        val dedupKey = "$epId|$num|$epTitle"
                        if (seen.add(dedupKey)) {
                            collected.add(
                                EpisodeItem(
                                    serverId = serverId,
                                    seriesId = series.id,
                                    seasonNumber = season.seasonNumber,
                                    seasonId = season.id,
                                    episodeNumber = num,
                                    id = epId,
                                    title = epTitle,
                                    cmd = epCmd
                                )
                            )
                            added++
                        }
                    }
                    if (added == 0 || rows.size < 14) break
                }
                if (collected.isNotEmpty()) break
            }
            return collected.sortedBy { it.episodeNumber }
        }

        var result = fetchEps()
        if (result.isEmpty()) {
            refreshSession()
            result = fetchEps()
        }
        return result
    }

    private fun mapVod(r: JSONObject): VodItem? {
        val id = r.optString("id", r.optString("video_id", r.optString("movie_id", ""))).trim()
        if (id.isEmpty()) return null
        val catId = r.optString("category_id", r.optString("cat_id", ""))
        val origName = SharedHttp.pickCleanTitle(
            r.optString("o_name", ""),
            r.optString("original_name", ""),
            r.optString("title", ""),
            fallback = ""
        )
        val displayName = SharedHttp.pickCleanTitle(
            r.optString("name", ""),
            r.optString("o_name", ""),
            r.optString("original_name", ""),
            r.optString("title", ""),
            r.optString("alias", ""),
            fallback = "Movie #$id"
        )
        val catName = vodCatMap[catId] ?: r.optString("category_name", "")
        val isSeriesFlag = r.optString("is_series", r.optString("is_serial", "0")).trim()
        val seriesArr = r.optJSONArray("series")
        val seriesStr = r.optString("series", "").trim()
        val catLow = catName.lowercase(Locale.ROOT)
        val detectedSeries = isSeriesFlag == "1" || isSeriesFlag.equals("true", true) ||
            (seriesArr != null && seriesArr.length() > 0) ||
            (seriesStr.isNotEmpty() && seriesStr != "[]" && seriesStr != "0" && seriesStr != "false") ||
            catLow.contains("series") || catLow.contains("tv show") || catLow.contains("tv-show") || catLow.contains("סדרות")

        if (detectedSeries) {
            val inlineEps = parsePreloadedEpisodesFromRow(id, "1", 1, r.optString("cmd", "").trim(), r)
            if (inlineEps.isNotEmpty()) {
                synchronized(knownSeriesInlineEpisodes) { knownSeriesInlineEpisodes[id] = inlineEps }
            }
        }
        return VodItem(
            serverId = serverId,
            id = id,
            name = displayName,
            originalName = origName.ifBlank { displayName },
            categoryId = catId,
            categoryName = catName,
            posterUrl = resolveAssetUrl(r.optString("screenshot_uri", r.optString("poster", r.optString("logo", r.optString("cover", "")))), "misc/screenshots/"),
            year = r.optString("year", ""),
            rating = r.optString("rating_imdb", r.optString("rating_kinopoisk", "")),
            description = r.optString("description", r.optString("descr", r.optString("plot", ""))),
            cmd = r.optString("cmd", ""),
            isSeries = detectedSeries
        )
    }

    private fun mapSeries(r: JSONObject): SeriesItem? {
        val id = r.optString("id", r.optString("video_id", r.optString("movie_id", ""))).trim()
        if (id.isEmpty()) return null
        val catId = r.optString("category_id", r.optString("cat_id", ""))
        val origName = SharedHttp.pickCleanTitle(
            r.optString("o_name", ""),
            r.optString("original_name", ""),
            r.optString("title", ""),
            fallback = ""
        )
        val displayName = SharedHttp.pickCleanTitle(
            r.optString("name", ""),
            r.optString("o_name", ""),
            r.optString("original_name", ""),
            r.optString("title", ""),
            r.optString("alias", ""),
            fallback = "Series #$id"
        )
        val inlineEps = parsePreloadedEpisodesFromRow(id, "1", 1, r.optString("cmd", "").trim(), r)
        if (inlineEps.isNotEmpty()) {
            synchronized(knownSeriesInlineEpisodes) { knownSeriesInlineEpisodes[id] = inlineEps }
        }
        return SeriesItem(
            serverId = serverId,
            id = id,
            name = displayName,
            originalName = origName.ifBlank { displayName },
            categoryId = catId,
            categoryName = seriesCatMap[catId] ?: r.optString("category_name", ""),
            posterUrl = resolveAssetUrl(r.optString("screenshot_uri", r.optString("poster", r.optString("logo", r.optString("cover", "")))), "misc/screenshots/"),
            year = r.optString("year", ""),
            rating = r.optString("rating_imdb", r.optString("rating_kinopoisk", "")),
            description = r.optString("description", r.optString("descr", r.optString("plot", ""))),
            cmd = r.optString("cmd", "")
        )
    }

    private fun hasStreamAuthToken(url: String): Boolean {
        if (url.isBlank()) return false
        return Regex("[?&](?:token|play_token|signature|sig|hdnea|hdnts|auth_token|wmsAuthSign)=", RegexOption.IGNORE_CASE)
            .containsMatchIn(url)
    }

    private suspend fun tryCreateLink(type: String, cmd: String, seriesNum: String = ""): String {
        val (url, _) = tryCreateLinkScored(type, cmd, seriesNum, isEpisode = seriesNum.isNotEmpty(), maxVariants = 4, fast = false)
        return url
    }

    private suspend fun tryCreateLinkScored(
        type: String,
        cmd: String,
        seriesNum: String,
        isEpisode: Boolean,
        maxVariants: Int = 3,
        fast: Boolean = true,
        deadlineMs: Long = Long.MAX_VALUE
    ): Pair<String, Int> {
        val cleanCmd = cmd.trim()
        if (cleanCmd.isEmpty() || cleanCmd in unansweredCmds || System.currentTimeMillis() >= deadlineMs) return "" to -1

        val variants = ArrayList<Pair<Int, Array<Pair<String, String>>>>()
        variants.add(
            0 to arrayOf(
                "cmd" to cleanCmd,
                "series" to seriesNum,
                "forced_storage" to "0",
                "disable_ad" to "0",
                "download" to "0",
                "force_ch_link_check" to "0"
            )
        )
        variants.add(
            1 to arrayOf(
                "cmd" to cleanCmd,
                "series" to seriesNum,
                "forced_storage" to "undefined",
                "disable_ad" to "0",
                "download" to "0"
            )
        )
        if (isEpisode && seriesNum.isNotEmpty()) {
            // Ministra v5 portals (e.g. zen4k) often reject non-empty series param once cmd already points to a specific episode file
            variants.add(
                2 to arrayOf(
                    "cmd" to cleanCmd,
                    "series" to "",
                    "forced_storage" to "0",
                    "disable_ad" to "0",
                    "download" to "0",
                    "force_ch_link_check" to "0"
                )
            )
            variants.add(3 to arrayOf("cmd" to cleanCmd, "series" to seriesNum))
        }
        variants.add(4 to arrayOf("cmd" to cleanCmd))

        val preferred = synchronized(recipeLock) { if (isEpisode) learnedEpVariant else learnedVodVariant }
        if (preferred >= 0) {
            val idx = variants.indexOfFirst { it.first == preferred }
            if (idx > 0) {
                val picked = variants.removeAt(idx)
                variants.add(0, picked)
            }
        }

        var tries = 0
        for ((varIdx, args) in variants) {
            if (tries >= maxVariants || System.currentTimeMillis() >= deadlineMs) break
            tries++
            val js = try {
                if (fast) callJsFast(type, "create_link", *args)
                else callJs(type, "create_link", *args)
            } catch (e: CancellationException) {
                throw e
            } catch (_: InterruptedIOException) {
                // No answer at all: another wording of the same question will not get one either
                if (fast) {
                    unansweredCmds.add(cleanCmd)
                    break
                }
                null
            } catch (_: Exception) {
                null
            } ?: continue
            if (js is JSONObject) js.optString("error", "").trim().takeIf { it.isNotEmpty() && it != "null" }?.let { lastLinkError = it }
            val raw = when (js) {
                is JSONObject -> js.optString("cmd", "").trim().ifEmpty { js.optString("url", "").trim() }
                is String -> js.trim()
                else -> ""
            }
            val url = extractHttpUrl(raw)
            if (url.isNotEmpty()) return url to varIdx
        }
        return "" to -1
    }

    /** A file of a movie or an episode, as Ministra 5 lists them. */
    private fun isFileRow(r: JSONObject): Boolean =
        isFlagTrue(r, "is_file") || r.optString("file_type", "").isNotBlank() || r.optString("file_name", "").isNotBlank()

    /**
     * Asks for a link to one row of a list: its file number and the address written in it, starting with what worked last time.
     * Returns the link and the variant that brought it.
     */
    private suspend fun linkForRow(
        type: String,
        row: JSONObject,
        seriesNum: String,
        isEpisode: Boolean,
        cmdVariants: Int,
        failedUrl: String,
        deadlineMs: Long
    ): Pair<String, Int>? {
        val cmd = row.optString("cmd", "").trim()
        val id = row.optString("id", "").trim()
        val isFile = isFileRow(row)
        if (isFile) portalListsFiles = true
        fun usable(link: Pair<String, Int>) = link.takeIf { it.first.isNotEmpty() && !isSameDeadUrl(it.first, failedUrl) }

        suspend fun byNumber(): Pair<String, Int>? {
            if (id.isEmpty()) return null
            // The number of a file already says which episode it is
            if (isFile) return usable(tryCreateLinkScored(type, "/media/file_$id.mpg", "", isEpisode = false, maxVariants = 2, deadlineMs = deadlineMs))
            if (portalListsFiles || isFlagTrue(row, "is_episode") || isFlagTrue(row, "is_season")) return null
            return usable(tryCreateLinkScored(type, "/media/file_$id.mpg", seriesNum, isEpisode, maxVariants = if (isEpisode) 3 else 2, deadlineMs = deadlineMs))
        }
        suspend fun byAddress(): Pair<String, Int>? =
            if (cmd.isEmpty()) null else usable(tryCreateLinkScored(type, cmd, seriesNum, isEpisode, maxVariants = cmdVariants, deadlineMs = deadlineMs))

        if (!isFile || fileNumbersRefused) {
            byAddress()?.let { return it }
            return byNumber()?.also { if (isFile) fileNumbersRefused = false }
        }
        byNumber()?.let { return it }
        return byAddress()?.also { fileNumbersRefused = true }
    }

    private fun extractHttpUrl(raw: String): String {
        var s = raw.replace("\\/", "/").trim()
        if (s.isEmpty()) return ""
        val idx = s.indexOf("http://", ignoreCase = true).takeIf { it >= 0 }
            ?: s.indexOf("https://", ignoreCase = true).takeIf { it >= 0 }
            ?: s.indexOf("rtsp://", ignoreCase = true)
        if (idx >= 0) {
            s = s.substring(idx).trim()
        } else {
            // Strip leading player prefixes like "ffmpeg ", "auto ", "ffrt " for relative URLs
            val stripped = s.replace(Regex("^(?:ffmpeg|ffrt\\d*|auto|solution)\\s+", RegexOption.IGNORE_CASE), "").trim()
            if (stripped.startsWith("//")) {
                s = "http:$stripped"
            } else if (stripped.startsWith("/") && !stripped.startsWith("/media/file_", ignoreCase = true)) {
                s = runCatching {
                    val portalUri = URI(endpointUrl)
                    "${portalUri.scheme}://${portalUri.authority}$stripped"
                }.getOrDefault("")
            } else {
                return ""
            }
        }
        val spaceIdx = s.indexOf(' ')
        if (spaceIdx > 0) {
            val tail = s.substring(spaceIdx + 1).trim()
            if (tail.startsWith("-") || tail.startsWith("http", true)) {
                s = s.substring(0, spaceIdx)
            } else {
                s = s.replace(" ", "%20")
            }
        }
        if (s.startsWith("http://localhost", true) || s.startsWith("http://127.0.0.1", true)) {
            runCatching {
                val portalUri = URI(endpointUrl)
                val targetUri = URI(s)
                val pathAndQuery = (targetUri.rawPath ?: "") + (targetUri.rawQuery?.let { "?$it" } ?: "")
                s = "${portalUri.scheme}://${portalUri.authority}$pathAndQuery"
            }
        }
        return s.trim()
    }

    private fun resolveAbsoluteUrl(raw: String): String = resolveAssetUrl(raw, "misc/logos/320/")

    private fun resolveAssetUrl(raw: String, defaultSubDir: String): String {
        var s = raw.replace("\\/", "/").trim()
        if (s.isEmpty()) return ""
        if (s.startsWith("//")) s = "http:$s"
        if (s.startsWith("http://", true) || s.startsWith("https://", true)) {
            if (s.startsWith("http://localhost", true) || s.startsWith("http://127.0.0.1", true)) {
                return runCatching {
                    val pUri = URI(endpointUrl)
                    val tUri = URI(s)
                    val pq = (tUri.rawPath ?: "") + (tUri.rawQuery?.let { "?$it" } ?: "")
                    "${pUri.scheme}://${pUri.authority}$pq"
                }.getOrDefault(s)
            }
            return s
        }
        return try {
            val u = URI(endpointUrl)
            val path = if (!s.contains('/')) {
                val basePath = (u.rawPath ?: "/portal.php").replace("/server/load.php", "/portal.php")
                val dir = basePath.substringBeforeLast('/', "") + "/"
                "$dir$defaultSubDir$s"
            } else {
                "/${s.trimStart('/')}"
            }
            "${u.scheme}://${u.authority}$path"
        } catch (_: Exception) {
            s
        }
    }

    override suspend fun resolveLiveUrl(channel: ChannelItem): Pair<String, Map<String, String>> {
        var url = runCatching { tryCreateLink("itv", channel.cmd) }.getOrDefault("")
        if (url.isEmpty()) {
            refreshSession()
            url = runCatching { tryCreateLink("itv", channel.cmd) }.getOrDefault("")
        }
        if (url.isEmpty()) url = extractHttpUrl(channel.cmd)
        if (url.isEmpty()) throw IllegalStateException("Portal did not return a playable stream URL for ${channel.name}")
        return url to buildStreamHeaders()
    }

    // Fallback for Stalker /c/ portals where create_link returns HTTP 405 — try direct cmd URL or refreshed token!
    suspend fun resolveLiveFallbackAfter405(channel: ChannelItem, failedUrl: String): Pair<String, Map<String, String>>? {
        val direct = extractHttpUrl(channel.cmd)
        if (direct.isNotEmpty() && direct != failedUrl) {
            return direct to buildStreamHeaders()
        }
        refreshSession()
        val fresh = runCatching { tryCreateLink("itv", channel.cmd) }.getOrDefault("")
        if (fresh.isNotEmpty() && fresh != failedUrl) {
            return fresh to buildStreamHeaders()
        }
        return null
    }

    private fun tryDecodeBase64CmdUrl(rawCmd: String): String {
        val s = rawCmd.trim()
        if (s.length < 12 || s.contains("://") || s.contains('/')) return ""
        return runCatching {
            val decoded = String(Base64.decode(s, Base64.DEFAULT), Charsets.UTF_8).trim()
            val direct = extractHttpUrl(decoded)
            if (direct.isNotEmpty()) return direct
            if (decoded.startsWith("{")) {
                val obj = JSONObject(decoded)
                val inner = obj.optString("cmd", obj.optString("url", ""))
                extractHttpUrl(inner)
            } else ""
        }.getOrDefault("")
    }

    private fun isSameDeadUrl(candidate: String, failedUrl: String): Boolean {
        if (failedUrl.isBlank() || candidate.isBlank()) return false
        return candidate.trim().equals(failedUrl.trim(), ignoreCase = true)
    }

    suspend fun resolveVodForceFresh(item: VodItem, failedUrl: String = ""): Pair<String, Map<String, String>> {
        recordRecipeFailureAndSelfHeal()
        refreshSession()
        return resolveVodUrlInternal(item, failedUrl = failedUrl, flipMethod = true)
    }

    suspend fun resolveEpisodeForceFresh(episode: EpisodeItem, failedUrl: String = ""): Pair<String, Map<String, String>> {
        recordRecipeFailureAndSelfHeal()
        refreshSession()
        return resolveEpisodeUrlInternal(episode, failedUrl = failedUrl, flipMethod = true)
    }

    override suspend fun resolveVodUrl(item: VodItem): Pair<String, Map<String, String>> {
        unansweredCmds.clear()
        return resolveVodUrlInternal(item, failedUrl = "", flipMethod = false)
    }

    private suspend fun resolveVodUrlInternal(
        item: VodItem,
        failedUrl: String,
        flipMethod: Boolean
    ): Pair<String, Map<String, String>> {
        val startMs = System.currentTimeMillis()
        var deadlineMs = startMs + 22_000L
        var unsignedFallback = ""
        val baseId = item.id.substringBefore(':').trim()
        val learnedFile = synchronized(recipeLock) { learnedVodUsesFileLookup }
        // On 403 fallback, flip strategy (if rawCmd produced a 403 link, force Ministra v5 file_id lookup next!)
        val preferFileLookup = if (flipMethod && !portalListsFiles) !learnedFile else learnedFile

        fun rememberUnsigned(raw: String) {
            // "/media/12.mpg" is a number inside the portal and not an address
            if (unsignedFallback.isNotEmpty() || raw.isBlank() || !raw.contains("://") && raw.contains("/media/")) return
            val d = extractHttpUrl(raw).ifEmpty { tryDecodeBase64CmdUrl(raw) }
            if (d.isNotEmpty() && !isSameDeadUrl(d, failedUrl)) unsignedFallback = d
        }

        suspend fun tryRawCmd(isRetry: Boolean): String {
            val rawCmd = item.cmd.trim()
            if (rawCmd.isEmpty() || System.currentTimeMillis() >= deadlineMs) return ""
            rememberUnsigned(rawCmd)
            val (u, winVar) = tryCreateLinkScored("vod", rawCmd, "", isEpisode = false, maxVariants = if (isRetry) 2 else 3, fast = true, deadlineMs = deadlineMs)
            if (u.isNotEmpty() && !isSameDeadUrl(u, failedUrl)) {
                synchronized(recipeLock) { learnedVodVariant = winVar; learnedVodUsesFileLookup = false }; recordRecipeSuccess()
                return u
            }
            return ""
        }

        suspend fun tryFileLookup(isRetry: Boolean): String {
            if (item.id.isBlank() || System.currentTimeMillis() >= deadlineMs) return ""
            val idCandidates = LinkedHashSet<String>().apply {
                add(item.id)
                if (baseId.isNotEmpty() && baseId != item.id) add(baseId)
            }
            for (mid in idCandidates) {
                if (System.currentTimeMillis() >= deadlineMs) break
                val fileRows = runCatching {
                    extractArray(callJsFast("vod", "get_ordered_list", "movie_id" to mid, "season_id" to "0", "episode_id" to "0", "p" to "1"))
                }.getOrDefault(emptyList())
                if (fileRows.isEmpty() || isLikelyCatalogDump(fileRows, mid)) continue

                val matchingFiles = fileRows.filter { r ->
                    val vId = r.optString("video_id", r.optString("movie_id", "")).trim()
                    val rId = r.optString("id", "").trim()
                    (vId.isEmpty() || vId == item.id || vId == baseId) && (
                        vId == item.id || vId == baseId ||
                            rId == item.id || rId == baseId ||
                            rId.startsWith("$mid:") ||
                            isFlagTrue(r, "is_file") ||
                            (!r.has("category_id") && !r.has("screenshot_uri")) ||
                            (fileRows.size == 1 && !r.has("category_id"))
                        )
                }.ifEmpty { fileRows }

                // After a refusal the second copy goes first, when there is one
                for (row in matchingFiles.take(2).let { if (flipMethod) it.reversed() else it }) {
                    if (System.currentTimeMillis() >= deadlineMs) break
                    rememberUnsigned(row.optString("cmd", "").trim())
                    val (u, winVar) = linkForRow("vod", row, "", isEpisode = false, cmdVariants = if (isRetry) 2 else 3, failedUrl, deadlineMs) ?: continue
                    synchronized(recipeLock) { learnedVodVariant = winVar; learnedVodUsesFileLookup = true }; recordRecipeSuccess()
                    return u
                }
            }
            return ""
        }

        suspend fun runPass(isRetry: Boolean): String {
            val rawCmd = item.cmd.trim()
            val isConcrete = rawCmd.contains("http://", true) ||
                rawCmd.contains("https://", true) ||
                rawCmd.contains("/media/file_", true) ||
                (rawCmd.length >= 16 && !rawCmd.contains('/') && !rawCmd.contains(' '))

            if (preferFileLookup) {
                val r1 = tryFileLookup(isRetry)
                if (r1.isNotEmpty()) return r1
                val r2 = tryRawCmd(isRetry)
                if (r2.isNotEmpty()) return r2
            } else {
                // On /stalker_portal/c portals (like zen4k), try file lookup first if rawCmd looks like a base64 token or non-http
                val preferFileFirstForMinistra = endpointUrl.contains("stalker_portal", true) && !rawCmd.startsWith("/media/file_", true)
                if (preferFileFirstForMinistra) {
                    val r1 = tryFileLookup(isRetry)
                    if (r1.isNotEmpty()) return r1
                    val r2 = tryRawCmd(isRetry)
                    if (r2.isNotEmpty()) return r2
                } else {
                    if (isConcrete) {
                        val r1 = tryRawCmd(isRetry)
                        if (r1.isNotEmpty()) return r1
                    }
                    val r2 = tryFileLookup(isRetry)
                    if (r2.isNotEmpty()) return r2
                    if (rawCmd.isNotEmpty() && !isConcrete) {
                        val r3 = tryRawCmd(isRetry)
                        if (r3.isNotEmpty()) return r3
                    }
                }
            }

            if (baseId.isNotBlank() && !portalListsFiles && System.currentTimeMillis() < deadlineMs) {
                val (u, winVar) = tryCreateLinkScored("vod", "/media/file_$baseId.mpg", "", isEpisode = false, maxVariants = 2, fast = true, deadlineMs = deadlineMs)
                if (u.isNotEmpty() && !isSameDeadUrl(u, failedUrl)) {
                    synchronized(recipeLock) { learnedVodVariant = winVar }
                    return u
                }
            }
            return ""
        }

        var resolved = runPass(isRetry = false)
        val needRefresh = !flipMethod && (resolved.isEmpty() ||
            (!hasStreamAuthToken(resolved) && resolved.equals(unsignedFallback, ignoreCase = true)))
        if (needRefresh && System.currentTimeMillis() - startMs < 18_000L) {
            deadlineMs = System.currentTimeMillis() + 12_000L
            refreshSession()
            val refreshed = runPass(isRetry = true)
            if (refreshed.isNotEmpty()) resolved = refreshed
        }
        if (resolved.isEmpty()) resolved = unsignedFallback
        if (resolved.isEmpty()) {
            throw IllegalStateException(noLinkText("Portal did not return a playable VOD URL for ${item.name}"))
        }
        return resolved to buildStreamHeaders()
    }

    private fun noLinkText(text: String): String = if (lastLinkError.isEmpty()) text else "$text (${lastLinkError.take(40)})"

    override suspend fun resolveEpisodeUrl(episode: EpisodeItem): Pair<String, Map<String, String>> {
        unansweredCmds.clear()
        return resolveEpisodeUrlInternal(episode, failedUrl = "", flipMethod = false)
    }

    private suspend fun resolveEpisodeUrlInternal(
        episode: EpisodeItem,
        failedUrl: String,
        flipMethod: Boolean
    ): Pair<String, Map<String, String>> {
        val startMs = System.currentTimeMillis()
        var deadlineMs = startMs + 22_000L
        var unsignedFallback = ""
        val epNum = episode.episodeNumber.toString()
        val isSyntheticEpId = episode.id.contains("_ep_") || episode.id.contains("_p")
        val baseSeriesId = episode.seriesId.substringBefore(':').trim()
        val baseSeasonId = episode.seasonId.substringBefore(':').trim()

        // If this series was opened from VOD catalog (e.g., zen4k ENGLISH | TV SERIES inside VOD), try "vod" module FIRST!
        val cameFromVodCatalog = synchronized(knownVod) {
            knownVod.containsKey(episode.seriesId) || (baseSeriesId.isNotEmpty() && knownVod.containsKey(baseSeriesId))
        }
        val (learnedMod, learnedFile) = synchronized(recipeLock) {
            learnedEpModule to learnedEpUsesFileLookup
        }
        val primary = when {
            learnedMod.isNotBlank() -> learnedMod
            seriesUsesVodModule || cameFromVodCatalog -> "vod"
            else -> "series"
        }
        val secondary = if (primary == "vod") "series" else "vod"
        val modules = listOf(primary, secondary)

        val parentSeriesCmd = synchronized(knownSeries) { knownSeries[episode.seriesId]?.cmd?.trim().orEmpty() }
            .ifEmpty { synchronized(knownVod) { knownVod[episode.seriesId]?.cmd?.trim().orEmpty() } }

        // If episode has a concrete cmd (e.g. seasonCmd from series=[1,2,3...]), try create_link(cmd, series=epNum) FIRST unless flipped!
        val hasDirectCmd = episode.cmd.isNotBlank() || parentSeriesCmd.isNotBlank()
        // An episode with a number of its own and only the number of the whole series as cmd is played by its file (Ministra 5)
        val onlyVideoNumber = !isSyntheticEpId && episode.id.isNotBlank() &&
            listOf(episode.cmd.trim(), parentSeriesCmd).filter { it.isNotEmpty() }.all { Regex("^(?:\\w+\\s+)?/media/\\d+\\.\\w+$").matches(it) }
        val fileFirst = learnedFile || !hasDirectCmd || onlyVideoNumber
        val preferFileLookup = if (flipMethod && !portalListsFiles) !fileFirst else fileFirst

        fun rememberUnsigned(raw: String) {
            // "/media/12.mpg" is a number inside the portal and not an address
            if (unsignedFallback.isNotEmpty() || raw.isBlank() || !raw.contains("://") && raw.contains("/media/")) return
            val d = extractHttpUrl(raw).ifEmpty { tryDecodeBase64CmdUrl(raw) }
            if (d.isNotEmpty() && !isSameDeadUrl(d, failedUrl)) unsignedFallback = d
        }

        suspend fun tryRowsForCreateLink(mod: String, rows: List<JSONObject>, isRetry: Boolean): String {
            for (r in rows.take(2).let { if (flipMethod) it.reversed() else it }) {
                if (System.currentTimeMillis() >= deadlineMs) break
                rememberUnsigned(r.optString("cmd", "").trim())
                val isFile = isFileRow(r)
                val (u, winVar) = linkForRow(mod, r, epNum, isEpisode = true, cmdVariants = if (isRetry) 2 else 4, failedUrl, deadlineMs) ?: continue
                synchronized(recipeLock) { if (!isFile) learnedEpVariant = winVar; learnedEpModule = mod; learnedEpUsesFileLookup = true }; recordRecipeSuccess()
                return u
            }
            return ""
        }

        suspend fun tryEpRawCmd(isRetry: Boolean): String {
            val cmdCandidates = LinkedHashSet<String>().apply {
                if (episode.cmd.isNotBlank()) add(episode.cmd.trim())
                if (parentSeriesCmd.isNotBlank()) add(parentSeriesCmd)
            }
            if (cmdCandidates.isEmpty() || System.currentTimeMillis() >= deadlineMs) return ""
            val mods = if (isRetry) listOf(primary) else modules
            for (rawCmd in cmdCandidates) {
                rememberUnsigned(rawCmd)
                for (mod in mods) {
                    if (System.currentTimeMillis() >= deadlineMs) break
                    val (u, winVar) = tryCreateLinkScored(mod, rawCmd, epNum, isEpisode = true, maxVariants = if (isRetry) 2 else 4, fast = true, deadlineMs = deadlineMs)
                    if (u.isNotEmpty() && !isSameDeadUrl(u, failedUrl)) {
                        synchronized(recipeLock) { learnedEpVariant = winVar; learnedEpModule = mod; learnedEpUsesFileLookup = false }; recordRecipeSuccess()
                        return u
                    }
                }
            }
            return ""
        }

        suspend fun tryEpFileLookup(isRetry: Boolean): String {
            if (episode.seriesId.isBlank() || System.currentTimeMillis() >= deadlineMs) return ""
            val mods = if (isRetry) listOf(primary) else modules
            val movieIds = LinkedHashSet<String>().apply {
                add(episode.seriesId)
                if (baseSeriesId.isNotEmpty() && baseSeriesId != episode.seriesId) add(baseSeriesId)
            }
            val seasonIds = LinkedHashSet<String>().apply {
                if (episode.seasonId.isNotBlank()) add(episode.seasonId)
                else add(episode.seasonNumber.toString())
                if (baseSeasonId.isNotEmpty() && baseSeasonId != episode.seasonId) add(baseSeasonId)
            }

            // Cap total lookup calls so we NEVER starve tryEpRawCmd or the secondary module!
            var lookupBudget = if (isRetry) 3 else 6
            for (mod in mods) {
                for (mid in movieIds) {
                    for (sid in seasonIds) {
                        if (lookupBudget <= 0 || System.currentTimeMillis() >= deadlineMs) return ""
                        // 1. Direct episode_id -> file row lookup (only if we have a real portal episode_id)
                        if (!isSyntheticEpId && episode.id.isNotBlank()) {
                            lookupBudget--
                            val fRows = runCatching {
                                extractArray(callJsFast(mod, "get_ordered_list", "movie_id" to mid, "season_id" to sid, "episode_id" to episode.id, "p" to "1"))
                            }.getOrDefault(emptyList())
                            if (fRows.isNotEmpty() && !isLikelyCatalogDump(fRows, mid)) {
                                val u = tryRowsForCreateLink(mod, fRows, isRetry)
                                if (u.isNotEmpty()) return u
                            }
                        }
                        if (lookupBudget <= 0 || System.currentTimeMillis() >= deadlineMs) return ""
                        // 2. Season episodes listing (episode_id=0) -> find matching episode number -> get its file/cmd!
                        lookupBudget--
                        val epRows = runCatching {
                            extractArray(callJsFast(mod, "get_ordered_list", "movie_id" to mid, "season_id" to sid, "episode_id" to "0", "p" to "1"))
                        }.getOrDefault(emptyList())
                        if (epRows.isNotEmpty() && !isLikelyCatalogDump(epRows, mid)) {
                            val matched = epRows.firstOrNull { r ->
                                val n = r.optInt("series_number", r.optInt("episode", r.optInt("episode_number", -1)))
                                n == episode.episodeNumber || r.optString("id", "").trim() == episode.id
                            } ?: epRows.getOrNull((episode.episodeNumber - 1).coerceAtLeast(0))
                            if (matched != null) {
                                val u = tryRowsForCreateLink(mod, listOf(matched), isRetry)
                                if (u.isNotEmpty()) return u
                                val realEpId = matched.optString("id", "").trim()
                                if (realEpId.isNotEmpty() && realEpId != episode.id && lookupBudget > 0 && System.currentTimeMillis() < deadlineMs) {
                                    lookupBudget--
                                    val fRows2 = runCatching {
                                        extractArray(callJsFast(mod, "get_ordered_list", "movie_id" to mid, "season_id" to sid, "episode_id" to realEpId, "p" to "1"))
                                    }.getOrDefault(emptyList())
                                    if (fRows2.isNotEmpty() && !isLikelyCatalogDump(fRows2, mid)) {
                                        val u2 = tryRowsForCreateLink(mod, fRows2, isRetry)
                                        if (u2.isNotEmpty()) return u2
                                    }
                                }
                            }
                        }
                    }
                }
            }
            return ""
        }

        suspend fun runPass(isRetry: Boolean): String {
            if (preferFileLookup) {
                val r1 = tryEpFileLookup(isRetry)
                if (r1.isNotEmpty()) return r1
                val r2 = tryEpRawCmd(isRetry)
                if (r2.isNotEmpty()) return r2
            } else {
                val r1 = tryEpRawCmd(isRetry)
                if (r1.isNotEmpty()) return r1
                val r2 = tryEpFileLookup(isRetry)
                if (r2.isNotEmpty()) return r2
            }

            // Classic /media/file_<id>.mpg fallbacks (try real episode id, then parent series id with series=epNum!)
            if (portalListsFiles) return ""
            val fileIdCandidates = LinkedHashSet<String>().apply {
                if (episode.id.isNotBlank() && !isSyntheticEpId) add(episode.id.substringBefore(':'))
                if (baseSeriesId.isNotBlank()) add(baseSeriesId)
            }
            val mods = if (isRetry) listOf(primary) else modules
            for (fid in fileIdCandidates) {
                for (mod in mods) {
                    if (System.currentTimeMillis() >= deadlineMs) break
                    val (u, winVar) = tryCreateLinkScored(mod, "/media/file_$fid.mpg", epNum, isEpisode = true, maxVariants = 3, fast = true, deadlineMs = deadlineMs)
                    if (u.isNotEmpty() && !isSameDeadUrl(u, failedUrl)) {
                        synchronized(recipeLock) { learnedEpVariant = winVar; learnedEpModule = mod }
                        return u
                    }
                }
            }
            return ""
        }

        var resolved = runPass(isRetry = false)
        val needRefresh = !flipMethod && (resolved.isEmpty() ||
            (!hasStreamAuthToken(resolved) && resolved.equals(unsignedFallback, ignoreCase = true)))
        if (needRefresh && System.currentTimeMillis() - startMs < 18_000L) {
            deadlineMs = System.currentTimeMillis() + 12_000L
            refreshSession()
            val refreshed = runPass(isRetry = true)
            if (refreshed.isNotEmpty()) resolved = refreshed
        }
        if (resolved.isEmpty()) resolved = unsignedFallback
        if (resolved.isEmpty()) throw IllegalStateException(noLinkText("Portal did not return a playable episode URL"))
        return resolved to buildStreamHeaders()
    }

    override suspend fun getRadioChannels(): List<ChannelItem> {
        val out = ArrayList<ChannelItem>()
        val seen = HashSet<String>()

        fun parseRadioRow(r: JSONObject): ChannelItem? {
            val id = r.optString("id", "").trim()
            val cmd = r.optString("cmd", "").trim()
            if (id.isEmpty() || cmd.isEmpty()) return null
            val name = SharedHttp.pickCleanTitle(
                r.optString("name", ""),
                r.optString("title", ""),
                fallback = "Radio $id"
            )
            val rawGroup = r.optString("genre_name", "")
                .ifBlank { r.optString("category_name", "") }
                .ifBlank { r.optString("country", "") }
                .trim()
            val detectedCountry = ChannelNormalizer.detectCountry(name, rawGroup, "")
            val catName = when {
                rawGroup.isNotEmpty() -> rawGroup
                detectedCountry.isNotEmpty() -> detectedCountry
                else -> "Radio"
            }
            return ChannelItem(
                serverId = serverId,
                id = "radio_$id",
                name = name,
                categoryId = catName,
                categoryName = catName,
                logoUrl = resolveAbsoluteUrl(r.optString("logo", "")),
                cmd = cmd,
                tvgName = name,
                countryHint = detectedCountry,
                isSports = false,
                isRadio = true
            )
        }

        val bulkRows = runCatching { extractArray(callJs("radio", "get_all_channels")) }.getOrDefault(emptyList())
        if (bulkRows.isNotEmpty()) {
            for (r in bulkRows) {
                parseRadioRow(r)?.let { if (seen.add(it.id)) out.add(it) }
            }
        } else {
            for (page in 1..12) {
                val rows = runCatching {
                    extractArray(callJs("radio", "get_ordered_list", "p" to page.toString(), "sortby" to "number"))
                }.getOrDefault(emptyList())
                if (rows.isEmpty()) break
                var added = 0
                for (r in rows) {
                    parseRadioRow(r)?.let { if (seen.add(it.id)) { out.add(it); added++ } }
                }
                if (added == 0 || rows.size < 14) break
            }
        }

        for (ch in cachedLive) {
            val catLow = ch.categoryName.lowercase(Locale.ROOT)
            val nameLow = ch.name.lowercase(Locale.ROOT)
            if (catLow.contains("radio") || catLow.contains("רדיו") || nameLow.startsWith("radio ")) {
                val group = ch.categoryName.ifBlank { ch.countryHint.ifBlank { "Radio" } }
                if (seen.add(ch.id)) {
                    out.add(ch.copy(categoryId = group, categoryName = group, isRadio = true))
                }
            }
        }
        return out
    }

    override suspend fun resolveRadioUrl(channel: ChannelItem): Pair<String, Map<String, String>> {
        val headers = buildStreamHeaders()
        suspend fun attempt(): String {
            var u = tryCreateLink("radio", channel.cmd)
            if (u.isNotEmpty()) return u
            u = tryCreateLink("itv", channel.cmd)
            if (u.isNotEmpty()) return u
            return extractHttpUrl(channel.cmd)
        }
        var url = attempt()
        if (url.isEmpty()) {
            refreshSession()
            url = attempt()
        }
        if (url.isEmpty()) throw IllegalStateException("Portal did not return a playable radio URL for ${channel.name}")
        return url to headers
    }

    // Bulk Provider EPG fetch (so Stalker EPG schedules are also searchable in Live TV!)
    override suspend fun fetchBulkProviderEpg(): Map<String, List<EpgProgram>> {
        val result = HashMap<String, MutableList<EpgProgram>>()
        try {
            val js = callJs("itv", "get_epg_info", "period" to "12")
            collectBulkEpg(js, null, result, 0)
            result.values.forEach { it.sortBy { p -> p.startUtcMs } }
        } catch (_: Exception) {
        }
        return result
    }

    private fun collectBulkEpg(value: Any?, channelId: String?, result: HashMap<String, MutableList<EpgProgram>>, depth: Int) {
        if (depth > 6 || value == null) return
        when (value) {
            is JSONArray -> {
                for (i in 0 until value.length()) {
                    collectBulkEpg(value.opt(i), channelId, result, depth + 1)
                }
            }
            is JSONObject -> {
                val chId = value.optString("ch_id", value.optString("channel_id", "")).trim().ifEmpty { channelId ?: "" }
                val parsed = parseSingleStalkerEpgRow(value)
                if (parsed != null && chId.isNotEmpty()) {
                    result.getOrPut(chId) { ArrayList() }.add(parsed)
                    return
                }
                for (wrapper in listOf("data", "epg", "programs", "programmes")) {
                    if (value.has(wrapper)) {
                        collectBulkEpg(value.opt(wrapper), chId.ifEmpty { value.optString("id", "").trim() }, result, depth + 1)
                        return
                    }
                }
                val keys = value.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = value.opt(k)
                    if (v is JSONObject || v is JSONArray) {
                        collectBulkEpg(v, chId.ifEmpty { k }, result, depth + 1)
                    }
                }
            }
        }
    }

    override suspend fun fetchChannelShortEpg(channel: ChannelItem): List<EpgProgram> {
        return try {
            val rows = extractArray(callJs("itv", "get_short_epg", "ch_id" to channel.id, "size" to "12"))
            parseStalkerEpgRows(rows)
        } catch (_: Exception) {
            emptyList()
        }
    }

    override val tellsPast: Boolean get() = true

    // The table of the whole guide answers for ten channels and several days at once. The table of one channel
    // gives ten programs in every answer, so it takes a dozen questions. Null while it is not known whether the first one works here.
    @Volatile private var guideTableWorks: Boolean? = null
    private val guideTableDoubts = AtomicInteger(0)

    override suspend fun fetchPast(channel: ChannelItem, sinceMs: Long): Map<String, List<EpgProgram>> {
        if (guideTableWorks != false) {
            val answer = runCatching { readGuideTable(channel, sinceMs) }
            currentCoroutineContext().ensureActive()
            if (guideTableWorks == true) return answer.getOrThrow()
            val rows = answer.getOrNull()
            val now = System.currentTimeMillis()
            // Some portals answer only with what is on now
            if (rows?.get(channel.id).orEmpty().any { it.endUtcMs < now - 3 * 3_600_000L && !ChannelNormalizer.isPlaceholderProgramTitle(it.title) }) {
                guideTableWorks = true
                return rows!!
            }
        }
        val programs = readDays(channel, sinceMs)
        if (guideTableWorks == null && (programs.isNotEmpty() || guideTableDoubts.incrementAndGet() >= 3)) guideTableWorks = false
        return mapOf(channel.id to programs)
    }

    private suspend fun readGuideTable(channel: ChannelItem, sinceMs: Long): Map<String, List<EpgProgram>> {
        // The portal reads these hours by its own clock, which may be of another country
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val away = 12 * 3_600_000L
        val js = callJsArchiveFast(
            "epg", "get_data_table",
            "from" to fmt.format(Date(sinceMs - away)), "to" to fmt.format(Date(System.currentTimeMillis() + away)),
            "ch_id" to channel.id, "fav" to "0", "p" to "0" // page 0 is the one with this channel
        ) ?: throw IOException("No answer")
        val out = HashMap<String, List<EpgProgram>>()
        for (row in extractArray(js)) {
            val id = row.optString("ch_id", "").trim()
            val programs = when (val epg = row.opt("epg")) {
                is JSONArray -> (0 until epg.length()).mapNotNull { epg.optJSONObject(it) }
                is JSONObject -> epg.keys().asSequence().mapNotNull { epg.optJSONObject(it) }.toList()
                else -> continue
            }
            if (id.isNotEmpty()) out[id] = parseStalkerEpgRows(programs)
        }
        return out
    }

    private suspend fun readDay(channelId: String, day: String): List<EpgProgram> {
        val out = LinkedHashMap<String, EpgProgram>()
        var rowsRead = 0
        for (page in 1..8) {
            val answer = runCatching { callJsArchiveFast("epg", "get_simple_data_table", "ch_id" to channelId, "date" to day, "p" to page.toString()) }
            currentCoroutineContext().ensureActive()
            val js = answer.getOrNull() ?: if (page == 1) throw IOException("No answer", answer.exceptionOrNull()) else break
            val rows = extractArray(js)
            val before = out.size
            for (p in parseStalkerEpgRows(rows)) out.putIfAbsent("${p.startUtcMs}|${p.providerProgramId.ifBlank { p.title }}", p)
            rowsRead += rows.size
            val total = (js as? JSONObject)?.optInt("total_items", 0) ?: 0
            val pageSize = ((js as? JSONObject)?.optInt("max_page_items", 0) ?: 0).takeIf { it > 0 } ?: 10
            if (out.size == before || rows.size < pageSize || total in 1..rowsRead) break
        }
        return out.values.toList()
    }

    private suspend fun readDays(channel: ChannelItem, sinceMs: Long): List<EpgProgram> = coroutineScope {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val day = Calendar.getInstance()
        val today = readDay(channel.id, fmt.format(day.time))
        // No real guide today means that there is none for the days before
        if (ChannelNormalizer.isPlaceholderCatchupList(today)) return@coroutineScope emptyList()
        val before = ArrayList<String>()
        val first = fmt.format(Date(sinceMs))
        while (fmt.format(day.time) > first) {
            day.add(Calendar.DAY_OF_YEAR, -1)
            before.add(fmt.format(day.time))
        }
        (before.map { async { runCatching { readDay(channel.id, it) }.getOrDefault(emptyList()) } }.awaitAll().flatten() + today)
            .distinctBy { "${it.startUtcMs}|${it.providerProgramId.ifBlank { it.title }}" }
            .sortedBy { it.startUtcMs }
    }

    override suspend fun fetchCatchupPrograms(channel: ChannelItem): List<EpgProgram> {
        val out = ArrayList<EpgProgram>()
        val seen = HashSet<String>()
        val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val cal = Calendar.getInstance()
        val daysBack = ((channel.archiveHours / 24).coerceIn(1, 5))
        for (d in 0..daysBack) {
            val target = Calendar.getInstance().apply {
                timeInMillis = cal.timeInMillis
                add(Calendar.DAY_OF_YEAR, -d)
            }
            val dateStr = dateFmt.format(target.time)
            for (page in 1..8) {
                val rows = runCatching {
                    extractArray(callJs("epg", "get_simple_data_table", "ch_id" to channel.id, "date" to dateStr, "p" to page.toString()))
                }.getOrDefault(emptyList())
                if (rows.isEmpty()) break
                val parsed = parseStalkerEpgRows(rows)
                var added = 0
                for (p in parsed) {
                    val key = "${p.startUtcMs}|${p.providerProgramId.ifBlank { p.title }}"
                    if (seen.add(key)) { out.add(p); added++ }
                }
                if (added == 0 || rows.size < 10) break
            }
        }
        val now = System.currentTimeMillis()
        return out.filter { it.endUtcMs <= now }.sortedByDescending { it.startUtcMs }
    }

    override suspend fun resolveCatchupUrl(channel: ChannelItem, program: EpgProgram): Pair<String, Map<String, String>>? {
        val cmdCandidates = ArrayList<String>()
        if (program.providerCmd.isNotBlank()) cmdCandidates.add(program.providerCmd.trim())
        if (program.providerProgramId.isNotBlank()) cmdCandidates.add("auto /media/${program.providerProgramId.trim()}.mpg")

        for (c in cmdCandidates) {
            for (reqType in listOf("tv_archive", "itv")) {
                val u = runCatching { tryCreateLink(reqType, c, "") }.getOrDefault("")
                if (u.isNotEmpty()) return u to buildStreamHeaders()
            }
        }

        val liveUrl = runCatching { resolveLiveUrl(channel).first }.getOrDefault("")
        val m = Regex("^(https?://[^/]+)(?:/live)?/([^/]+)/([^/]+)/(\\d+)(?:\\.([a-z0-9]+))?", RegexOption.IGNORE_CASE).find(liveUrl)
        if (m != null) {
            val durMin = ((program.endUtcMs - program.startUtcMs) / 60_000L).coerceAtLeast(5L)
            val fmt = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            val startStr = fmt.format(Date(program.startUtcMs))
            val ext = m.groupValues[5].ifBlank { "ts" }
            val url = "${m.groupValues[1]}/timeshift/${m.groupValues[2]}/${m.groupValues[3]}/$durMin/$startStr/${m.groupValues[4]}.$ext"
            return url to buildStreamHeaders()
        }
        return null
    }

    private fun parseSingleStalkerEpgRow(r: JSONObject): EpgProgram? {
        // Making this for every one of thousands of programs takes long, and most portals give the time as a number
        val fmt by lazy(LazyThreadSafetyMode.NONE) { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") } }
        val startMs = r.optLong("start_timestamp", 0L).takeIf { it > 0L }?.times(1000L)
            ?: runCatching { fmt.parse(r.optString("time", ""))?.time }.getOrNull() ?: return null
        var stopMs = r.optLong("stop_timestamp", 0L).takeIf { it > 0L }?.times(1000L)
            ?: runCatching { fmt.parse(r.optString("time_to", ""))?.time }.getOrNull() ?: 0L
        val durSec = r.optLong("duration", 0L)
        if (stopMs <= startMs && durSec in 60L..86400L) stopMs = startMs + durSec * 1000L
        val title = r.optString("name", r.optString("title", "")).trim()
        if (title.isEmpty() || stopMs <= startMs) return null
        return EpgProgram(
            startUtcMs = startMs,
            endUtcMs = stopMs,
            title = title,
            description = r.optString("descr", r.optString("description", "")),
            category = r.optString("category", ""),
            sourceLabel = "Provider",
            providerProgramId = r.optString("id", ""),
            providerCmd = r.optString("cmd", "")
        )
    }

    private fun parseStalkerEpgRows(rows: List<JSONObject>): List<EpgProgram> {
        val out = ArrayList<EpgProgram>(rows.size)
        for (r in rows) {
            parseSingleStalkerEpgRow(r)?.let { out.add(it) }
        }
        return out.sortedBy { it.startUtcMs }
    }
}
