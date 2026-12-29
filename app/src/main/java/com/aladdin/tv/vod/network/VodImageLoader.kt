package com.aladdin.tv.vod.network

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.ImageView
import com.aladdin.tv.R
import com.aladdin.tv.vod.model.PosterHash
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

/**
 * 輕量級海報圖片載入器：
 * - 記憶體 LruCache + 磁碟快取 + 取樣降載
 * - 同 URL 併發鎖去重，避免重複下載相同海報
 * - 每寫入 20 筆才背景清理磁碟快取，減少列表捲動時的磁碟 I/O
 */
class VodImageLoader(
    private val httpClient: VodHttpClient,
    cacheDir: File,
    private val scope: CoroutineScope,
) {
    private val diskFolder = File(cacheDir, "vod-posters")
    @Volatile private var maxDiskBytes = 300L * 1024 * 1024
    @Volatile private var maxDiskAgeMs = 30L * 24L * 60L * 60L * 1000L

    fun updateDiskPolicy(maxBytes: Long, maxAgeMs: Long, indexLimit: Int) {
        maxDiskBytes = maxBytes.coerceAtLeast(32L * 1024 * 1024)
        maxDiskAgeMs = maxAgeMs.coerceAtLeast(24L * 60L * 60L * 1000L)
        val safeLimit = indexLimit.coerceIn(512, 8192)
        fingerprints.resize(safeLimit)
        thumbnails.resize(safeLimit)
    }

    fun pruneNow() {
        pruneDiskCache()
    }
    private val touchIntervalMs = 6L * 60L * 60L * 1000L
    private val posterNetworkBudgetMs = 12_000L
    private val writesSincePrune = AtomicInteger(0)
    private val lockStripes = Array(64) { Any() }
    private val posterSlots = Semaphore(if (Runtime.getRuntime().maxMemory() <= 128L * 1024 * 1024) 3 else 6)
    private val fingerprints = LruCache<String, Long>(4096)
    private val thumbnails = LruCache<String, ByteArray>(4096)
    internal fun fingerprint(url: String): Long? = fingerprints.get(url)
    internal fun thumbnail(url: String): ByteArray? = thumbnails.get(url)
    internal var onFingerprintUpdated: (() -> Unit)? = null

    // IO only. 僅讀取已產生的雜湊與縮圖 sidecar，不在切頁路徑解碼原圖避免卡頓
    internal fun restoreFingerprint(url: String) {
        if (url.isBlank()) return
        val needHash = fingerprint(url) == null
        val needThumb = thumbnail(url) == null
        if (!needHash && !needThumb) return
        val file = File(diskFolder, sha256(url))
        if (!file.isFile) return
        if (needHash) {
            val sidecar = File(diskFolder, file.name + ".dh1")
            if (sidecar.length() == 8L) {
                runCatching<Unit> {
                    fingerprints.put(url, java.io.DataInputStream(sidecar.inputStream()).use { it.readLong() })
                }
            }
        }
        if (needThumb) {
            val thumbFile = File(diskFolder, file.name + ".th1")
            if (thumbFile.length() == PosterHash.THUMB_BYTES.toLong()) {
                runCatching<Unit> {
                    val bytes = thumbFile.readBytes()
                    if (bytes.size == PosterHash.THUMB_BYTES) thumbnails.put(url, bytes)
                }
            }
        }
    }

    // Called on IO under the image's stripe lock. Sidecars share the image cache's eviction policy.
    private fun remember(url: String, file: File, bitmap: Bitmap, downloaded: Boolean) {
        memoryCache.put(url, bitmap)
        rememberFingerprint(url, file, bitmap, downloaded)
    }

    private fun rememberFingerprint(url: String, file: File, bitmap: Bitmap, downloaded: Boolean) {
        val hadInMemory = fingerprints.get(url) != null && thumbnails.get(url) != null
        val sidecar = File(diskFolder, file.name + ".dh1")
        val thumbFile = File(diskFolder, file.name + ".th1")
        fingerprints.remove(url)
        thumbnails.remove(url)
        runCatching {
            if (downloaded) {
                sidecar.delete()
                thumbFile.delete()
            }
            if (bitmap.width < 72 || bitmap.height < 72) return
            val savedHash = if (!downloaded && sidecar.length() == 8L)
                java.io.DataInputStream(sidecar.inputStream()).use { it.readLong() } else null
            val savedThumb = if (!downloaded && thumbFile.length() == PosterHash.THUMB_BYTES.toLong())
                thumbFile.readBytes().takeIf { it.size == PosterHash.THUMB_BYTES } else null
            var computedThumb: ByteArray? = savedThumb
            val hash = if (savedHash != null && savedThumb != null) {
                savedHash
            } else {
                // Progressive downsampling reduces aliasing between different poster resolutions.
                var scaled = bitmap
                for (width in intArrayOf(72, 36, 18, 9)) {
                    val height = width * 8 / 9
                    val next = Bitmap.createScaledBitmap(scaled, width, height, true)
                    if (scaled !== bitmap && scaled !== next) scaled.recycle()
                    scaled = next
                    if (width == PosterHash.THUMB_WIDTH && height == PosterHash.THUMB_HEIGHT && computedThumb == null) {
                        val px18 = IntArray(PosterHash.THUMB_BYTES)
                        scaled.getPixels(px18, 0, PosterHash.THUMB_WIDTH, 0, 0, PosterHash.THUMB_WIDTH, PosterHash.THUMB_HEIGHT)
                        computedThumb = PosterHash.grayThumbnail(px18)
                    }
                }
                val pixels = IntArray(72)
                scaled.getPixels(pixels, 0, 9, 0, 0, 9, 8)
                scaled.recycle()
                savedHash ?: PosterHash.compute(pixels)
            } ?: return
            fingerprints.put(url, hash)
            computedThumb?.let { thumbnails.put(url, it) }
            val wroteNew = (savedHash == null || savedThumb == null)
            if (savedHash == null && file.isFile) {
                java.io.DataOutputStream(sidecar.outputStream()).use { it.writeLong(hash) }
            }
            if (savedThumb == null && computedThumb != null && file.isFile) {
                thumbFile.writeBytes(computedThumb)
            }
            if (wroteNew || !hadInMemory) {
                onFingerprintUpdated?.invoke()
            }
        }
    }

    private fun lockFor(key: String): Any =
        lockStripes[(key.hashCode() and Int.MAX_VALUE) % lockStripes.size]

    private val memoryCache: LruCache<String, Bitmap> = run {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        val cacheKb = (maxKb / 6).coerceIn(6144, 32768)
        object : LruCache<String, Bitmap>(cacheKb) {
            override fun sizeOf(key: String, value: Bitmap): Int =
                (value.byteCount / 1024).coerceAtLeast(1)
        }
    }

    fun load(
        imageView: ImageView,
        url: String,
        referer: String? = null,
        targetWidthPx: Int = 260,
        targetHeightPx: Int = 380,
        fallbackUrls: List<Pair<String, String?>> = emptyList(),
    ) {
        val previousJob = imageView.getTag(R.id.vod_tag_image_job) as? Job
        previousJob?.cancel()
        imageView.setTag(R.id.vod_tag_image_job, null)

        val candidates = buildList<Pair<String, String?>> {
            if (url.isNotBlank()) add(url to referer)
            for ((fbUrl, fbRef) in fallbackUrls) {
                if (fbUrl.isNotBlank() && none { it.first == fbUrl }) add(fbUrl to fbRef)
            }
        }
        if (candidates.isEmpty()) {
            imageView.setTag(R.id.vod_tag_image_url, null)
            imageView.animate().cancel()
            imageView.alpha = 1f
            imageView.setImageDrawable(null)
            return
        }

        val tagKey = candidates.first().first
        imageView.setTag(R.id.vod_tag_image_url, tagKey)

        for ((candUrl, _) in candidates) {
            val memBitmap = memoryCache.get(candUrl)
            if (memBitmap != null && !memBitmap.isRecycled) {
                imageView.animate().cancel()
                imageView.alpha = 1f
                imageView.setImageBitmap(memBitmap)
                return
            }
        }

        imageView.animate().cancel()
        imageView.setImageDrawable(null)
        val job = scope.launch {
            // 先掃過全部候選（主圖＋備援）的磁碟快取，避免備援已在磁碟卻先卡死等待失效主圖的網路逾時
            var loaded: Pair<Bitmap, Boolean>? = withContext(Dispatchers.IO) {
                var hit: Pair<Bitmap, Boolean>? = null
                for ((candUrl, _) in candidates) {
                    hit = loadBitmapFromDisk(candUrl, targetWidthPx, targetHeightPx)
                    if (hit != null) break
                }
                hit
            }
            if (loaded == null) {
                val deadlineMs = android.os.SystemClock.elapsedRealtime() + posterNetworkBudgetMs
                for ((candUrl, candRef) in candidates) {
                    val remainingMs = deadlineMs - android.os.SystemClock.elapsedRealtime()
                    if (remainingMs <= 0L) break
                    loaded = withTimeoutOrNull(remainingMs) {
                        posterSlots.withPermit {
                            loadBitmapFromNetwork(candUrl, candRef, targetWidthPx, targetHeightPx)
                        }
                    }
                    if (loaded != null) break
                }
            }
            val bitmap = loaded?.first
            val fromNetwork = loaded?.second == true
            if (imageView.getTag(R.id.vod_tag_image_url) == tagKey && bitmap != null && !bitmap.isRecycled) {
                imageView.setImageBitmap(bitmap)
                if (fromNetwork) {
                    imageView.alpha = 0.35f
                    imageView.animate().alpha(1f).setDuration(90L).start()
                } else {
                    imageView.alpha = 1f
                }
            }
        }
        imageView.setTag(R.id.vod_tag_image_job, job)
    }

    private fun loadBitmapFromDisk(
        url: String,
        reqWidth: Int,
        reqHeight: Int,
    ): Pair<Bitmap, Boolean>? {
        memoryCache.get(url)?.takeIf { !it.isRecycled }?.let { return it to false }
        val key = sha256(url)
        val lock = lockFor(key)
        val file = File(diskFolder, key)
        val diskBytes = synchronized(lock) {
            memoryCache.get(url)?.takeIf { !it.isRecycled }?.let { return it to false }
            if (!file.isFile || file.length() <= 0L) return null
            val now = System.currentTimeMillis()
            if (now - file.lastModified() >= touchIntervalMs) {
                runCatching { file.setLastModified(now) }
                val sidecar = File(diskFolder, file.name + ".dh1")
                if (sidecar.isFile) runCatching { sidecar.setLastModified(now) }
            }
            runCatching { file.readBytes() }.getOrNull()
        } ?: return null

        val cachedBitmap = decodeSampledBitmap(diskBytes, reqWidth, reqHeight)
        if (cachedBitmap != null) {
            synchronized(lock) { remember(url, file, cachedBitmap, false) }
            return cachedBitmap to false
        }
        // 磁碟快取若為舊版寫入的損壞檔或錯誤頁，立即清除並改走網路重抓
        synchronized(lock) { runCatching { file.delete() } }
        return null
    }

    private suspend fun loadBitmapFromNetwork(
        url: String,
        referer: String?,
        reqWidth: Int,
        reqHeight: Int,
    ): Pair<Bitmap, Boolean>? {
        memoryCache.get(url)?.takeIf { !it.isRecycled }?.let { return it to false }
        val fetched = try {
            httpClient.fetchBytesCancellable(url, referer)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        return withContext(Dispatchers.IO) {
            val bitmap = decodeSampledBitmap(fetched, reqWidth, reqHeight) ?: return@withContext null
            val key = sha256(url)
            val lock = lockFor(key)
            val file = File(diskFolder, key)
            synchronized(lock) {
                saveToDisk(file, fetched)
                remember(url, file, bitmap, true)
            }
            bitmap to true
        }
    }

    /**
     * 背景預抓最新上架作品海報至磁碟（不解碼至記憶體，零 RAM 負擔），
     * 若磁碟已有快取則更新時間戳以優先保留最新熱門片海報。
     */
    fun prefetchToDisk(url: String, referer: String? = null) {
        if (url.isBlank()) return
        val key = sha256(url)
        val lock = lockFor(key)
        val file = File(diskFolder, key)
        // 僅在查檔與更新時間戳時持鎖，網路下載移出鎖外避免阻塞前景磁碟讀取
        val alreadyExists = synchronized(lock) {
            if (file.isFile && file.length() > 0L) {
                val now = System.currentTimeMillis()
                if (now - file.lastModified() >= touchIntervalMs) {
                    runCatching { file.setLastModified(now) }
                }
                true
            } else {
                false
            }
        }
        if (alreadyExists) return
        val fetched = runCatching { httpClient.fetchBytes(url, referer) }.getOrNull() ?: return
        if (!isDecodableImageBounds(fetched)) return
        synchronized(lock) {
            if (!file.isFile || file.length() == 0L) {
                saveToDisk(file, fetched)
            }
        }
    }

    private fun isDecodableImageBounds(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
        return bounds.outWidth > 0 && bounds.outHeight > 0
    }

    private fun decodeSampledBitmap(bytes: ByteArray, reqWidth: Int, reqHeight: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var inSampleSize = 1
        while (bounds.outHeight / inSampleSize > reqHeight * 2 ||
            bounds.outWidth / inSampleSize > reqWidth * 2
        ) {
            inSampleSize *= 2
        }

        val opts = BitmapFactory.Options().apply {
            this.inSampleSize = inSampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull()
    }

    private fun saveToDisk(file: File, bytes: ByteArray) {
        runCatching {
            File(diskFolder, file.name + ".dh1").delete()
            File(diskFolder, file.name + ".th1").delete()
            diskFolder.mkdirs()
            val tmp = File(diskFolder, "${file.name}.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
            if (writesSincePrune.incrementAndGet() >= 20) {
                writesSincePrune.set(0)
                pruneDiskCache()
            }
        }
    }

    private val pruneLock = Any()

    private fun pruneDiskCache() = synchronized(pruneLock) {
        val now = System.currentTimeMillis()
        val allFiles = diskFolder.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") } ?: return@synchronized
        val mainNames = HashSet<String>()
        val mainFiles = ArrayList<File>(allFiles.size)
        val sidecars = ArrayList<File>()
        for (f in allFiles) {
            if (f.name.endsWith(".dh1") || f.name.endsWith(".th1")) {
                sidecars.add(f)
            } else {
                mainNames.add(f.name)
                mainFiles.add(f)
            }
        }
        // 清理失去主圖的孤兒 .dh1 / .th1 sidecar
        for (sc in sidecars) {
            val baseName = sc.name.removeSuffix(".dh1").removeSuffix(".th1")
            if (baseName !in mainNames) sc.delete()
        }
        // 先拍下時間與大小快照再排序，避免並發寫入／刪除導致 TimSort 拋 IllegalArgumentException
        var total = 0L
        val snapshots = mainFiles.map { f -> Triple(f, f.lastModified(), f.length()) }
            .sortedByDescending { it.second }
        for ((f, modifiedMs, sizeBytes) in snapshots) {
            val age = (now - modifiedMs).coerceAtLeast(0L)
            val sidecar = File(diskFolder, f.name + ".dh1")
            val thumbFile = File(diskFolder, f.name + ".th1")
            if (age > maxDiskAgeMs) {
                runCatching { f.delete() }
                if (sidecar.isFile) runCatching { sidecar.delete() }
                if (thumbFile.isFile) runCatching { thumbFile.delete() }
            } else {
                total += sizeBytes +
                    (if (sidecar.isFile) sidecar.length() else 0L) +
                    (if (thumbFile.isFile) thumbFile.length() else 0L)
                if (total > maxDiskBytes) {
                    runCatching { f.delete() }
                    if (sidecar.isFile) runCatching { sidecar.delete() }
                    if (thumbFile.isFile) runCatching { thumbFile.delete() }
                }
            }
        }
    }

    fun diskCacheSizeBytes(): Long = runCatching {
        diskFolder.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".tmp") }
            ?.sumOf { it.length() }
            ?: 0L
    }.getOrDefault(0L)

    fun trimMemory() {
        memoryCache.trimToSize(memoryCache.maxSize() / 3)
    }

    fun clearMemoryOnly() {
        fingerprints.evictAll()
        thumbnails.evictAll()
        memoryCache.evictAll()
    }

    fun clearDiskOnly() {
        runCatching {
            diskFolder.listFiles()?.forEach { it.delete() }
        }
    }

    fun clear() {
        clearMemoryOnly()
        clearDiskOnly()
    }

    private fun sha256(input: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
            .let { bytes ->
                val hex = "0123456789abcdef"
                buildString(bytes.size * 2) {
                    for (byte in bytes) {
                        append(hex[(byte.toInt() ushr 4) and 15])
                        append(hex[byte.toInt() and 15])
                    }
                }
            }
}
