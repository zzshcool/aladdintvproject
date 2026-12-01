package com.aladdin.tv.vod.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.Html
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.aladdin.tv.vod.network.VodHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class VodAppVersionInfo(
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    val releaseNotes: String = "",
    val sha256: String = "",
    val forceUpdate: Boolean = false,
)

sealed class VodUpdateCheckResult {
    data class UpdateAvailable(
        val currentVersionCode: Long,
        val currentVersionName: String,
        val remote: VodAppVersionInfo,
    ) : VodUpdateCheckResult()

    data class UpToDate(
        val currentVersionCode: Long,
        val currentVersionName: String,
        val remote: VodAppVersionInfo,
    ) : VodUpdateCheckResult()

    data class Error(val message: String) : VodUpdateCheckResult()
}

data class VodDownloadProgress(
    val bytesDownloaded: Long,
    val totalBytes: Long,
) {
    val percent: Int
        get() = if (totalBytes > 0L) ((bytesDownloaded * 100L) / totalBytes).toInt().coerceIn(0, 100) else -1
}

/**
 * 專為自託管 Google Drive 公開空間設計的應用內 APK 更新管理器：
 * - 支援 Google Drive 公開資料夾（自動掃描 version.json 或直接掃描最高版本 .apk 檔名，免改連結）
 * - 支援單一 version.json 分享連結、Google Drive 檔案 ID 或一般 HTTPS 網址
 * - 自動處理 Google Drive 大檔／APK 病毒掃描確認頁（drive.usercontent.google.com confirm/uuid）
 * - 驗證 ZIP/APK 魔數（PK\x03\x04）與選填 SHA-256 校驗碼，避免誤安裝 HTML 錯誤頁
 * - 透過 FileProvider 與 REQUEST_INSTALL_PACKAGES 安全呼叫系統安裝器（相容 Android 5–16 與 X96 電視盒）
 */
class VodUpdateManager(private val context: Context) {

    companion object {
        /**
         * 預設綁定的 Google Drive 公開發布資料夾：
         * 直接將新版 APK（例如 aladdin-v1.0.2.apk）或 version.json 拖入此資料夾即可自動偵測更新；
         * 亦可於 APP 內「更新」視窗隨時修改為其他連結。
         */
        const val DEFAULT_UPDATE_JSON_URL =
            "https://drive.google.com/drive/folders/123qsuNyLccDvtMKWS-0xLWx0-vOT2pui?usp=sharing"

        const val SAMPLE_VERSION_JSON = """{
  "versionCode": 3,
  "versionName": "1.0.2",
  "apkUrl": "aladdin-v1.0.2.apk",
  "sha256": "",
  "forceUpdate": false,
  "releaseNotes": "1. 更新說明第一點\n2. 更新說明第二點"
}"""

        private const val PREFS_NAME = "aladdin_vod_update_prefs"
        private const val KEY_MANIFEST_URL = "update_manifest_url"
        private const val KEY_SKIPPED_VERSION = "skipped_version_code"
        private const val APK_CACHE_DIR = "apk-updates"
        private const val MAX_JSON_BYTES = 512L * 1024L
        private const val MAX_FOLDER_HTML_BYTES = 2L * 1024L * 1024L
        private const val MAX_APK_BYTES = 150L * 1024L * 1024L
    }

    private data class DriveFolderEntry(
        val fileId: String,
        val fileName: String,
    )

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val updateDir = File(appContext.cacheDir, APK_CACHE_DIR)

