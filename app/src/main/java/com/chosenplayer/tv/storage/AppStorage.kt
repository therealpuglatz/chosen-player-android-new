package com.chosenplayer.tv.storage

import android.content.Context
import android.os.Environment
import com.chosenplayer.tv.model.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class AppStorage(private val context: Context) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    val dataDir: File get() = context.filesDir
    val cacheDir: File get() = context.cacheDir

    val backupsDir: File
        get() {
            val ext = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: dataDir
            return File(ext, "ChosenBackups").apply { mkdirs() }
        }

    private fun file(name: String): File = File(dataDir, name)

    fun loadServers(): List<ServerProfile> = readOrDefault("servers.json", emptyList())
    fun saveServers(list: List<ServerProfile>) = write("servers.json", list)

    fun loadFavorites(): Set<String> = readOrDefault("favorites.json", emptySet())
    fun saveFavorites(favs: Set<String>) = write("favorites.json", favs)

    fun loadSettings(): AppSettings = waitingSettings[settingsPath] ?: readOrDefault("settings.json", AppSettings()).withDefaultTheme()

    fun saveSettings(settings: AppSettings): Boolean = synchronized(settingsLock) {
        waitingSettings.remove(settingsPath)
        write("settings.json", settings)
    }

    /** For what changes with every press on the remote: writing a file would stop the screen for a moment. */
    fun saveSettingsSoon(settings: AppSettings) {
        waitingSettings[settingsPath] = settings
        settingsWriter.execute {
            synchronized(settingsLock) {
                // Something newer is on its way, or was already saved
                if (waitingSettings[settingsPath] === settings) {
                    write("settings.json", settings)
                    waitingSettings.remove(settingsPath, settings)
                }
            }
        }
    }

    private val settingsPath: String get() = file("settings.json").path

    fun loadEpgOverrides(): Map<String, EpgOverride> = readOrDefault("epg-overrides.json", emptyMap())
    fun saveEpgOverrides(map: Map<String, EpgOverride>) = write("epg-overrides.json", map)

    fun loadImdbCache(): Map<String, ImdbMeta> = readOrDefault("imdb-cache.json", emptyMap())
    fun saveImdbCache(map: Map<String, ImdbMeta>) = write("imdb-cache.json", map)

    // v2.0 Persistence: Custom Groups, Hidden Categories/Channels, Watch Progress, Watched Episodes, Watchlist
    fun loadCustomGroups(): List<CustomGroup> = readOrDefault("custom-groups.json", emptyList())
    fun saveCustomGroups(list: List<CustomGroup>) = write("custom-groups.json", list)

    fun loadHiddenCategories(): Set<String> = readOrDefault("hidden-categories.json", emptySet())
    fun saveHiddenCategories(set: Set<String>) = write("hidden-categories.json", set)

    fun loadHiddenChannels(): Set<String> = readOrDefault("hidden-channels.json", emptySet())
    fun saveHiddenChannels(set: Set<String>) = write("hidden-channels.json", set)

    fun loadWatchProgress(): Map<String, WatchProgressEntry> = readOrDefault("watch-progress.json", emptyMap())
    fun saveWatchProgress(map: Map<String, WatchProgressEntry>) = write("watch-progress.json", map)

    fun loadArchivePlace(): ArchivePlace = readOrDefault("archive-place.json", ArchivePlace())
    fun saveArchivePlace(place: ArchivePlace) = write("archive-place.json", place)

    fun loadWatchedEpisodes(): Set<String> = readOrDefault("watched-episodes.json", emptySet())
    fun saveWatchedEpisodes(set: Set<String>) = write("watched-episodes.json", set)

    fun loadWatchlist(): List<WatchlistEntry> = readOrDefault("watchlist.json", emptyList())
    fun saveWatchlist(list: List<WatchlistEntry>) = write("watchlist.json", list)

    fun loadScheduledRecordings(): List<ScheduledRecording> = readOrDefault("scheduled-recordings.json", emptyList())
    fun saveScheduledRecordings(list: List<ScheduledRecording>) = write("scheduled-recordings.json", list)

    fun loadReminders(): List<ProgramReminder> = readOrDefault("reminders.json", emptyList())
    fun saveReminders(list: List<ProgramReminder>) = write("reminders.json", list)

    fun loadServerRecipes(): Map<String, ServerRecipe> = readOrDefault("server-recipes.json", emptyMap())
    fun saveServerRecipes(map: Map<String, ServerRecipe>) = write("server-recipes.json", map)

    private fun pastFile(serverId: String) = File(cacheDir, "past-${serverId.replace(Regex("[^a-zA-Z0-9_-]"), "_")}.bin")

    /** What the archive channels of a server showed, by the key of the channel. */
    @Synchronized
    fun loadPast(serverId: String): Map<String, PastPrograms> {
        val f = pastFile(serverId)
        if (!f.exists()) return emptyMap()
        return try {
            DataInputStream(GZIPInputStream(f.inputStream().buffered(), 32 * 1024)).use { d ->
                if (d.readInt() != PAST_FORMAT) return emptyMap()
                buildMap {
                    repeat(d.readInt()) {
                        val key = d.readUTF()
                        val readAt = d.readLong()
                        put(key, PastPrograms(List(d.readInt()) {
                            EpgProgram(d.readLong(), d.readLong(), d.readUTF(), d.readUTF(), sourceLabel = "Provider", providerProgramId = d.readUTF(), providerCmd = d.readUTF())
                        }, readAt))
                    }
                }
            }
        } catch (_: Exception) {
            f.delete()
            emptyMap()
        }
    }

    @Synchronized
    fun savePast(serverId: String, data: Map<String, PastPrograms>) {
        val part = File(cacheDir, "past.part")
        try {
            // A text of more than 64 KB cannot be written this way, and no title is that long
            fun DataOutputStream.text(s: String, max: Int) = writeUTF(s.take(max))
            DataOutputStream(GZIPOutputStream(part.outputStream().buffered(), 32 * 1024)).use { d ->
                d.writeInt(PAST_FORMAT)
                d.writeInt(data.size)
                for ((key, past) in data) {
                    d.writeUTF(key)
                    d.writeLong(past.readAtMs)
                    d.writeInt(past.programs.size)
                    for (p in past.programs) {
                        d.writeLong(p.startUtcMs)
                        d.writeLong(p.endUtcMs)
                        d.text(p.title, 400)
                        d.text(p.description, 400)
                        d.text(p.providerProgramId, 400)
                        d.text(p.providerCmd, 4_000)
                    }
                }
            }
            replace(part, pastFile(serverId))
        } catch (_: Exception) {
        } finally {
            part.delete()
        }
    }

    @Synchronized
    fun deletePast(serverId: String) {
        pastFile(serverId).delete()
    }

    fun saveBackupFile(content: String): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val target = File(backupsDir, "ChosenPlayer_Backup_$stamp.json")
        val tmp = File(backupsDir, "${target.name}.tmp")
        try {
            tmp.writeText(content, Charsets.UTF_8)
            if (!tmp.renameTo(target)) throw IOException("Could not create ${target.name}")
        } finally {
            tmp.delete()
        }
        return target
    }

    fun listBackupFiles(): List<File> {
        return backupsDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".json", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }

    /** Saves everything a backup contains. Returns false when any part could not be saved. */
    fun applyBackup(bundle: BackupBundle): Boolean = listOf(
        saveServers(bundle.servers),
        saveSettings(bundle.settings),
        saveFavorites(bundle.favorites),
        saveCustomGroups(bundle.customGroups),
        saveHiddenCategories(bundle.hiddenCategories),
        saveHiddenChannels(bundle.hiddenChannels),
        saveWatchProgress(bundle.watchProgress),
        saveWatchedEpisodes(bundle.watchedEpisodes),
        saveWatchlist(bundle.watchlist),
        saveEpgOverrides(bundle.epgOverrides)
    ).all { it }

    fun loadBundledEpgSources(): List<EpgSourceConfig> {
        return try {
            val raw = context.assets.open("epg-sources.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
                .trimStart('\uFEFF')
            json.decodeFromString<List<EpgSourceConfig>>(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private inline fun <reified T> readOrDefault(name: String, fallback: T): T {
        val f = file(name)
        val previous = file("$name.bak")
        if (f.exists()) {
            readFile<T>(f)?.let { return it }
            // Damaged, for example after a power cut. Keep it aside so the next save does not take the good copy with it.
            val aside = file("$name.damaged")
            replace(f, aside)
        }
        return readFile<T>(previous) ?: fallback
    }

    private inline fun <reified T> readFile(f: File): T? = try {
        val txt = f.readText(Charsets.UTF_8).trimStart('\uFEFF')
        if (txt.isBlank()) null else json.decodeFromString<T>(txt)
    } catch (_: Exception) {
        null
    }

    // Android replaces the old file in one step. Where that is refused the old one is deleted first.
    private fun replace(from: File, to: File): Boolean = from.renameTo(to) || (to.delete() && from.renameTo(to))

    private companion object {
        const val PAST_FORMAT = 1

        // The screens, the alarms and the recordings have each a storage of their own, and all of them have to see the same settings
        val waitingSettings = ConcurrentHashMap<String, AppSettings>()
        val settingsLock = Any()
        val settingsWriter: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "settings").apply { isDaemon = true } }
    }

    private inline fun <reified T> write(name: String, value: T): Boolean {
        return try {
            val tmp = File(dataDir, "$name.tmp")
            tmp.writeText(json.encodeToString(value), Charsets.UTF_8)
            val target = file(name)
            if (target.exists()) replace(target, file("$name.bak"))
            replace(tmp, target)
        } catch (_: Exception) {
            false
        }
    }
}
