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
    private val maxDiskBytes = 150L * 1024 * 1024
    private val maxDiskAgeMs = 14L * 24L * 60L * 60L * 1000L
    private val touchIntervalMs = 6L * 60L * 60L * 1000L
    private val writesSincePrune = AtomicInteger(0)
    private val lockStripes = Array(64) { Any() }
    private val posterSlots = Semaphore(if (Runtime.getRuntime().maxMemory() <= 128L * 1024 * 1024) 3 else 6)
    private val fingerprints = LruCache<String, Long>(2048)
    internal fun fingerprint(url: String): Long? = fingerprints.get(url)

    // IO only. Never initiate a download or populate the display bitmap cache here.
    internal fun restoreFingerprint(url: String) {
        if (url.isBlank() || fingerprint(url) != null) return
        val file = File(diskFolder, sha256(url))
        val sidecar = File(diskFolder, file.name + ".dh1")
        if (!file.isFile) return
        runCatching<Unit> {
            if (sidecar.length() == 8L) {
                fingerprints.put(url, java.io.DataInputStream(sidecar.inputStream()).use { it.readLong() })
            } else if (file.length() in 1..2_000_000L) {
                val thumbnail = decodeSampledBitmap(file.readBytes(), 144, 192) ?: return
                try {
                    rememberFingerprint(url, file, thumbnail, false)
                } finally {
                    thumbnail.recycle()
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
        val sidecar = File(diskFolder, file.name + ".dh1")
        fingerprints.remove(url)
        runCatching {
            if (downloaded) sidecar.delete()
            if (bitmap.width < 72 || bitmap.height < 72) return
            val saved = if (!downloaded && sidecar.length() == 8L)
                java.io.DataInputStream(sidecar.inputStream()).use { it.readLong() } else null
            val hash = saved ?: run {
                // Progressive downsampling reduces aliasing between different poster resolutions.
                var scaled = bitmap
                for (width in intArrayOf(72, 36, 18, 9)) {
                    val next = Bitmap.createScaledBitmap(scaled, width, width * 8 / 9, true)
                    if (scaled !== bitmap && scaled !== next) scaled.recycle()
                    scaled = next
                }
                val pixels = IntArray(72)
                scaled.getPixels(pixels, 0, 9, 0, 0, 9, 8)
                scaled.recycle()
                PosterHash.compute(pixels)
            } ?: return
            fingerprints.put(url, hash)
            if (saved == null && file.isFile) java.io.DataOutputStream(sidecar.outputStream()).use { it.writeLong(hash) }
        }
    }

    private fun lockFor(key: String): Any =
        lockStripes[(key.hashCode() and Int.MAX_VALUE) % lockStripes.size]

    private val memoryCache: LruCache<String, Bitmap> = run {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        val cacheKb = (maxKb / 10).coerceIn(4096, 20480)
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
    ) {
        val previousJob = imageView.getTag(R.id.vod_tag_image_job) as? Job
        previousJob?.cancel()
        imageView.setTag(R.id.vod_tag_image_job, null)

        if (url.isBlank()) {
            imageView.setTag(R.id.vod_tag_image_url, null)
            imageView.animate().cancel()
            imageView.alpha = 1f
            imageView.setImageDrawable(null)
            return
        }

        imageView.setTag(R.id.vod_tag_image_url, url)

        val memBitmap = memoryCache.get(url)
        if (memBitmap != null && !memBitmap.isRecycled) {
            imageView.animate().cancel()
            imageView.alpha = 1f
            imageView.setImageBitmap(memBitmap)
            return
        }

        imageView.animate().cancel()
        imageView.setImageDrawable(null)
        val job = scope.launch {
            val bitmap = posterSlots.withPermit {
                withContext(Dispatchers.IO) {
                    loadBitmapInternal(url, referer, targetWidthPx, targetHeightPx)
                }
            }
            if (imageView.getTag(R.id.vod_tag_image_url) == url && bitmap != null && !bitmap.isRecycled) {
                imageView.alpha = 0.25f
                imageView.setImageBitmap(bitmap)
                imageView.animate().alpha(1f).setDuration(120L).start()
            }
        }
        imageView.setTag(R.id.vod_tag_image_job, job)
    }

    private fun loadBitmapInternal(
        url: String,
        referer: String?,
        reqWidth: Int,
        reqHeight: Int,
    ): Bitmap? {
        memoryCache.get(url)?.takeIf { !it.isRecycled }?.let { return it }

        val key = sha256(url)
        val lock = lockFor(key)
        return synchronized(lock) {
            memoryCache.get(url)?.takeIf { !it.isRecycled }?.let { return@synchronized it }

            val file = File(diskFolder, key)
            val diskBytes = if (file.isFile && file.length() > 0L) {
                val now = System.currentTimeMillis()
                if (now - file.lastModified() >= touchIntervalMs) {
                    runCatching { file.setLastModified(now) }
                    val sidecar = File(diskFolder, file.name + ".dh1")
                    if (sidecar.isFile) runCatching { sidecar.setLastModified(now) }
                }
                runCatching { file.readBytes() }.getOrNull()
            } else {
                null
            }
            if (diskBytes != null) {
                val cachedBitmap = decodeSampledBitmap(diskBytes, reqWidth, reqHeight)
                if (cachedBitmap != null) {
                    remember(url, file, cachedBitmap, false)
                    return@synchronized cachedBitmap
                }
                // 磁碟快取若為舊版寫入的損壞檔或錯誤頁，立即清除並重抓
                runCatching { file.delete() }
            }

            val fetched = runCatching { httpClient.fetchBytes(url, referer) }.getOrNull()
                ?: return@synchronized null
            val bitmap = decodeSampledBitmap(fetched, reqWidth, reqHeight) ?: return@synchronized null
            saveToDisk(file, fetched)
            remember(url, file, bitmap, true)
            bitmap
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
        synchronized(lock) {
            val file = File(diskFolder, key)
            val now = System.currentTimeMillis()
            if (file.isFile && file.length() > 0L) {
                if (now - file.lastModified() >= touchIntervalMs) {
                    runCatching { file.setLastModified(now) }
                }
                return
            }
            val fetched = runCatching { httpClient.fetchBytes(url, referer) }.getOrNull() ?: return
            if (!isDecodableImageBounds(fetched)) return
            saveToDisk(file, fetched)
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

    private fun pruneDiskCache() {
        val now = System.currentTimeMillis()
        val allFiles = diskFolder.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") } ?: return
        val mainNames = HashSet<String>()
        val mainFiles = ArrayList<File>(allFiles.size)
        val sidecars = ArrayList<File>()
        for (f in allFiles) {
            if (f.name.endsWith(".dh1")) {
                sidecars.add(f)
            } else {
                mainNames.add(f.name)
                mainFiles.add(f)
            }
        }
        // 清理失去主圖的孤兒 .dh1 sidecar
        for (sc in sidecars) {
            val baseName = sc.name.removeSuffix(".dh1")
            if (baseName !in mainNames) sc.delete()
        }
        var total = 0L
        mainFiles.sortedByDescending { it.lastModified() }.forEach { f ->
            val age = (now - f.lastModified()).coerceAtLeast(0L)
            val sidecar = File(diskFolder, f.name + ".dh1")
            if (age > maxDiskAgeMs) {
                f.delete()
                if (sidecar.isFile) sidecar.delete()
            } else {
                total += f.length() + if (sidecar.isFile) sidecar.length() else 0L
                if (total > maxDiskBytes) {
                    f.delete()
                    if (sidecar.isFile) sidecar.delete()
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
