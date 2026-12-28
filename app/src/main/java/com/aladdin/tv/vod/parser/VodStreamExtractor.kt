package com.aladdin.tv.vod.parser

import android.util.Base64
import com.aladdin.tv.vod.model.VodPlaySource
import com.aladdin.tv.vod.model.VodSite
import com.aladdin.tv.vod.network.VodHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.net.URLDecoder

data class VodExtractedStream(
    val streamUrl: String,
    val referer: String = "",
    val cookie: String = "",
    val userAgent: String = VodHttpClient.USER_AGENT,
)

/**
 * 輕量直連串流提取器：
 * - 針對實測可直接拉取 .m3u8/.mp4 的 7 大站點，跳過 WebView 直接取得串流與必帶 Referer/Cookie 交給 ExoPlayer 硬解
 * - 若站點採前端動態 JS 解密（tw.dramaq.io）或暫時抓不到明文串流，回傳 null 交由背景 WebView 嗅探或劇院模式保底
 */
object VodStreamExtractor {

    private val playerAaaaRegex = Regex(
        """var\s+player_aaaa\s*=\s*(\{[\s\S]*?\})\s*(?:;|</script>)""",
        RegexOption.IGNORE_CASE,
    )
    private val directM3u8Regex = Regex(
        """https?://[^\s"'<>\\]+\.m3u8(?:\?[^\s"'<>\\]*)?""",
        RegexOption.IGNORE_CASE,
    )
    private val gimyWatchIframeRegex = Regex(
        """<iframe\b[^>]*src\s*=\s*["']([^"']*/_watch/[^"']+)["']""",
        RegexOption.IGNORE_CASE,
    )
    private val blockedSniffKeywords = listOf(
        "doubleclick",
        "googlesyndication",
        "googleadservices",
        "popads",
        "exoclick",
        "adsterra",
        "histats",
        "favicon",
        "preview",
        "poster",
    )

    fun isProbableMediaStreamUrl(rawUrl: String): Boolean {
        val lower = rawUrl.trim().lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        if (blockedSniffKeywords.any { lower.contains(it) }) return false
        val path = lower.substringBefore('?').substringBefore('#')
        if (path.endsWith(".m3u8") || path.endsWith(".mp4") || path.endsWith(".mpd")) {
            return true
        }
        // 部分 CDN 將 m3u8 放在路徑中段或 query 參數（排除 .ts/.key/.js/.css/.jpg/.png）
        if (lower.contains(".m3u8") &&
            !path.endsWith(".js") &&
            !path.endsWith(".css") &&
            !path.endsWith(".png") &&
            !path.endsWith(".jpg") &&
            !path.endsWith(".jpeg") &&
            !path.endsWith(".webp") &&
            !path.endsWith(".html")
        ) {
            return true
        }
        return false
    }

    suspend fun extractDirectStream(
        httpClient: VodHttpClient,
        site: VodSite,
        source: VodPlaySource,
    ): VodExtractedStream? = withContext(Dispatchers.IO) {
        // 1. MacCMS API / dramasq.io / dramaq.xyz 等已取得直連串流的片源直接走原生硬解
        if (source.directStreamUrl.isNotBlank() && isProbableMediaStreamUrl(source.directStreamUrl)) {
            val streamUrl = source.directStreamUrl.trim()
            val referer = if (site.isMacCmsApi || source.playUrl.substringBefore('#') == streamUrl) {
                ""
            } else {
                source.playUrl.substringBefore('#')
            }
            return@withContext VodExtractedStream(
                streamUrl = streamUrl,
                referer = referer,
            )
        }

        when (site) {
            VodSite.DRAMASQ_NET, VodSite.DRAMASQ_TR, VodSite.CHINAQ_NET -> {
                extractMacCmsStream(httpClient, source, sendSidCookie = true)
            }

            VodSite.AIGM_TV, VodSite.GIMY_AI_TW, VodSite.XIAOYA_777 -> {
                extractMacCmsStream(httpClient, source, sendSidCookie = false)
            }

            VodSite.GIMY_TV -> {
                extractGimyStream(httpClient, source)
            }

            // tw.dramaq.io 採前端 JS 動態解密取流；dramasq.io / dramaq.xyz 若未取得 directStreamUrl 則交由 WebView 嗅探保底；
            // MacCMS JSON API 站點已直接提供 directStreamUrl，此處僅作保險 fallback
            VodSite.TW_DRAMAQ, VodSite.DRAMASQ_IO, VodSite.DRAMAQ_XYZ -> null
            else -> null
        }
    }

