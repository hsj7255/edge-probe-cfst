package com.cfst.app.edgenode

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

object AppUpdater {
    const val GITHUB_REPO = "hsj7255/edge-probe-cfst"
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/$GITHUB_REPO/releases/latest"

    data class UpdateInfo(
        val versionName: String,
        val releaseNotes: String,
        val apkUrl: String,
        val apkSizeBytes: Long,
        val hasUpdate: Boolean
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun getCurrentVersionName(context: Context): String {
        return try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.versionName ?: "1.0.0"
        } catch (_: Exception) {
            "1.0.0"
        }
    }

    private fun isNewerVersion(remoteTag: String, currentVer: String): Boolean {
        val rParts = remoteTag.trim().removePrefix("v").removePrefix("V")
            .split(".", "-", "_").mapNotNull { it.toIntOrNull() }
        val cParts = currentVer.trim().removePrefix("v").removePrefix("V")
            .split(".", "-", "_").mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(rParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val c = cParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        return false
    }

    suspend fun checkLatestRelease(context: Context): Result<UpdateInfo> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(LATEST_RELEASE_API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "EdgeProbe-CFST-Updater")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IllegalStateException("HTTP ${resp.code}"))
                }
                val bodyStr = resp.body?.string().orEmpty()
                val json = JSONObject(bodyStr)
                val tagName = json.optString("tag_name", "").trim()
                val notes = json.optString("body", "").ifBlank { "常规功能优化与稳定性提升" }
                var apkUrl = ""
                var apkSize = 0L
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        val name = a.optString("name", "")
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = a.optString("browser_download_url", "")
                            apkSize = a.optLong("size", 0L)
                            break
                        }
                    }
                }
                if (tagName.isEmpty() || apkUrl.isEmpty()) {
                    return@withContext Result.failure(IllegalStateException("Release 中未找到 APK 安装包"))
                }
                val current = getCurrentVersionName(context)
                Result.success(
                    UpdateInfo(
                        versionName = tagName,
                        releaseNotes = notes,
                        apkUrl = apkUrl,
                        apkSizeBytes = apkSize,
                        hasUpdate = isNewerVersion(tagName, current)
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private val ghMirrors = listOf(
        "https://ghfast.top/",
        "https://gh-proxy.com/",
        "https://ghproxy.net/",
        ""
    )

    suspend fun downloadApk(
        context: Context,
        url: String,
        onProgress: (Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        val outFile = File(updatesDir, "EdgeProbe-update.apk")
        val candidateUrls = ghMirrors.map { prefix -> if (prefix.isEmpty()) url else "$prefix$url" }
        var lastError: Exception? = null

        for (targetUrl in candidateUrls) {
            try {
                if (outFile.exists()) outFile.delete()
                val req = Request.Builder()
                    .url(targetUrl)
                    .header("User-Agent", "EdgeProbe-CFST-Updater")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        lastError = IllegalStateException("HTTP ${resp.code} ($targetUrl)")
                        return@use
                    }
                    val body = resp.body ?: run {
                        lastError = IllegalStateException("响应体为空")
                        return@use
                    }
                    val total = body.contentLength()
                    var downloaded = 0L
                    val buf = ByteArray(16384)
                    body.byteStream().use { input ->
                        FileOutputStream(outFile).use { output ->
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                output.write(buf, 0, n)
                                downloaded += n
                                if (total > 0) {
                                    onProgress(((downloaded * 100L) / total).toInt().coerceIn(0, 100))
                                }
                            }
                        }
                    }
                    if (outFile.length() > 1_000_000L) {
                        onProgress(100)
                        return@withContext Result.success(outFile)
                    } else {
                        lastError = IllegalStateException("安装包不完整 (${outFile.length()} B)")
                    }
                }
            } catch (e: Exception) {
                lastError = e
            }
        }
        Result.failure(lastError ?: IllegalStateException("所有下载源均失败"))
    }

    fun installApk(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
