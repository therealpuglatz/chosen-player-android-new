package com.chosenplayer.tv.storage

import android.content.Context
import android.os.Environment
import com.chosenplayer.tv.model.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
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

    fun exportBackup(bundle: BackupBundle): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val encoded = json.encodeToString(bundle)
        val stamped = File(backupsDir, "ChosenPlayer_Backup_$stamp.json")
        stamped.writeText(encoded, Charsets.UTF_8)
        val latest = File(backupsDir, "ChosenPlayer_Backup_Latest.json")
        latest.writeText(encoded, Charsets.UTF_8)
        return stamped
    }

    fun listBackupFiles(): List<File> {
        return backupsDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".json", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }

    fun importBackup(file: File): BackupBundle? {
        if (!file.exists()) return null
        return try {
            val txt = file.readText(Charsets.UTF_8).trimStart('\uFEFF')
            if (txt.isBlank()) null else json.decodeFromString<BackupBundle>(txt)
        } catch (_: Exception) {
            null
        }
    }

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
        if (!f.exists()) return fallback
        return try {
            val txt = f.readText(Charsets.UTF_8).trimStart('\uFEFF')
            if (txt.isBlank()) fallback else json.decodeFromString<T>(txt)
        } catch (_: Exception) {
            fallback
        }
    }

    private inline fun <reified T> write(name: String, value: T) {
        try {
            val f = file(name)
            val tmp = File(dataDir, "$name.tmp")
            tmp.writeText(json.encodeToString(value), Charsets.UTF_8)
            if (f.exists()) f.delete()
            tmp.renameTo(f)
        } catch (_: Exception) {
        }
    }
}
