package com.aladdin.tv.vod.network

import android.util.AtomicFile
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class VodCachedHtml(
    val html: String,
    val isFresh: Boolean,
    val ageMs: Long,
)

data class VodHtmlFetchResult(
    val html: String,
    val fromCache: Boolean,
    val latencyMs: Long,
)

class VodHttpClient(
    cacheDir: File,
    private val cacheTtlMs: Long = TimeUnit.HOURS.toMillis(1),
    private val maxCacheBytes: Long = 100L * 1024 * 1024,
) {
    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        private const val MAX_PAGE_BYTES = 3L * 1024 * 1024
        private const val MAX_IMAGE_BYTES = 5L * 1024 * 1024
        private val MAX_STALE_MS = TimeUnit.DAYS.toMillis(14)
    }

    private val htmlCacheFolder = File(cacheDir, "vod-html-cache")
    private val writesSincePrune = AtomicInteger(0)

    val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    fun readCachedHtml(
        urlString: String,
        cookieHeader: String? = null,
        maxStaleMs: Long = MAX_STALE_MS,
    ): VodCachedHtml? {
        val cacheKey = sha256("$urlString|${cookieHeader.orEmpty()}")
        val cacheFile = File(htmlCacheFolder, cacheKey)
        if (!cacheFile.isFile) return null
        val age = (System.currentTimeMillis() - cacheFile.lastModified()).coerceAtLeast(0L)
        if (age > maxStaleMs) return null
        val content = runCatching { cacheFile.readText(Charsets.UTF_8) }.getOrNull()
        if (content.isNullOrEmpty()) return null
        return VodCachedHtml(
            html = content,
            isFresh = age < cacheTtlMs,
            ageMs = age,
        )
    }

    fun isCacheFresh(urlString: String, cookieHeader: String? = null): Boolean {
        val cacheKey = sha256("$urlString|${cookieHeader.orEmpty()}")
        val cacheFile = File(htmlCacheFolder, cacheKey)
        if (!cacheFile.isFile || cacheFile.length() == 0L) return false
        val age = System.currentTimeMillis() - cacheFile.lastModified()
        return age in 0 until cacheTtlMs
    }

    @Throws(IOException::class)
    fun fetchHtml(urlString: String, forceRefresh: Boolean = false, cookieHeader: String? = null): String =
        fetchHtmlWithMeta(urlString, forceRefresh = forceRefresh, cookieHeader = cookieHeader).html

    @Throws(IOException::class)
    fun fetchHtmlWithMeta(
        urlString: String,
        forceRefresh: Boolean = false,
        cookieHeader: String? = null,
        fallbackToStaleOnError: Boolean = true,
        autoCache: Boolean = true,
    ): VodHtmlFetchResult {
        val url = urlString.toHttpUrl()
        val cacheKey = sha256("$urlString|${cookieHeader.orEmpty()}")
        val cacheFile = File(htmlCacheFolder, cacheKey)

        val cached = if (cacheFile.isFile) {
            runCatching { cacheFile.readText(Charsets.UTF_8) }.getOrNull()
        } else {
            null
        }

        if (!forceRefresh && !cached.isNullOrEmpty()) {
            val age = System.currentTimeMillis() - cacheFile.lastModified()
            if (age in 0 until cacheTtlMs) {
                return VodHtmlFetchResult(html = cached, fromCache = true, latencyMs = 0L)
            }
        }

        val startNs = System.nanoTime()
        val fresh = try {
            executeTextRequest(url, cookieHeader)
        } catch (error: IOException) {
            if (fallbackToStaleOnError && !cached.isNullOrEmpty()) {
                return VodHtmlFetchResult(html = cached, fromCache = true, latencyMs = 0L)
            }
            throw error
        }
        val latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs).coerceAtLeast(1L)

        if (autoCache && !looksLikeChallengeOrErrorPage(fresh)) {
            saveHtmlCache(cacheFile, fresh)
        }
        return VodHtmlFetchResult(html = fresh, fromCache = false, latencyMs = latencyMs)
    }

    /**
     * 由呼叫端在確認 HTML 解析有效後寫入磁碟快取，避免驗證頁或異常 HTTP 200 覆蓋既有良好快取。
     */
    fun saveCachedHtml(urlString: String, html: String, cookieHeader: String? = null) {
        if (looksLikeChallengeOrErrorPage(html)) return
        val cacheKey = sha256("$urlString|${cookieHeader.orEmpty()}")
        saveHtmlCache(File(htmlCacheFolder, cacheKey), html)
    }

    private fun looksLikeChallengeOrErrorPage(html: String): Boolean {
        if (html.isBlank()) return true
        val head = html.take(4096).lowercase()
        return head.contains("just a moment") ||
            head.contains("cf-browser-verification") ||
            head.contains("cf-challenge") ||
            head.contains("checking your browser") ||
            head.contains("attention required! | cloudflare") ||
            head.contains("enable javascript and cookies to continue")
    }

    @Throws(IOException::class)
    fun fetchBytes(urlString: String, referer: String? = null): ByteArray {
        var target = urlString.toHttpUrl()
        repeat(5) {
            val reqBuilder = Request.Builder()
                .url(target)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "image/webp,image/apng,image/*,*/*;q=0.8")
            if (!referer.isNullOrBlank()) {
                reqBuilder.header("Referer", referer)
            }
            client.newCall(reqBuilder.build()).execute().use { response ->
                if (response.isRedirect) {
                    val next = response.header("Location")?.let(target::resolve)
                        ?: throw IOException("Missing redirect location")
                    if (!next.isHttps && next.scheme != "http") {
                        throw IOException("Unsupported redirect scheme")
                    }
                    target = next
                } else {
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    val body = response.body ?: throw IOException("Empty image body")
                    val source = body.source()
                    if (source.request(MAX_IMAGE_BYTES + 1)) {
                        throw IOException("Image exceeds size limit")
                    }
                    return source.readByteArray()
                }
            }
        }
        throw IOException("Too many redirects")
    }

    @Throws(IOException::class)
    private fun executeTextRequest(originUrl: HttpUrl, cookieHeader: String?): String {
        if (!originUrl.isHttps) {
            throw IOException("僅允許透過 HTTPS 請求站點頁面")
        }
        var target = originUrl
        repeat(5) {
            val reqBuilder = Request.Builder()
                .url(target)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-TW,zh;q=0.9,en;q=0.8")
            if (!cookieHeader.isNullOrBlank()) {
                reqBuilder.header("Cookie", cookieHeader)
            }
            client.newCall(reqBuilder.build()).execute().use { response ->
                if (response.isRedirect) {
                    val next = response.header("Location")?.let(target::resolve)
                    if (next == null || !isSameSite(originUrl, next)) {
                        throw IOException("Unsupported cross-site redirect")
                    }
                    target = next
                } else {
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    val body = response.body ?: throw IOException("Empty response body")
                    val source = body.source()
                    if (source.request(MAX_PAGE_BYTES + 1)) {
                        throw IOException("Response exceeds size limit")
                    }
                    val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
                    return source.readString(charset)
                }
            }
        }
        throw IOException("Too many redirects")
    }

    private fun saveHtmlCache(file: File, content: String) {
        try {
            htmlCacheFolder.mkdirs()
            val atomic = AtomicFile(file)
            val stream = atomic.startWrite()
            try {
                stream.write(content.toByteArray(Charsets.UTF_8))
                atomic.finishWrite(stream)
            } catch (error: IOException) {
                atomic.failWrite(stream)
                throw error
            }
            if (writesSincePrune.incrementAndGet() >= 10) {
                writesSincePrune.set(0)
                pruneCacheFolder()
            }
        } catch (_: IOException) {
            // 磁碟快取失敗時不影響主流程
        }
    }

    private fun pruneCacheFolder() {
        val now = System.currentTimeMillis()
        var totalBytes = 0L
        htmlCacheFolder.listFiles()
            ?.filter { it.isFile && it.name.length == 64 }
            ?.sortedByDescending { it.lastModified() }
            ?.forEach { file ->
                val age = (now - file.lastModified()).coerceAtLeast(0L)
                if (age > MAX_STALE_MS) {
                    file.delete()
                } else {
                    totalBytes += file.length()
                    if (totalBytes > maxCacheBytes) {
                        file.delete()
                    }
                }
            }
    }

    fun cacheSizeBytes(): Long = runCatching {
        htmlCacheFolder.listFiles()
            ?.filter { it.isFile }
            ?.sumOf { it.length() }
            ?: 0L
    }.getOrDefault(0L)

    fun clearCache() {
        htmlCacheFolder.listFiles()?.forEach { it.delete() }
    }

    fun cancelAll() {
        client.dispatcher.cancelAll()
    }

    fun shutdown() {
        runCatching {
            client.dispatcher.cancelAll()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    private fun isSameSite(origin: HttpUrl, target: HttpUrl): Boolean {
        if (!target.isHttps || target.port != 443) return false
        val originHost = origin.host.removePrefix("www.").lowercase()
        val targetHost = target.host.removePrefix("www.").lowercase()
        if (originHost == targetHost) return true
        val allowedPairs = setOf(
            setOf("gimytw.cc", "gimytv.io"),
            setOf("tw.dramaq.io", "tw.kantv.app"),
            setOf("chinaq.net", "chinaq.fun"),
        )
        return allowedPairs.any { originHost in it && targetHost in it }
    }

    private fun sha256(input: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
