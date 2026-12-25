package com.chosenplayer.tv.storage

import android.content.Context
import android.os.Environment
import com.chosenplayer.tv.model.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AppStorage(private val context: Context) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val compactJson = Json {
        ignoreUnknownKeys = true
        prettyPrint = false
        encodeDefaults = false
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

    fun loadSettings(): AppSettings = readOrDefault("settings.json", AppSettings())
    fun saveSettings(settings: AppSettings) = write("settings.json", settings)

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

    fun loadArchiveEpgCache(serverId: String, maxAgeMs: Long = 4L * 3_600_000L): Map<String, List<EpgProgram>> {
        val safeId = serverId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val f = File(cacheDir, "archive-epg-$safeId.json")
        if (!f.exists()) return emptyMap()
        if (System.currentTimeMillis() - f.lastModified() > maxAgeMs) return emptyMap()
        return try {
            val txt = f.readText(Charsets.UTF_8)
            if (txt.isBlank()) emptyMap() else compactJson.decodeFromString<Map<String, List<EpgProgram>>>(txt)
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun saveArchiveEpgCache(serverId: String, data: Map<String, List<EpgProgram>>) {
        if (data.isEmpty()) return
        try {
            val safeId = serverId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
            val f = File(cacheDir, "archive-epg-$safeId.json")
            val tmp = File(cacheDir, "archive-epg-$safeId.json.tmp")
            tmp.writeText(compactJson.encodeToString(data), Charsets.UTF_8)
            if (f.exists()) f.delete()
            tmp.renameTo(f)
        } catch (_: Exception) {
        }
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
