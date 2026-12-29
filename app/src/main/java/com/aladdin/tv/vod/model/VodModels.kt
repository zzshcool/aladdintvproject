package com.aladdin.tv.vod.model

enum class VodUiMode(val id: String) {
    AUTO("auto"),
    TV("tv"),
    PHONE("phone");

    companion object {
        fun fromId(id: String?): VodUiMode = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

enum class VodThemeMode(val id: String) {
    DARK("dark"),
    LIGHT("light"),
    SYSTEM("system");

    companion object {
        fun fromId(id: String?): VodThemeMode = entries.firstOrNull { it.id == id } ?: DARK
    }
}

enum class VodSite(
    val id: String,
    val displayName: String,
    val shortName: String,
    val baseUrl: String,
    val primaryHost: String,
    val badgeColorHex: String,
    val supportsSearch: Boolean = true,
    val isMacCmsApi: Boolean = false,
) {
    TW_DRAMAQ(
        id = "tw_dramaq",
        displayName = "DramaQ.io",
        shortName = "DQ.io",
        baseUrl = "https://tw.dramaq.io",
        primaryHost = "tw.dramaq.io",
        badgeColorHex = "#E5A93C",
    ),
    DRAMASQ_NET(
        id = "dramasq_net",
        displayName = "DramasQ.tw",
        shortName = "DSQ.tw",
        baseUrl = "https://dramasq.net.tw",
        primaryHost = "dramasq.net.tw",
        badgeColorHex = "#F59E0B",
    ),
    DRAMASQ_IO(
        id = "dramasq_io",
        displayName = "DramasQ.io",
        shortName = "DSQ.io",
        baseUrl = "https://dramasq.io",
        primaryHost = "dramasq.io",
        badgeColorHex = "#2DD4BF",
    ),
    GIMY_TV(
        id = "gimy_tv",
        displayName = "GimyTV",
        shortName = "Gimy",
        baseUrl = "https://gimytw.cc",
        primaryHost = "gimytw.cc",
        badgeColorHex = "#34D399",
    ),
    AIGM_TV(
        id = "aigm_tv",
        displayName = "愛劇迷",
        shortName = "愛劇迷",
        baseUrl = "https://aigm.tv",
        primaryHost = "aigm.tv",
        badgeColorHex = "#60A5FA",
        supportsSearch = false, // 站方搜尋頁設有 Cloudflare 驗證，僅供分類瀏覽與播放
    ),
    DRAMASQ_TR(
        id = "dramasq_tr",
        displayName = "DramasQ.tr",
        shortName = "DSQ.tr",
        baseUrl = "https://dramasq.com.tr",
        primaryHost = "dramasq.com.tr",
        badgeColorHex = "#38BDF8",
    ),
    DRAMAQ_XYZ(
        id = "dramaq_xyz",
        displayName = "DramaQ.xyz",
        shortName = "DQ.xyz",
        baseUrl = "https://dramaq.xyz",
        primaryHost = "dramaq.xyz",
        badgeColorHex = "#FB7185",
    ),
    CHINAQ_NET(
        id = "chinaq_net",
        displayName = "ChinaQ",
        shortName = "ChinaQ",
        baseUrl = "https://chinaq.net",
        primaryHost = "chinaq.net",
        badgeColorHex = "#A78BFA",
    ),
    // 新增繁體網頁站
    GIMY_AI_TW(
        id = "gimy_ai_tw",
        displayName = "GimyAI",
        shortName = "GimyAI",
        baseUrl = "https://gimyai.tw",
        primaryHost = "gimyai.tw",
        badgeColorHex = "#10B981",
        supportsSearch = false, // 搜尋表單結構另行確認，先供分類瀏覽與播放
    ),
    XIAOYA_777(
        id = "xiaoya_777",
        displayName = "小鴨影音",
        shortName = "小鴨",
        baseUrl = "https://777tv.ai",
        primaryHost = "777tv.ai",
        badgeColorHex = "#FBBF24",
    ),
    // 新增 MacCMS JSON API 資源站（直連 .m3u8 原生 ExoPlayer 硬解，共用 MacCmsApiParser）
    SUONI_API(
        id = "suoni_api",
        displayName = "索尼資源",
        shortName = "索尼",
        baseUrl = "https://suoniapi.com",
        primaryHost = "suoniapi.com",
        badgeColorHex = "#22D3EE",
        isMacCmsApi = true,
    ),
    LZI_API(
        id = "lzi_api",
        displayName = "量子資源",
        shortName = "量子",
        baseUrl = "https://cj.lziapi.com",
        primaryHost = "cj.lziapi.com",
        badgeColorHex = "#818CF8",
        isMacCmsApi = true,
    ),
    BFZY_API(
        id = "bfzy_api",
        displayName = "暴風資源",
        shortName = "暴風",
        baseUrl = "https://bfzyapi.com",
        primaryHost = "bfzyapi.com",
        badgeColorHex = "#FB923C",
        isMacCmsApi = true,
    ),
    FFZY_API(
        id = "ffzy_api",
        displayName = "非凡資源",
        shortName = "非凡",
        baseUrl = "https://cj.ffzyapi.com",
        primaryHost = "cj.ffzyapi.com",
        badgeColorHex = "#4ADE80",
        isMacCmsApi = true,
    ),
    GUANGSU_API(
        id = "guangsu_api",
        displayName = "光速資源",
        shortName = "光速",
        baseUrl = "https://api.guangsuapi.com",
        primaryHost = "api.guangsuapi.com",
        badgeColorHex = "#FACC15",
        isMacCmsApi = true,
    ),
    JSZY_API(
        id = "jszy_api",
        displayName = "極速資源",
        shortName = "極速",
        baseUrl = "https://jszyapi.com",
        primaryHost = "jszyapi.com",
        badgeColorHex = "#2DD4BF",
        isMacCmsApi = true,
    ),
    WUJIN_API(
        id = "wujin_api",
        displayName = "無盡資源",
        shortName = "無盡",
        baseUrl = "https://api.wujinapi.com",
        primaryHost = "api.wujinapi.com",
        badgeColorHex = "#C084FC",
        supportsSearch = false, // 實測該站 API 忽略 wd 參數並回傳最新列表，僅供分類瀏覽與播放
        isMacCmsApi = true,
    ),
    MDZY_API(
        id = "mdzy_api",
        displayName = "魔都資源",
        shortName = "魔都",
        baseUrl = "https://www.mdzyapi.com",
        primaryHost = "www.mdzyapi.com",
        badgeColorHex = "#F472B6",
        isMacCmsApi = true,
    ),
    HONGNIU_API(
        id = "hongniu_api",
        displayName = "紅牛資源",
        shortName = "紅牛",
        baseUrl = "https://www.hongniuzy2.com",
        primaryHost = "www.hongniuzy2.com",
        badgeColorHex = "#F87171",
        isMacCmsApi = true,
    ),
    IKUN_API(
        id = "ikun_api",
        displayName = "iKun資源",
        shortName = "iKun",
        baseUrl = "https://ikunzyapi.com",
        primaryHost = "ikunzyapi.com",
        badgeColorHex = "#93C5FD",
        isMacCmsApi = true,
    );

    companion object {
        fun fromId(id: String): VodSite? = entries.firstOrNull { it.id == id }
    }
}

enum class VodMainSection(
    val id: String,
    val label: String,
) {
    DRAMA("drama", "戲劇"),
    MOVIE("movie", "電影"),
    VARIETY("variety", "綜藝"),
    ANIME("anime", "動畫"),
}

enum class VodCategory(
    val id: String,
    val label: String,
    val shortLabel: String,
    val section: VodMainSection,
) {
    TW_DRAMA("tw_drama", "台灣戲劇", "台灣", VodMainSection.DRAMA),
    KR_DRAMA("kr_drama", "韓國戲劇", "韓國", VodMainSection.DRAMA),
    JP_DRAMA("jp_drama", "日本戲劇", "日本", VodMainSection.DRAMA),
    ALL_MOVIE("all_movie", "全部電影", "全部", VodMainSection.MOVIE),
    TW_MOVIE("tw_movie", "台灣電影", "台灣", VodMainSection.MOVIE),
    JP_KR_MOVIE("jp_kr_movie", "日韓電影", "日韓", VodMainSection.MOVIE),
    WESTERN_MOVIE("western_movie", "歐美電影", "歐美", VodMainSection.MOVIE),
    TW_VARIETY("tw_variety", "台灣綜藝", "台灣", VodMainSection.VARIETY),
    KR_VARIETY("kr_variety", "韓國綜藝", "韓國", VodMainSection.VARIETY),
    JP_VARIETY("jp_variety", "日本綜藝", "日本", VodMainSection.VARIETY),
    ALL_VARIETY("all_variety", "綜合綜藝", "綜合", VodMainSection.VARIETY),
    JP_ANIME("jp_anime", "日本動畫", "日本", VodMainSection.ANIME),
    ALL_ANIME("all_anime", "全部動畫", "全部", VodMainSection.ANIME),
}

data class VodItem(
    val site: VodSite,
    val title: String,
    val detailUrl: String,
    val posterUrl: String = "",
    val remark: String = "",
    val regionTag: String = "",
    val year: String = "",
    val alternateSources: List<VodItem> = emptyList(),
    val stats: VodStats = VodStats(),
    val aliases: List<String> = emptyList(),
    // 系列單元合輯（如戲說台灣）保存各單元的原始名稱與其同單元備援，避免翻頁展平時遺失主單元副標
    val seriesMembers: List<VodItem> = emptyList(),
) {
    val totalSiteCount: Int
        get() = if (alternateSources.isEmpty()) 1 else alternateSources.mapTo(mutableSetOf(site)) { it.site }.size
}

data class VodCatalogPage(
    val items: List<VodItem>,
    val nextPageUrls: List<Pair<VodSite, String>> = emptyList(),
    val failedSites: List<VodSite> = emptyList(),
)

data class VodEpisode(
    val title: String,
    val playUrl: String,
    val orderNumber: Long,
    val sid: String = "",
)

data class VodSourceLine(
    val name: String,
    val sid: String,
    val episodes: List<VodEpisode>,
)

data class VodDetail(
    val site: VodSite,
    val title: String,
    val detailUrl: String,
    val posterUrl: String,
    val remark: String,
    val synopsis: String,
    val sourceLines: List<VodSourceLine>,
)

data class VodPlaySource(
    val id: String,
    val label: String,
    val playUrl: String,
    val cookieSid: String = "",
    val directStreamUrl: String = "",
)

data class VodWatchHistoryItem(
    val siteId: String,
    val showTitle: String,
    val detailUrl: String,
    val posterUrl: String,
    val episodeTitle: String,
    val playUrl: String,
    val sourceName: String,
    val cookieSid: String,
    val updatedAt: Long,
    val positionSec: Int = 0,
    val durationSec: Int = 0,
    val alternateSources: List<VodItem> = emptyList(),
) {
    val progressPercent: Int
        get() = if (durationSec > 0 && positionSec > 0) {
            ((positionSec * 100L) / durationSec).toInt().coerceIn(0, 100)
        } else {
            0
        }
}

data class VodFavoriteItem(
    val siteId: String,
    val showTitle: String,
    val detailUrl: String,
    val posterUrl: String,
    val remark: String,
    val savedAt: Long,
    val alternateSources: List<VodItem> = emptyList(),
)

enum class VodCacheProfile(
    val id: String,
    val label: String,
    val summary: String,
    val posterBytes: Long,
    val pageBytes: Long,
    val retentionDays: Long,
    val indexLimit: Int,
) {
    COMPACT(
        id = "compact",
        label = "精簡",
        summary = "精簡（海報 150 MB／頁面 50 MB／14 天）",
        posterBytes = 150L * 1024 * 1024,
        pageBytes = 50L * 1024 * 1024,
        retentionDays = 14L,
        indexLimit = 2048,
    ),
    STANDARD(
        id = "standard",
        label = "標準",
        summary = "標準（海報 300 MB／頁面 100 MB／30 天）",
        posterBytes = 300L * 1024 * 1024,
        pageBytes = 100L * 1024 * 1024,
        retentionDays = 30L,
        indexLimit = 4096,
    ),
    LARGE(
        id = "large",
        label = "大容量",
        summary = "大容量（海報 500 MB／頁面 150 MB／30 天）",
        posterBytes = 500L * 1024 * 1024,
        pageBytes = 150L * 1024 * 1024,
        retentionDays = 30L,
        indexLimit = 6144,
    );

    companion object {
        fun fromId(id: String?): VodCacheProfile =
            entries.firstOrNull { it.id == id } ?: STANDARD
    }
}

enum class VodCacheTtlMode(
    val id: String,
    val label: String,
    val summary: String,
    val ttlMs: Long,
) {
    FAST("fast", "較即時（30 分鐘）", "較即時（片單快取 30 分鐘有效）", 30L * 60L * 1000L),
    STANDARD("standard", "標準（1 小時）", "標準（片單快取 1 小時有效）", 60L * 60L * 1000L),
    SAVE_DATA("save_data", "省流量（4 小時）", "省流量（片單快取 4 小時有效）", 240L * 60L * 1000L);

    companion object {
        fun fromId(id: String?): VodCacheTtlMode =
            entries.firstOrNull { it.id == id } ?: STANDARD
    }
}