    private val cookieLock = Any()
    private val cookieStore = HashMap<String, MutableList<Cookie>>()
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .cookieJar(object : CookieJar {
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                synchronized(cookieLock) {
                    val list = cookieStore.getOrPut(url.host) { mutableListOf() }
                    for (cookie in cookies) {
                        list.removeAll { it.name == cookie.name }
                        list.add(cookie)
                    }
                }
            }

            override fun loadForRequest(url: HttpUrl): List<Cookie> {
                val now = System.currentTimeMillis()
                synchronized(cookieLock) {
                    return cookieStore[url.host]?.filter { it.expiresAt >= now }.orEmpty()
                }
            }
        })
        .build()

    fun shutdown() {
        runCatching {
            httpClient.dispatcher.cancelAll()
            httpClient.connectionPool.evictAll()
            httpClient.dispatcher.executorService.shutdown()
        }
    }

    fun getCurrentVersionCode(): Long = runCatching {
        val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        PackageInfoCompat.getLongVersionCode(info)
    }.getOrDefault(1L)

    fun getCurrentVersionName(): String = runCatching {
        appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName ?: "1.0.0"
    }.getOrDefault("1.0.0")

    fun getManifestUrl(): String =
        prefs.getString(KEY_MANIFEST_URL, null)?.trim().orEmpty().ifEmpty { DEFAULT_UPDATE_JSON_URL }

    fun saveManifestUrl(rawUrl: String) {
        prefs.edit().putString(KEY_MANIFEST_URL, rawUrl.trim()).apply()
    }

    fun getSkippedVersionCode(): Long = prefs.getLong(KEY_SKIPPED_VERSION, -1L)

    fun setSkippedVersionCode(versionCode: Long) {
        prefs.edit().putLong(KEY_SKIPPED_VERSION, versionCode).apply()
    }

    fun cleanupOldApks() {
        runCatching {
            if (updateDir.isDirectory) {
                updateDir.listFiles()?.forEach { file ->
                    if (file.isFile) file.delete()
                }
            }
        }
    }

    /**
     * 將任意 Google Drive 檔案分享連結或純檔案 ID 轉換為直接下載網址；非 Google Drive 網址則原樣回傳。
     */
    fun normalizeDownloadUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        val fileId = extractGoogleDriveFileId(trimmed) ?: return trimmed
        return buildDriveDirectDownloadUrl(fileId)
    }

    fun buildDriveDirectDownloadUrl(fileId: String): String =
        "https://drive.usercontent.google.com/download?id=$fileId&export=download&confirm=t"

    fun extractGoogleDriveFolderId(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (!trimmed.contains("drive.google.com", ignoreCase = true)) return null
        val folderMatch = Regex("""/folders/([a-zA-Z0-9_-]{10,})""").find(trimmed)
        if (folderMatch != null) return folderMatch.groupValues[1]
        if (trimmed.contains("embeddedfolderview", ignoreCase = true)) {
            return trimmed.toHttpUrlOrNull()?.queryParameter("id")?.takeIf { it.length >= 10 }
        }
        return null
    }

    fun extractGoogleDriveFileId(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (extractGoogleDriveFolderId(trimmed) != null) return null
        // 支援在 TV Box 上直接貼上 Google Drive 檔案 ID（免打完整網域）
        if (Regex("""^[a-zA-Z0-9_-]{20,64}$""").matches(trimmed)) {
            return trimmed
        }
        if (!trimmed.contains("drive.google.com", ignoreCase = true) &&
            !trimmed.contains("drive.usercontent.google.com", ignoreCase = true)
        ) {
            return null
        }
        val pathMatch = Regex("""/file/d/([a-zA-Z0-9_-]{10,})""").find(trimmed)
        if (pathMatch != null) return pathMatch.groupValues[1]
        val parsed = trimmed.toHttpUrlOrNull() ?: return null
        return parsed.queryParameter("id")?.takeIf { it.length >= 10 }
    }

    suspend fun checkForUpdate(manifestUrlOverride: String? = null): VodUpdateCheckResult =
        withContext(Dispatchers.IO) {
            val rawUrl = (manifestUrlOverride ?: getManifestUrl()).trim()
            if (rawUrl.isEmpty()) {
                return@withContext VodUpdateCheckResult.Error("尚未設定 Google Drive 發布資料夾或更新清單網址")
            }

            try {
                val folderId = extractGoogleDriveFolderId(rawUrl)
                if (folderId != null) {
                    return@withContext checkDriveFolderForUpdate(folderId)
                }

                val downloadUrl = normalizeDownloadUrl(rawUrl)
                val parsedUrl = downloadUrl.toHttpUrlOrNull()
                    ?: return@withContext VodUpdateCheckResult.Error("更新網址格式不正確")
                if (!parsedUrl.isHttps) {
                    return@withContext VodUpdateCheckResult.Error("更新來源網址僅支援 HTTPS")
                }

                val jsonText = fetchText(parsedUrl)
                val remote = parseVersionJson(jsonText)
                    ?: return@withContext VodUpdateCheckResult.Error("無法解析 version.json，請確認檔案為公開存取且格式正確")
                compareRemoteWithCurrent(remote)
            } catch (e: IOException) {
                VodUpdateCheckResult.Error("連線檢查失敗：${e.message ?: "請檢查網路或公開權限"}")
            } catch (e: Exception) {
                VodUpdateCheckResult.Error("解析更新資訊失敗：${e.message ?: "未知錯誤"}")
            }
        }

    private fun checkDriveFolderForUpdate(folderId: String): VodUpdateCheckResult {
        val entries = fetchDriveFolderEntries(folderId)
        if (entries.isEmpty()) {
            return VodUpdateCheckResult.Error("已連線至 Google Drive 發布資料夾，但資料夾內尚未上傳 APK 或 version.json")
        }

        // 1. 若資料夾內有 version.json，優先讀取（apkUrl 可填網址、同資料夾檔名或留空自動配對）
        val manifestEntry = entries.firstOrNull { it.fileName.equals("version.json", ignoreCase = true) }
        if (manifestEntry != null) {
            val manifestUrl = buildDriveDirectDownloadUrl(manifestEntry.fileId).toHttpUrlOrNull()
                ?: throw IOException("無法建立 version.json 下載網址")
            val jsonText = fetchText(manifestUrl)
            val parsed = parseVersionJson(jsonText, allowBlankApkUrl = true)
                ?: return VodUpdateCheckResult.Error("資料夾內的 version.json 格式不正確")

            val resolvedApkUrl = resolveFolderApkUrl(parsed.apkUrl, entries)
                ?: return VodUpdateCheckResult.Error("version.json 未指定有效 apkUrl，且資料夾內找不到對應 .apk 檔案")

            return compareRemoteWithCurrent(parsed.copy(apkUrl = resolvedApkUrl))
        }

        // 2. 若未放 version.json，直接掃描資料夾內所有 .apk 並挑選最高版本
        val apkCandidates = entries.filter { it.fileName.endsWith(".apk", ignoreCase = true) }
        if (apkCandidates.isEmpty()) {
            return VodUpdateCheckResult.Error("Google Drive 發布資料夾內尚無 .apk 或 version.json 檔案")
        }

        val parsedApks = apkCandidates.map { entry -> parseApkFilenameVersion(entry) }
        val latest = parsedApks.maxWithOrNull(
            compareBy<VodAppVersionInfo> { it.versionCode }
                .thenComparator { a, b -> compareSemVer(a.versionName, b.versionName) }
        ) ?: return VodUpdateCheckResult.Error("無法辨識資料夾內 APK 版本資訊")

        return compareRemoteWithCurrent(latest)
    }

    private fun resolveFolderApkUrl(rawApkRef: String, entries: List<DriveFolderEntry>): String? {
        val trimmed = rawApkRef.trim()
        if (trimmed.startsWith("https://", ignoreCase = true)) {
            return trimmed
        }
        if (trimmed.startsWith("http://", ignoreCase = true)) {
            return null
        }
        if (trimmed.isNotEmpty()) {
            // 若在 version.json 的 apkUrl 直接填寫同資料夾內的 APK 檔名，自動配對其 Google Drive File ID
            val exact = entries.firstOrNull { it.fileName.equals(trimmed, ignoreCase = true) }
            if (exact != null) return buildDriveDirectDownloadUrl(exact.fileId)
            // 亦支援直接填寫 Google Drive File ID
            extractGoogleDriveFileId(trimmed)?.let { return buildDriveDirectDownloadUrl(it) }
        }
        // apkUrl 留空時，自動配對資料夾內版本最高的 .apk
        val apks = entries.filter { it.fileName.endsWith(".apk", ignoreCase = true) }
        val best = apks.map { parseApkFilenameVersion(it) }
            .maxWithOrNull(
                compareBy<VodAppVersionInfo> { it.versionCode }
                    .thenComparator { a, b -> compareSemVer(a.versionName, b.versionName) }
            )
        return best?.apkUrl
    }

    private fun parseApkFilenameVersion(entry: DriveFolderEntry): VodAppVersionInfo {
        val name = entry.fileName
        val semver = Regex("""(?i)(?:^|[^0-9])v?(\d+\.\d+(?:\.\d+)?)""").find(name)?.groupValues?.get(1)
        val buildNum = Regex("""(?i)(?:build|code|[_-]b)(\d+)""").find(name)?.groupValues?.get(1)?.toLongOrNull()
        val curCode = getCurrentVersionCode()
        val curName = getCurrentVersionName()

        val effectiveName = semver ?: name.removeSuffix(".apk")
        val effectiveCode = when {
            buildNum != null -> buildNum
            semver != null && compareSemVer(semver, curName) > 0 -> curCode + 1L
            semver != null && compareSemVer(semver, curName) == 0 -> curCode
            else -> 1L
        }

        return VodAppVersionInfo(
            versionCode = effectiveCode,
            versionName = effectiveName,
            apkUrl = buildDriveDirectDownloadUrl(entry.fileId),
            releaseNotes = "來源檔案：${entry.fileName}",
        )
    }

    private fun compareRemoteWithCurrent(remote: VodAppVersionInfo): VodUpdateCheckResult {
        val curCode = getCurrentVersionCode()
        val curName = getCurrentVersionName()
        val isNewer = remote.versionCode > curCode ||
            (remote.versionCode == curCode && compareSemVer(remote.versionName, curName) > 0)
        return if (isNewer) {
            VodUpdateCheckResult.UpdateAvailable(curCode, curName, remote)
        } else {
            VodUpdateCheckResult.UpToDate(curCode, curName, remote)
        }
    }

    internal fun compareSemVer(a: String, b: String): Int {
        val pa = Regex("""\d+""").findAll(a).mapNotNull { it.value.toIntOrNull() }.toList()
        val pb = Regex("""\d+""").findAll(b).mapNotNull { it.value.toIntOrNull() }.toList()
        if (pa.isEmpty() || pb.isEmpty()) return 0
        val maxLen = maxOf(pa.size, pb.size)
        for (i in 0 until maxLen) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    private fun fetchDriveFolderEntries(folderId: String): List<DriveFolderEntry> {
        val url = "https://drive.google.com/embeddedfolderview?id=$folderId#list".toHttpUrlOrNull()
            ?: throw IOException("無效的 Google Drive 資料夾 ID")
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", VodHttpClient.USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
            .header("Accept-Language", "zh-TW,zh;q=0.9,en;q=0.8")
            .build()

        httpClient.newCall(req).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("無法讀取 Google Drive 資料夾 (HTTP ${response.code})，請確認已開啟「知道連結的任何人」公開權限")
            }
            val finalHost = response.request.url.host.lowercase()
            if (finalHost.contains("accounts.google.com")) {
                throw IOException("Google Drive 資料夾需要登入，請改設為「知道連結的任何人（檢視者）」")
            }
            val body = response.body ?: throw IOException("資料夾回應為空")
            val source = body.source()
            if (source.request(MAX_FOLDER_HTML_BYTES + 1)) {
                throw IOException("資料夾頁面過大")
            }
            val html = source.readString(Charsets.UTF_8)
            return parseEmbeddedFolderHtml(html)
        }
    }

    private fun parseEmbeddedFolderHtml(html: String): List<DriveFolderEntry> {
        val entries = mutableListOf<DriveFolderEntry>()
        val seenIds = HashSet<String>()

        // 結構 1：<div class="flip-entry" id="entry-{FILE_ID}"> ... <div class="flip-entry-title">{NAME}</div>
        val entryRegex = Regex(
            """id=["']entry-([a-zA-Z0-9_-]{10,})["'][\s\S]*?<div[^>]*class=["'][^"']*flip-entry-title[^"']*["'][^>]*>([\s\S]*?)</div>""",
            RegexOption.IGNORE_CASE,
        )
        for (m in entryRegex.findAll(html)) {
            val fileId = m.groupValues[1]
            val title = decodeHtmlText(m.groupValues[2])
            if (title.isNotEmpty() && seenIds.add(fileId)) {
                entries.add(DriveFolderEntry(fileId = fileId, fileName = title))
            }
        }

        // 結構 2 備援：<a href="https://drive.google.com/file/d/{FILE_ID}/...">...</a>
        if (entries.isEmpty()) {
            val linkRegex = Regex(
                """href=["']https?://drive\.google\.com/file/d/([a-zA-Z0-9_-]{10,})/[^"']*["'][^>]*>([\s\S]*?)</a>""",
                RegexOption.IGNORE_CASE,
            )
            for (m in linkRegex.findAll(html)) {
                val fileId = m.groupValues[1]
                val title = decodeHtmlText(m.groupValues[2])
                if (title.isNotEmpty() && seenIds.add(fileId)) {
                    entries.add(DriveFolderEntry(fileId = fileId, fileName = title))
                }
            }
        }

        return entries
    }

    @Suppress("DEPRECATION")
    private fun decodeHtmlText(raw: String): String {
        val decoded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Html.fromHtml(raw, Html.FROM_HTML_MODE_LEGACY).toString()
        } else {
            Html.fromHtml(raw).toString()
        }
        return decoded.replace('\u00A0', ' ').replace(Regex("""\s+"""), " ").trim()
    }

    @Throws(IOException::class)
    suspend fun downloadApk(
        info: VodAppVersionInfo,
        onProgress: (VodDownloadProgress) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val initialUrl = normalizeDownloadUrl(info.apkUrl)
        val firstHttpUrl = initialUrl.toHttpUrlOrNull()
            ?: throw IOException("APK 下載網址無效")
        if (!firstHttpUrl.isHttps) {
            throw IOException("APK 下載網址僅支援 HTTPS")
        }

        updateDir.mkdirs()
        cleanupOldApks()
        val targetFile = File(updateDir, "aladdin-vod-v${info.versionCode}.apk")
        val tempFile = File(updateDir, "aladdin-vod-v${info.versionCode}.apk.part")

        var currentUrl = firstHttpUrl
        repeat(3) { attempt ->
            coroutineContext.ensureActive()
            val req = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", VodHttpClient.USER_AGENT)
                .header("Accept", "*/*")
                .build()

            httpClient.newCall(req).execute().use { response ->
                if (!response.request.url.isHttps) {
                    throw IOException("下載連線降級為非 HTTPS，已中止下載")
                }
                if (!response.isSuccessful) {
                    throw IOException("下載失敗 (HTTP ${response.code})，請確認 Google Drive 檔案已設為「知道連結的任何人」")
                }
                val body = response.body ?: throw IOException("下載回應為空")
                val contentType = response.header("Content-Type").orEmpty().lowercase()

                // 若 Google Drive 回傳病毒掃描確認頁 HTML，自動提取確認表單網址進行二次請求
                if (contentType.contains("text/html")) {
                    val confirmSource = body.source()
                    if (confirmSource.request(MAX_FOLDER_HTML_BYTES + 1)) {
                        throw IOException("下載確認頁回應過大，請確認 Google Drive 連結是否有效")
                    }
                    val html = confirmSource.readString(Charsets.UTF_8)
                    val confirmedUrl = extractGoogleDriveConfirmUrl(html)
                        ?: throw IOException("Google Drive 回傳了網頁而非 APK（請確認該檔案已開啟公開檢視權限）")
                    if (attempt >= 2) {
                        throw IOException("Google Drive 確認下載逾時，請改用其他連結或稍後再試")
                    }
                    val nextUrl = confirmedUrl.toHttpUrlOrNull()
                        ?: throw IOException("無法解析 Google Drive 確認下載網址")
                    if (!nextUrl.isHttps) {
                        throw IOException("確認下載網址非 HTTPS，已中止下載")
                    }
                    currentUrl = nextUrl
                    return@use
                }

                val totalBytes = body.contentLength()
                if (totalBytes > MAX_APK_BYTES) {
                    throw IOException("APK 檔案超過大小上限（150 MB），已中止下載")
                }
                val source = body.source()
                val digest = if (info.sha256.isNotBlank()) MessageDigest.getInstance("SHA-256") else null
                var downloaded = 0L
                var lastReportMs = 0L

                try {
                    FileOutputStream(tempFile).use { out ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = source.read(buffer)
                            if (read == -1) break
                            downloaded += read
                            if (downloaded > MAX_APK_BYTES) {
                                throw IOException("APK 下載超過大小上限（150 MB），已中止下載")
                            }
                            out.write(buffer, 0, read)
                            digest?.update(buffer, 0, read)
                            val now = System.currentTimeMillis()
                            if (now - lastReportMs >= 150L) {
                                lastReportMs = now
                                onProgress(VodDownloadProgress(downloaded, totalBytes))
                            }
                        }
                        out.flush()
                    }
                } catch (err: Throwable) {
                    tempFile.delete()
                    throw err
                }
                onProgress(VodDownloadProgress(downloaded, totalBytes))

                if (!isValidApkZipHeader(tempFile)) {
                    tempFile.delete()
                    throw IOException("下載的檔案不是有效 APK（可能權限未公開或連結錯誤）")
                }

                if (digest != null) {
                    val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!actualSha.equals(info.sha256.trim(), ignoreCase = true)) {
                        tempFile.delete()
                        throw IOException("APK SHA-256 校驗失敗，已中止安裝")
                    }
                }

                verifyDownloadedApkArchive(tempFile)

                if (targetFile.exists()) targetFile.delete()
                if (!tempFile.renameTo(targetFile)) {
                    tempFile.copyTo(targetFile, overwrite = true)
                    tempFile.delete()
                }
                return@withContext targetFile
            }
        }
        throw IOException("下載失敗，請確認連結是否有效")
    }

    fun canInstallPackages(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            appContext.packageManager.canRequestPackageInstalls()
        } else {
            true
        }

    fun buildUnknownSourcesSettingsIntent(): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${appContext.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun buildInstallApkIntent(apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            appContext,
            "${appContext.packageName}.fileprovider",
            apkFile,
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun fetchText(url: HttpUrl): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", VodHttpClient.USER_AGENT)
            .header("Accept", "application/json, text/plain, */*")
            .build()
        httpClient.newCall(req).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code}")
            }
            val contentType = response.header("Content-Type").orEmpty().lowercase()
            if (contentType.contains("text/html")) {
                throw IOException("遠端回傳了網頁而非 JSON，請確認 Google Drive 檔案已設為「知道連結的任何人」")
            }
            val body = response.body ?: throw IOException("回應內容為空")
            val source = body.source()
            if (source.request(MAX_JSON_BYTES + 1)) {
                throw IOException("version.json 檔案過大")
            }
            return source.readString(Charsets.UTF_8)
        }
    }

    internal fun parseVersionJson(rawText: String, allowBlankApkUrl: Boolean = false): VodAppVersionInfo? {
        val cleaned = rawText.trim().removePrefix("\uFEFF")
        if (!cleaned.startsWith("{")) return null
        val obj = runCatching { JSONObject(cleaned) }.getOrNull() ?: return null
        val code = obj.optLong("versionCode", -1L)
        val name = obj.optString("versionName", "").trim()
        val apkUrl = obj.optString("apkUrl", "").trim()
        if (code <= 0L || name.isEmpty()) return null
        if (!allowBlankApkUrl && apkUrl.isEmpty()) return null
        return VodAppVersionInfo(
            versionCode = code,
            versionName = name,
            apkUrl = apkUrl,
            releaseNotes = obj.optString("releaseNotes", "").trim(),
            sha256 = obj.optString("sha256", "").trim(),
            forceUpdate = obj.optBoolean("forceUpdate", false),
        )
    }

    private fun extractGoogleDriveConfirmUrl(html: String): String? {
        val formTag = Regex("""<form\b[^>]*id=["']download-form["'][^>]*>""", RegexOption.IGNORE_CASE)
            .find(html)?.value
        val formAction = formTag?.let { extractHtmlAttr(it, "action") }
            ?: Regex("""action=["'](https://drive\.usercontent\.google\.com/download[^"']*)["']""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1)

        if (formAction != null) {
            val base = formAction.replace("&amp;", "&").toHttpUrlOrNull()
            if (base != null) {
                val builder = base.newBuilder()
                val inputTagRegex = Regex("""<input\b[^>]*>""", RegexOption.IGNORE_CASE)
                var added = 0
                for (m in inputTagRegex.findAll(html)) {
                    val tag = m.value
                    val type = extractHtmlAttr(tag, "type")
                    if (!type.equals("hidden", ignoreCase = true)) continue
                    val name = extractHtmlAttr(tag, "name") ?: continue
                    val value = extractHtmlAttr(tag, "value").orEmpty()
                    builder.setQueryParameter(name, value)
                    added++
                }
                if (added > 0) return builder.build().toString()
            }
        }

        val hrefConfirm = Regex(
            """href=["'](https://drive\.usercontent\.google\.com/download\?[^"']*confirm=[^"']*)["']""",
            RegexOption.IGNORE_CASE,
        ).find(html)?.groupValues?.get(1)
        return hrefConfirm?.replace("&amp;", "&")
    }

    private fun extractHtmlAttr(tag: String, attrName: String): String? {
        val match = Regex("""\b$attrName\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE).find(tag)
        return match?.groupValues?.get(1)
    }

    @Suppress("DEPRECATION")
    private fun verifyDownloadedApkArchive(apkFile: File) {
        val pm = appContext.packageManager
        val sigFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val archiveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(sigFlag.toLong()))
        } else {
            pm.getPackageArchiveInfo(apkFile.absolutePath, sigFlag)
        }
        if (archiveInfo == null) {
            apkFile.delete()
            throw IOException("下載的檔案無法解析為有效 Android APK，已中止安裝")
        }
        if (archiveInfo.packageName != appContext.packageName) {
            apkFile.delete()
            throw IOException("APK 套件名稱不符（${archiveInfo.packageName}），已中止安裝")
        }
        val archiveVersionCode = PackageInfoCompat.getLongVersionCode(archiveInfo)
        val currentVersionCode = getCurrentVersionCode()
        if (archiveVersionCode < currentVersionCode) {
            apkFile.delete()
            throw IOException("APK 版本號（$archiveVersionCode）低於目前安裝版本（$currentVersionCode），已中止安裝")
        }
        val archiveSigs = extractSignatureSha256Set(archiveInfo)
        if (archiveSigs.isEmpty()) {
            apkFile.delete()
            throw IOException("下載的 APK 缺少有效簽章憑證，已中止安裝")
        }
        val installedInfo = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(appContext.packageName, PackageManager.PackageInfoFlags.of(sigFlag.toLong()))
            } else {
                pm.getPackageInfo(appContext.packageName, sigFlag)
            }
        }.getOrNull()
        val installedSigs = installedInfo?.let(::extractSignatureSha256Set).orEmpty()
        if (installedSigs.isNotEmpty() && installedSigs.intersect(archiveSigs).isEmpty()) {
            apkFile.delete()
            throw IOException("APK 簽章憑證與目前安裝版本不一致，已中止安裝")
        }
    }

    @Suppress("DEPRECATION")
    private fun extractSignatureSha256Set(pkgInfo: PackageInfo): Set<String> {
        val rawSigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pkgInfo.signingInfo
            when {
                info == null -> null
                info.hasMultipleSigners() -> info.apkContentsSigners
                else -> info.signingCertificateHistory
            }
        } else {
            pkgInfo.signatures
        } ?: return emptySet()

        val md = MessageDigest.getInstance("SHA-256")
        return rawSigs.mapNotNull { sig ->
            runCatching {
                md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
            }.getOrNull()
        }.toSet()
    }

    private fun isValidApkZipHeader(file: File): Boolean {
        if (!file.isFile || file.length() < 4L) return false
        return runCatching {
            file.inputStream().use { input ->
                val header = ByteArray(4)
                input.read(header) == 4 &&
                    header[0] == 0x50.toByte() &&
                    header[1] == 0x4B.toByte() &&
                    header[2] == 0x03.toByte() &&
                    header[3] == 0x04.toByte()
            }
        }.getOrDefault(false)
    }
}