    private suspend fun extractMacCmsStream(
        httpClient: VodHttpClient,
        source: VodPlaySource,
        sendSidCookie: Boolean = true,
    ): VodExtractedStream? {
        val cleanPlayUrl = source.playUrl.substringBefore('#')
        val cookieHeader = if (sendSidCookie) {
            val sid = source.cookieSid.ifBlank { "1" }
            "sid=$sid"
        } else {
            null
        }
        val html = try {
            httpClient.fetchHtmlCancellable(cleanPlayUrl, forceRefresh = false, cookieHeader = cookieHeader)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }

        val match = playerAaaaRegex.find(html)
        if (match != null) {
            val obj = runCatching { JSONObject(match.groupValues[1]) }.getOrNull()
            if (obj != null) {
                val rawUrl = obj.optString("url", "").trim()
                val encrypt = obj.optInt("encrypt", 0)
                val decoded = decodeMacCmsUrl(rawUrl, encrypt)
                if (!decoded.isNullOrBlank() && isProbableMediaStreamUrl(decoded)) {
                    return VodExtractedStream(
                        streamUrl = decoded,
                        referer = cleanPlayUrl,
                        cookie = cookieHeader.orEmpty(),
                    )
                }
            }
        }

        val unescaped = html.replace("\\/", "/")
        val m3u8 = directM3u8Regex.find(unescaped)?.value
        if (!m3u8.isNullOrBlank()) {
            return VodExtractedStream(
                streamUrl = m3u8,
                referer = cleanPlayUrl,
                cookie = cookieHeader.orEmpty(),
            )
        }
        return null
    }

    private fun decodeMacCmsUrl(rawUrl: String, encrypt: Int): String? {
        if (rawUrl.isBlank()) return null
        return runCatching {
            when (encrypt) {
                1 -> URLDecoder.decode(rawUrl, "UTF-8")
                2 -> {
                    val b64 = String(Base64.decode(rawUrl, Base64.DEFAULT), Charsets.UTF_8)
                    URLDecoder.decode(b64, "UTF-8")
                }

                else -> rawUrl.replace("\\/", "/")
            }.trim()
        }.getOrNull()
    }

    private suspend fun extractGimyStream(
        httpClient: VodHttpClient,
        source: VodPlaySource,
    ): VodExtractedStream? {
        val playUrl = source.playUrl.substringBefore('#')
        val playHtml = try {
            httpClient.fetchHtmlCancellable(playUrl, forceRefresh = false)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        val base = playUrl.toHttpUrlOrNull() ?: return null
        val iframeRaw = gimyWatchIframeRegex.find(playHtml)?.groupValues?.get(1) ?: return null
        val watchUrl = base.resolve(iframeRaw.replace("&amp;", "&"))?.toString() ?: return null

        val watchHtml = try {
            httpClient.fetchHtmlCancellable(watchUrl, forceRefresh = false)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }

        val unescaped = watchHtml.replace("\\/", "/")
        val m3u8 = directM3u8Regex.find(unescaped)?.value ?: return null
        // 實測 gimytv.io 的影片 CDN 必帶 watchUrl 作為 Referer，否則分片會逾時
        return VodExtractedStream(
            streamUrl = m3u8,
            referer = watchUrl,
        )
    }
}
