package com.aladdin.tv.vod.network

import android.util.AtomicFile
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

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
    @Volatile private var cacheTtlMs: Long = TimeUnit.HOURS.toMillis(1),
    @Volatile private var maxCacheBytes: Long = 100L * 1024 * 1024,
) {
    fun updateCachePolicy(cacheTtlMs: Long, maxCacheBytes: Long) {
        this.cacheTtlMs = cacheTtlMs.coerceAtLeast(TimeUnit.MINUTES.toMillis(5))
        this.maxCacheBytes = maxCacheBytes.coerceAtLeast(10L * 1024 * 1024)
    }

    fun pruneNow() {
        pruneCacheFolder()
    }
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

        val cachedAgeMs = if (cacheFile.isFile) (System.currentTimeMillis() - cacheFile.lastModified()).coerceAtLeast(0L) else Long.MAX_VALUE
        val cached = if (cacheFile.isFile && cachedAgeMs <= MAX_STALE_MS) {
            runCatching { cacheFile.readText(Charsets.UTF_8) }.getOrNull()
        } else {
            null
        }

        if (!forceRefresh && !cached.isNullOrEmpty() && cachedAgeMs < cacheTtlMs) {
            return VodHtmlFetchResult(html = cached, fromCache = true, latencyMs = 0L)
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
    suspend fun fetchBytesCancellable(urlString: String, referer: String? = null): ByteArray {
        var target = urlString.toHttpUrl()
        repeat(5) {
            val reqBuilder = Request.Builder()
                .url(target)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "image/webp,image/apng,image/*,*/*;q=0.8")
            if (!referer.isNullOrBlank()) {
                reqBuilder.header("Referer", referer)
            }
            val (redirectTarget, bytes) = suspendCancellableCoroutine<Pair<HttpUrl?, ByteArray?>> { cont ->
                val call = client.newCall(reqBuilder.build())
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) cont.resumeWithException(e)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        response.use { res ->
                            try {
                                if (res.isRedirect) {
                                    val next = res.header("Location")?.let(target::resolve)
                                        ?: throw IOException("Missing redirect location")
                                    if (!next.isHttps && next.scheme != "http") {
                                        throw IOException("Unsupported redirect scheme")
                                    }
                                    if (cont.isActive) cont.resume(next to null)
                                } else {
                                    if (!res.isSuccessful) throw IOException("HTTP ${res.code}")
                                    val body = res.body ?: throw IOException("Empty image body")
                                    val source = body.source()
                                    if (source.request(MAX_IMAGE_BYTES + 1)) {
                                        throw IOException("Image exceeds size limit")
                                    }
                                    if (cont.isActive) cont.resume(null to source.readByteArray())
                                }
                            } catch (e: IOException) {
                                if (cont.isActive) cont.resumeWithException(e)
                            }
                        }
                    }
                })
            }
            if (bytes != null) return bytes
            target = redirectTarget ?: throw IOException("Missing redirect location")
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

    @Throws(IOException::class)
    suspend fun fetchHtmlCancellable(
        urlString: String,
        forceRefresh: Boolean = false,
        cookieHeader: String? = null,
    ): String = fetchHtmlWithMetaCancellable(
        urlString = urlString,
        forceRefresh = forceRefresh,
        cookieHeader = cookieHeader,
    ).html

    /**
     * 可取消的非同步 HTML 請求：協程取消或 timeout 時會立即呼叫 OkHttp `Call.cancel()` 終止連線，
     * 避免快速切頁或起播提取超時仍阻塞 IO 執行緒。
     */
    @Throws(IOException::class)
    suspend fun fetchHtmlWithMetaCancellable(
        urlString: String,
        forceRefresh: Boolean = false,
        cookieHeader: String? = null,
        fallbackToStaleOnError: Boolean = true,
        autoCache: Boolean = true,
    ): VodHtmlFetchResult {
        val url = urlString.toHttpUrl()
        val cacheKey = sha256("$urlString|${cookieHeader.orEmpty()}")
        val cacheFile = File(htmlCacheFolder, cacheKey)

        val cachedAgeMs = if (cacheFile.isFile) (System.currentTimeMillis() - cacheFile.lastModified()).coerceAtLeast(0L) else Long.MAX_VALUE
        val cached = if (cacheFile.isFile && cachedAgeMs <= MAX_STALE_MS) {
            runCatching { cacheFile.readText(Charsets.UTF_8) }.getOrNull()
        } else {
            null
        }

        if (!forceRefresh && !cached.isNullOrEmpty() && cachedAgeMs < cacheTtlMs) {
            return VodHtmlFetchResult(html = cached, fromCache = true, latencyMs = 0L)
        }

        val startNs = System.nanoTime()
        val fresh = try {
            executeTextRequestCancellable(url, cookieHeader)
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

    @Throws(IOException::class)
    private suspend fun executeTextRequestCancellable(originUrl: HttpUrl, cookieHeader: String?): String {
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
            val result = executeCallCancellable(reqBuilder.build()) { response ->
                if (response.isRedirect) {
                    val next = response.header("Location")?.let(target::resolve)
                    if (next == null || !isSameSite(originUrl, next)) {
                        throw IOException("Unsupported cross-site redirect")
                    }
                    null to next
                } else {
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    val body = response.body ?: throw IOException("Empty response body")
                    val source = body.source()
                    if (source.request(MAX_PAGE_BYTES + 1)) {
                        throw IOException("Response exceeds size limit")
                    }
                    val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
                    source.readString(charset) to null
                }
            }
            val text = result.first
            if (text != null) return text
            target = result.second ?: throw IOException("Missing redirect location")
        }
        throw IOException("Too many redirects")
    }

    private suspend fun <T> executeCallCancellable(request: Request, handler: (Response) -> T): T =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { res ->
                        try {
                            val value = handler(res)
                            if (cont.isActive) cont.resume(value)
                        } catch (t: Throwable) {
                            if (cont.isActive) cont.resumeWithException(t)
                        }
                    }
                }
            })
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

    private val pruneLock = Any()

    private fun pruneCacheFolder() = synchronized(pruneLock) {
        val now = System.currentTimeMillis()
        var totalBytes = 0L
        // 先拍下檔案時間與大小快照再排序，避免並發寫入／刪除導致 TimSort 拋 IllegalArgumentException
        val snapshots = htmlCacheFolder.listFiles()
            ?.filter { it.isFile && it.name.length == 64 }
            ?.map { Triple(it, it.lastModified(), it.length()) }
            ?.sortedByDescending { it.second }
            ?: return@synchronized
        for ((file, modifiedMs, sizeBytes) in snapshots) {
            val age = (now - modifiedMs).coerceAtLeast(0L)
            if (age > MAX_STALE_MS) {
                runCatching { file.delete() }
            } else {
                totalBytes += sizeBytes
                if (totalBytes > maxCacheBytes) {
                    runCatching { file.delete() }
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
