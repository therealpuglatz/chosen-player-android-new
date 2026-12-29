package com.chosenplayer.tv.sources

import com.chosenplayer.tv.epg.ChannelNormalizer
import com.chosenplayer.tv.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Locale

class M3uProvider(
    private val serverId: String,
    private val playlistUrl: String
) : SourceProvider {

    override val type: SourceType = SourceType.M3U
    override val expiryText: String = "M3U"
    override var providerEpgUrls: List<String> = emptyList()
        private set

    private var channels: List<ChannelItem> = emptyList()
    private var categories: List<CategoryInfo> = emptyList()
    private var movies: List<VodItem> = emptyList()
    private var movieCategories: List<CategoryInfo> = emptyList()

    // How to ask for the past, by the id of the channel
    private var archiveRules: Map<String, M3uArchiveRule> = emptyMap()

    /** Many lists come from an Xtream server, and it can be asked for what the list does not tell. */
    private val listServer: XtreamProvider? =
        if (playlistUrl.contains("get.php", ignoreCase = true) && playlistUrl.contains("username=", ignoreCase = true)) XtreamProvider(serverId, playlistUrl, "", "") else null
    private val otherServers = HashMap<String, XtreamProvider>()

    override var renamedChannelIds: Map<String, String> = emptyMap()
        private set

    override suspend fun connect(onProgress: (String) -> Unit) {
        onProgress("Downloading M3U playlist...")
        val text = withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url(playlistUrl.trim())
                .header("User-Agent", "ChosenPlayer/1.0 (AndroidTV)")
                .build()
            SharedHttp.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                resp.body?.string() ?: ""
            }
        }
        onProgress("Parsing M3U channels...")
        withContext(Dispatchers.Default) { parse(text) }
        // A list of many thousands takes long, and the screen must go on answering
        listServer?.let { withContext(Dispatchers.Default) { askForArchive(it) } }
    }

    /** The list works also without this answer. */
    private suspend fun askForArchive(server: XtreamProvider) {
        if (channels.none { serverOf(it) === server }) return
        val hours = try {
            server.readArchiveHours()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        val rules = HashMap(archiveRules)
        channels = channels.map { ch ->
            val there = M3uArchive.xtream(ch.streamUrl)
            val kept = if (there != null && serverOf(ch) === server) hours[there.id] else null
            if (kept == null) return@map ch
            rules[ch.id] = M3uArchiveRule("xc")
            ch.copy(hasArchive = true, archiveHours = kept)
        }
        archiveRules = rules
    }

    /** The Xtream server that sends this channel, if it is one. */
    private fun serverOf(channel: ChannelItem): XtreamProvider? {
        val address = M3uArchive.xtream(channel.streamUrl) ?: return null
        val user = decoded(address.user)
        val password = decoded(address.password)
        if (listServer?.isAccount(user, password) == true) return listServer
        return synchronized(otherServers) {
            otherServers.getOrPut("${address.server} $user $password") { XtreamProvider(serverId, address.server, user, password) }
        }
    }

    private fun decoded(text: String): String = runCatching { URLDecoder.decode(text.replace("+", "%2B"), "UTF-8") }.getOrDefault(text)

    private fun parse(text: String) {
        val lines = text.lines()
        val epgUrls = LinkedHashSet<String>()
        val catNames = LinkedHashSet<String>()
        val out = ArrayList<ChannelItem>()
        val files = ArrayList<ChannelItem>()
        val rules = HashMap<String, M3uArchiveRule>()
        // What the head of the list says is true for every channel that says nothing itself
        var listType = ""
        var listSource = ""
        var listDays: Int? = null

        var pendingExtinf: String? = null
        var idx = 0
        val renamed = HashMap<String, String>()
        val sameChannel = HashMap<String, Int>()

        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTM3U", ignoreCase = true)) {
                listType = archiveType(line)
                listSource = attr(line, "catchup-source")
                listDays = attr(line, "catchup-days").toIntOrNull()
                Regex("(?:url-tvg|x-tvg-url)\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
                    .findAll(line)
                    .forEach { m ->
                        m.groupValues[1].split(',').map { it.trim() }.filter { it.startsWith("http") }.forEach { epgUrls.add(it) }
                    }
                continue
            }
            if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                pendingExtinf = line
                continue
            }
            if (line.startsWith("#")) continue

            val ext = pendingExtinf ?: ""
            pendingExtinf = null
            idx++

            val tvgId = attr(ext, "tvg-id")
            val tvgName = attr(ext, "tvg-name")
            val logo = attr(ext, "tvg-logo")
            val group = attr(ext, "group-title").ifBlank { "General" }
            val name = ext.substringAfterLast(',', "").trim().ifBlank { tvgName.ifBlank { "Channel $idx" } }
            val ownDays = attr(ext, "catchup-days").toIntOrNull() ?: attr(ext, "tvg-rec").toIntOrNull() ?: attr(ext, "timeshift").toIntOrNull()
            val ownType = archiveType(ext)
            val archiveRule = if (ownDays == 0 && ownType.isEmpty()) null
            else M3uArchive.rule(ownType.ifEmpty { listType }, attr(ext, "catchup-source").ifEmpty { listSource }, ownDays ?: listDays, line)
            val archiveDays = (ownDays ?: listDays ?: 0).takeIf { it > 0 } ?: USUAL_ARCHIVE_DAYS

            // Until version 2.14 the id was the place in the list, so favorites moved to other channels when the list changed
            val base = stableId(name, group, tvgId)
            val copy = sameChannel.merge(base, 1, Int::plus)!!
            val id = if (copy == 1) base else "$base-$copy"
            renamed["m3u_$idx"] = id

            val isFile = isFile(line)
            if (!isFile) catNames.add(group)
            if (!isFile && archiveRule != null) rules[id] = archiveRule
            val target = if (isFile) files else out
            target.add(
                ChannelItem(
                    serverId = serverId,
                    id = id,
                    name = name,
                    categoryId = group,
                    categoryName = group,
                    logoUrl = logo,
                    streamUrl = line,
                    tvgId = tvgId,
                    tvgName = tvgName.ifBlank { name },
                    countryHint = ChannelNormalizer.detectCountry(name, group, tvgId),
                    isSports = ChannelNormalizer.isSportsChannel(name, group),
                    isRadio = attr(ext, "radio").equals("true", ignoreCase = true) || group.contains("radio", ignoreCase = true) || group.contains("רדיו"),
                    hasArchive = !isFile && archiveRule != null,
                    archiveHours = if (!isFile && archiveRule != null) archiveDays * 24 else 0
                )
            )
        }
        providerEpgUrls = epgUrls.toList()
        renamedChannelIds = renamed
        // A list of files only stays a list of channels, as somebody made it
        val onlyFiles = out.isEmpty()
        channels = if (onlyFiles) files else out
        val liveNames: Collection<String> = if (onlyFiles) files.map { it.categoryId }.distinct() else catNames
        categories = liveNames.map { CategoryInfo(id = it, name = it, mediaType = "live") }
        archiveRules = rules
        movies = if (onlyFiles) emptyList() else files.map { movieOf(it) }
        movieCategories = movies.map { it.categoryId }.distinct().map { CategoryInfo(id = it, name = it, mediaType = "vod") }
    }

    private fun archiveType(line: String): String = attr(line, "catchup").ifEmpty { attr(line, "catchup-type") }

    /** Movies and episodes, which many lists put between the channels. */
    private fun isFile(url: String): Boolean = FILE_PLACE.containsMatchIn(url) || FILE_NAME.containsMatchIn(url.substringBefore('?').substringBefore('#'))

    private fun movieOf(file: ChannelItem) = VodItem(
        serverId = serverId,
        id = file.id,
        name = file.name,
        categoryId = file.categoryId,
        categoryName = file.categoryName,
        posterUrl = file.logoUrl,
        streamUrl = file.streamUrl,
        containerExtension = FILE_NAME.find(file.streamUrl.substringBefore('?'))?.groupValues?.get(1)?.lowercase(Locale.ROOT) ?: "mp4"
    )

    private fun stableId(name: String, group: String, tvgId: String): String {
        val digest = MessageDigest.getInstance("MD5").digest("$name\n$group\n$tvgId".toByteArray())
        return "m3u-" + digest.take(6).joinToString("") { "%02x".format(it) }
    }

    private val attrPatterns = java.util.concurrent.ConcurrentHashMap<String, Regex>()

    private fun attr(extinf: String, key: String): String {
        val m = attrPatterns.getOrPut(key) { Regex("(?<![\\w-])$key\\s*=\\s*\"([^\"]*)\"", RegexOption.IGNORE_CASE) }.find(extinf)
        return m?.groupValues?.getOrNull(1)?.trim() ?: ""
    }

    override suspend fun getCategories(mediaType: String): List<CategoryInfo> =
        when (mediaType) {
            "live" -> categories
            "vod" -> movieCategories
            else -> emptyList()
        }

    override suspend fun getLiveChannels(categoryId: String): List<ChannelItem> =
        if (categoryId.isBlank() || categoryId == "*") channels else channels.filter { it.categoryId == categoryId }

    override suspend fun getRadioChannels(): List<ChannelItem> =
        channels.filter { it.isRadio }

    override suspend fun getVodItems(categoryId: String, page: Int): Pair<List<VodItem>, Boolean> {
        val scoped = if (categoryId.isBlank() || categoryId == "*") movies else movies.filter { it.categoryId == categoryId }
        val from = (page - 1).coerceAtLeast(0) * PAGE
        return scoped.drop(from).take(PAGE) to (scoped.size > from + PAGE)
    }

    override suspend fun getSeriesItems(categoryId: String, page: Int): Pair<List<SeriesItem>, Boolean> = emptyList<SeriesItem>() to false
    override suspend fun searchVod(query: String): List<VodItem> = withContext(Dispatchers.Default) {
        val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) emptyList() else movies.filter { movie -> words.all { movie.name.contains(it, ignoreCase = true) } }.take(150)
    }

    override suspend fun searchSeries(query: String): List<SeriesItem> = emptyList()
    override suspend fun getSeasons(series: SeriesItem): List<SeasonItem> = emptyList()
    override suspend fun getEpisodes(series: SeriesItem, season: SeasonItem): List<EpisodeItem> = emptyList()

    override suspend fun resolveLiveUrl(channel: ChannelItem): Pair<String, Map<String, String>> = channel.streamUrl to emptyMap()
    override suspend fun resolveVodUrl(item: VodItem): Pair<String, Map<String, String>> = item.streamUrl to emptyMap()
    override suspend fun resolveEpisodeUrl(episode: EpisodeItem): Pair<String, Map<String, String>> = episode.streamUrl to emptyMap()

    /** The channel as its Xtream server knows it, when that server also keeps the archive. */
    private fun atItsServer(channel: ChannelItem): Pair<XtreamProvider, ChannelItem>? {
        val rule = archiveRules[channel.id] ?: return null
        if (rule.type != "xc" || rule.source.isNotEmpty()) return null
        val id = M3uArchive.xtream(channel.streamUrl)?.id ?: return null
        return serverOf(channel)?.let { it to channel.copy(id = id) }
    }

    override suspend fun fetchCatchupPrograms(channel: ChannelItem): List<EpgProgram> =
        atItsServer(channel)?.let { (server, there) -> server.fetchCatchupPrograms(there) } ?: emptyList()

    override suspend fun resolveCatchupUrl(channel: ChannelItem, program: EpgProgram): Pair<String, Map<String, String>>? {
        val rule = archiveRules[channel.id] ?: return null
        atItsServer(channel)?.let { (server, there) ->
            server.learnClock()
            return server.resolveCatchupUrl(there, program)
        }
        return M3uArchive.link(channel.streamUrl, rule, program.startUtcMs, program.endUtcMs, System.currentTimeMillis()) to emptyMap()
    }

    private companion object {
        const val PAGE = 80
        const val USUAL_ARCHIVE_DAYS = 3
        val FILE_PLACE = Regex("^https?://[^/]+/(?:movie|series)/", RegexOption.IGNORE_CASE)
        val FILE_NAME = Regex("\\.(mp4|mkv|avi|mov|m4v|wmv|flv|webm|mpe?g|divx|vob)$", RegexOption.IGNORE_CASE)
    }
}
