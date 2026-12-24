package com.chosenplayer.tv.updates

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.chosenplayer.tv.BuildConfig
import com.chosenplayer.tv.model.UpdateReleaseInfo
import com.chosenplayer.tv.sources.SharedHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File

object ApkUpdateService {
    const val GITHUB_OWNER = "therealpuglatz"
    const val GITHUB_REPO = "chosen-player"
    val CURRENT_VERSION: String = BuildConfig.VERSION_NAME

    private const val LATEST_API = "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"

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
            if (!resp.isSuccessful) throw IllegalStateException("GitHub HTTP ${resp.code}")
            val root = JSONObject(resp.body?.string() ?: "{}")
            val tag = root.optString("tag_name", "v$CURRENT_VERSION")
            val ver = normalizeVersion(tag)
            val title = root.optString("name", "Chosen Player $tag")
            val notes = root.optString("body", "")
            val htmlUrl = root.optString("html_url", "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases")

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
        val outFile = File(dir, info.apkName.ifBlank { "ChosenPlayer-Update.apk" })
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
                }
            }
        }
        outFile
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
