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
