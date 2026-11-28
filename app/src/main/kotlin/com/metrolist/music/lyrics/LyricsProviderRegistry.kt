/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.lyrics

// MusixmatchLyricsProvider is deliberately absent: Musixmatch no longer issues working guest
// tokens to its desktop API, so the provider can only fail. The file and its guards are kept so
// it can be registered again in one line if that ever changes. Rows it already wrote are removed
// by MIGRATION_40_41.
object LyricsProviderRegistry {
    private val providerMap = mapOf(
        "BetterLyrics" to BetterLyricsProvider,
        "Paxsenix" to PaxsenixLyricsProvider,
        "LrcLib" to LrcLibLyricsProvider,
        "KuGou" to KuGouLyricsProvider,
        "LyricsPlus" to LyricsPlusProvider,
        "Zemer" to ZemerLyricsProvider,
        "YouTubeSubtitle" to YouTubeSubtitleLyricsProvider,
        "YouTube" to YouTubeLyricsProvider,
    )

    val providerNames = providerMap.keys.toList()

    fun getProviderByName(name: String): LyricsProvider? = providerMap[name]

    fun getProviderName(provider: LyricsProvider): String? =
        providerMap.entries.find { it.value == provider }?.key

    fun deserializeProviderOrder(orderString: String): List<String> {
        if (orderString.isBlank()) {
            return getDefaultProviderOrder()
        }
        val saved = orderString.split(",").map { it.trim() }.filter { it in providerNames }
        // The settings screen always saves the full list, so a lone "Paxsenix" can only be the
        // value an earlier version of migrateRemovedProviders wrote on fresh installs. Honouring
        // it put Paxsenix ahead of every default provider.
        if (saved == listOf(PAXSENIX)) {
            return getDefaultProviderOrder()
        }
        return saved + getDefaultProviderOrder().filter { it !in saved }
    }

    /**
     * Removes the retired SimpMusic provider from a saved order and adds Paxsenix, its
     * replacement, at the end. Returns null when [orderString] needs no change. A blank order
     * means "use the defaults" and is left blank.
     */
    fun migrateRemovedProviders(orderString: String): String? {
        if (orderString.isBlank()) return null
        if (!orderString.contains(SIMPMUSIC) && orderString.contains(PAXSENIX)) return null

        val order = orderString.split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() && it != SIMPMUSIC }
            .toMutableList()
        if (PAXSENIX !in order) order.add(PAXSENIX)
        return order.joinToString(",")
    }

    private const val PAXSENIX = "Paxsenix"
    private const val SIMPMUSIC = "SimpMusic"

    fun serializeProviderOrder(providers: List<String>): String {
        return providers.filter { it in providerNames }.joinToString(",")
    }

    fun getDefaultProviderOrder(): List<String> = listOf(
        "BetterLyrics",
        "LrcLib",
        "KuGou",
        "Paxsenix",
        "LyricsPlus",
        "Zemer",
        "YouTubeSubtitle",
        "YouTube",
    )

    fun getOrderedProviders(orderString: String): List<LyricsProvider> {
        val order = deserializeProviderOrder(orderString)
        return order.mapNotNull { getProviderByName(it) }
    }
}
