package com.chosenplayer.tv.updates

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.chosenplayer.tv.BuildConfig
import com.chosenplayer.tv.model.UpdateReleaseInfo
import com.chosenplayer.tv.sources.SharedHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException

object ApkUpdateService {
    val CURRENT_VERSION: String = BuildConfig.VERSION_NAME

    // The repository that built this APK, see app/build.gradle.kts
    private const val REPOSITORY = BuildConfig.UPDATE_REPOSITORY
    private const val LATEST_API = "https://api.github.com/repos/$REPOSITORY/releases/latest"

    fun normalizeVersion(raw: String): String {
        var s = raw.trim().removePrefix("v").removePrefix("V")
        val dash = s.indexOf('-')
        if (dash > 0) s = s.substring(0, dash)
        return s.trim()
    }

    fun compareVersions(a: String, b: String): Int {
        val pa = normalizeVersion(a).split('.')
        val pb = normalizeVersion(b).split('.')
        val max = maxOf(pa.size, pb.size)
        for (i in 0 until max) {
            val va = pa.getOrNull(i)?.toIntOrNull() ?: 0
            val vb = pb.getOrNull(i)?.toIntOrNull() ?: 0
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    suspend fun checkLatestApkRelease(): UpdateReleaseInfo = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(LATEST_API)
            .header("User-Agent", "ChosenPlayer-AndroidTV/$CURRENT_VERSION")
            .header("Accept", "application/vnd.github+json")
            .build()

        SharedHttp.client.newCall(req).execute().use { resp ->
            // GitHub answers 404 when nothing was published yet, and also for a private repository
            if (resp.code == 404) throw IllegalStateException("No published version was found")
            if (!resp.isSuccessful) throw IllegalStateException("GitHub HTTP ${resp.code}")
            val root = JSONObject(resp.body?.string() ?: "{}")
            val tag = root.optString("tag_name", "v$CURRENT_VERSION")
            val ver = normalizeVersion(tag)
            val title = root.optString("name", "Chosen Player $tag")
            val notes = root.optString("body", "")
            val htmlUrl = root.optString("html_url", "https://github.com/$REPOSITORY/releases")

            var apkName = ""
            var apkUrl = ""
            var apkSize = 0L
            val assets = root.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkName = name
                        apkUrl = a.optString("browser_download_url", "")
                        apkSize = a.optLong("size", 0L)
                        break
                    }
                }
            }

            UpdateReleaseInfo(
                tagName = tag,
                version = ver,
                title = title,
                releaseNotes = notes,
                htmlUrl = htmlUrl,
                apkName = apkName,
                apkDownloadUrl = apkUrl,
                apkSizeBytes = apkSize,
                hasUpdate = apkUrl.isNotEmpty() && compareVersions(ver, CURRENT_VERSION) > 0
            )
        }
    }

    suspend fun downloadApk(
        context: Context,
        info: UpdateReleaseInfo,
        onProgress: (Int) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        // A fixed name: the name on the server must not decide where the file is written
        val outFile = File(dir, "ChosenPlayer-Update.apk")
        val req = Request.Builder()
            .url(info.apkDownloadUrl)
            .header("User-Agent", "ChosenPlayer-AndroidTV/$CURRENT_VERSION")
            .build()
        SharedHttp.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Download HTTP ${resp.code}")
            val body = resp.body ?: throw IllegalStateException("Empty APK stream")
            val total = body.contentLength().takeIf { it > 0 } ?: info.apkSizeBytes
            body.byteStream().use { inp ->
                outFile.outputStream().use { out ->
                    val buf = ByteArray(65536)
                    var got = 0L
                    var lastPct = -1
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        got += n
                        val pct = if (total > 0L) ((got * 100L) / total).toInt().coerceIn(0, 100) else 50
                        if (pct != lastPct) {
                            lastPct = pct
                            onProgress(pct)
                        }
                    }
                    if (total > 0L && got != total) throw IOException("The download was cut off. Try again.")
                }
            }
        }
        checkApk(context, outFile)
        outFile
    }

    /** Explains in advance why Android would refuse the file. Android repeats these checks itself. */
    @Suppress("DEPRECATION")
    private fun checkApk(context: Context, apk: File) {
        // GET_SIGNATURES because Android 9 returns no signingInfo for an APK file
        val pm = context.packageManager
        val update = pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNATURES)
            ?: throw IllegalStateException("The downloaded file is not a valid app")
        val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        if (update.packageName != installed.packageName) {
            throw IllegalStateException("The downloaded file is a different app")
        }
        val newKeys = update.signatures?.toSet().orEmpty()
        val oldKeys = installed.signatures?.toSet().orEmpty()
        if (newKeys.isNotEmpty() && oldKeys.isNotEmpty() && newKeys != oldKeys) {
            throw IllegalStateException("The new version is signed with a different key. Create a backup, copy it to your phone, uninstall the app and install the new version.")
        }
        if (PackageInfoCompat.getLongVersionCode(update) <= PackageInfoCompat.getLongVersionCode(installed)) {
            throw IllegalStateException("The published file is not newer than the installed version")
        }
    }

    fun launchApkInstall(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }
}
