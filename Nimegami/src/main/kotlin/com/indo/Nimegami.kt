
package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import org.jsoup.nodes.Document
import java.net.URLEncoder

class Nimegami : MainAPI() {

    override var mainUrl = "https://nimegami.id"
    override var name = "Nimegami"
    override val hasMainPage = true
    override var lang = "id"
    override val hasDownloadSupport = true

    override val supportedTypes = setOf(
        TvType.Anime,
        TvType.AnimeMovie,
        TvType.OVA
    )

    // KATALOG
    override val mainPage = mainPageOf(
    "$mainUrl/anime/?sort=updated" to "Terbaru",
    "$mainUrl/anime/" to "Anime",
    "$mainUrl/movie/" to "Movie"
)

    // IMAGE
    private fun getImage(element: Element): String? {
        val image = element.selectFirst("img") ?: return null

        val raw = image.attr("data-src")
            .ifBlank { image.attr("data-lazy-src") }
            .ifBlank { image.attr("data-original") }
            .ifBlank { image.attr("src") }

        return fixUrlNull(raw)
    }

    // PARSE ANIME CARD
    private fun Element.toAnimeResult(): AnimeSearchResponse? {

        val link = if (tagName() == "a") {
            this
        } else {
            selectFirst("a[href]") ?: return null
        }

        val href = fixUrlNull(link.attr("href")) ?: return null

        if (!href.startsWith(mainUrl)) return null

        val path = href.removePrefix(mainUrl)
            .substringBefore("?")
            .trim('/')

        if (path.isBlank()) return null

        val excluded = listOf(
            "anime",
            "movie",
            "genre",
            "category",
            "bookmark",
            "login",
            "register",
            "search",
            "about",
            "contact",
            "privacy-policy",
            "terms"
        )

        if (path.lowercase() in excluded) return null

        val image = link.selectFirst("img")
            ?: link.parent()?.selectFirst("img")
            ?: link.parent()?.parent()?.selectFirst("img")

        val title = image?.attr("alt")?.trim()
            .orEmpty()
            .ifBlank { link.attr("title").trim() }
            .ifBlank { link.text().trim() }

        if (title.length < 2) return null

        val rawImage = image?.let {
            it.attr("data-src")
                .ifBlank { it.attr("data-lazy-src") }
                .ifBlank { it.attr("data-original") }
                .ifBlank { it.attr("src") }
        }.orEmpty()

        val poster = fixUrlNull(rawImage)

        return newAnimeSearchResponse(
            title,
            href,
            TvType.Anime
        ) {
            this.posterUrl = poster
        }
    }

    // PARSE ALL CARDS
    
private fun parseAnimeCards(doc: Document): List<SearchResponse> {

    val results = mutableListOf<SearchResponse>()

    doc.select("article.anime-card > a.poster-link").forEach { link ->

        val href = fixUrlNull(link.attr("href"))
            ?: return@forEach

        if (!href.startsWith("$mainUrl/")) return@forEach

        val image = link.selectFirst("img")

        val title = image?.attr("alt")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: link.attr("aria-label")
                .removePrefix("Lihat ")
                .trim()

        if (title.isBlank()) return@forEach

        val posterRaw = image?.let {
            it.attr("srcset")
                .substringBefore(",")
                .substringBefore(" ")
                .ifBlank { it.attr("src") }
                .ifBlank { it.attr("data-src") }
        }.orEmpty()

        val poster = fixUrlNull(posterRaw)

        results.add(
            newAnimeSearchResponse(
                title,
                href,
                TvType.Anime
            ) {
                this.posterUrl = poster
            }
        )
    }

    return results.distinctBy { it.url }
}


    // HOME / CATALOG
    

override suspend fun getMainPage(
    page: Int,
    request: MainPageRequest
): HomePageResponse {

    val targetUrl = when {
        request.data.contains("/movie/") ->
            "$mainUrl/movie/?page=$page"

        else ->
            "$mainUrl/anime/?sort=updated&page=$page"
    }

    val response = app.get(
        targetUrl,
        headers = mapOf(
            "Accept" to "text/html,application/xhtml+xml",
            "Accept-Encoding" to "identity",
            "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36",
            "Referer" to "$mainUrl/"
        )
    )

    val doc = response.document
    val results = parseAnimeCards(doc)

    val hasNext = doc.selectFirst(
        "a.page-arrow[aria-label=Halaman berikutnya]"
    ) != null

    return newHomePageResponse(
        list = listOf(
            HomePageList(request.name, results)
        ),
        hasNext = hasNext
    )
}



    // SEARCH
    override suspend fun search(
        query: String
    ): List<SearchResponse> {

        val encoded = URLEncoder.encode(query, "UTF-8")

        val urls = listOf(
            "$mainUrl/anime/?q=$encoded",
            "$mainUrl/?q=$encoded"
        )

        for (url in urls) {

            val doc = app.get(url).document
            val results = parseAnimeCards(doc)

            if (results.isNotEmpty()) {
                return results
            }
        }

        return emptyList()
    }

    // DETAIL ANIME
    override suspend fun load(url: String): LoadResponse {

        val doc = app.get(url).document

        val title = doc.selectFirst("h1")
            ?.text()
            ?.trim()
            ?.replace(
                Regex("^Nonton\\s+", RegexOption.IGNORE_CASE),
                ""
            )
            ?.replace(
                Regex("\\s+Episode\\s+\\d+.*$", RegexOption.IGNORE_CASE),
                ""
            )
            ?.takeIf { it.isNotBlank() }
            ?: "Nimegami"

        val poster = doc.selectFirst(
            "meta[property=og:image]"
        )?.attr("content")
            ?.let { fixUrlNull(it) }
            ?: doc.selectFirst("img[alt]")
                ?.let { getImage(it) }

        val plot = doc.selectFirst(
            ".sinopsis, .description, .entry-content, [class*=synopsis]"
        )?.text()?.trim()

        val tags = doc.select(
            "a[href*=genre], a[href*=category], .genres a, .tags a"
        )
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()

        // EPISODES
        val episodes = mutableListOf<Episode>()
        val seenEpisodes = mutableSetOf<Int>()

        doc.select("a[href]").forEach { element ->

            val text = element.text().trim()

            val number = text.toIntOrNull()
                ?: return@forEach

            if (number <= 0 || !seenEpisodes.add(number)) {
                return@forEach
            }

            val episodeUrl = fixUrlNull(
                element.attr("href")
            ) ?: return@forEach

            if (!episodeUrl.startsWith(mainUrl)) {
                return@forEach
            }

            episodes.add(
                newEpisode(episodeUrl) {
                    name = "Episode $number"
                    episode = number
                }
            )
        }

        val sortedEpisodes = episodes.sortedBy {
            it.episode ?: 0
        }

        // MOVIE DETECTION
        val pageText = doc.text()

        val isMovie = pageText.contains(
            Regex("MOVIE", RegexOption.IGNORE_CASE)
        ) && !pageText.contains(
            Regex("TV SERIES", RegexOption.IGNORE_CASE)
        )

        if (isMovie && sortedEpisodes.isEmpty()) {

            return newMovieLoadResponse(
                title,
                url,
                TvType.AnimeMovie,
                url
            ) {
                this.posterUrl = poster
                this.plot = plot
                this.tags = tags
            }
        }

        return newAnimeLoadResponse(
            title,
            url,
            TvType.Anime
        ) {
            this.posterUrl = poster
            this.plot = plot
            this.tags = tags

            addEpisodes(
                DubStatus.Subbed,
                sortedEpisodes
            )
        }
    }

    // VIDEO LINKS
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {

        val doc = app.get(data).document

        val candidates = linkedSetOf<String>()

        // IFRAME
        doc.select("iframe[src], iframe[data-src]").forEach {

            val link = it.attr("src")
                .ifBlank { it.attr("data-src") }

            fixUrlNull(link)?.let {
                candidates.add(it)
            }
        }

        // VIDEO SOURCE
        doc.select("video source[src], video[src]").forEach {

            fixUrlNull(it.attr("src"))?.let {
                candidates.add(it)
            }
        }

        // PLAYER DATA
        doc.select("[data-src], [data-url]").forEach {

            val link = it.attr("data-src")
                .ifBlank { it.attr("data-url") }

            fixUrlNull(link)?.let {
                candidates.add(it)
            }
        }

        if (candidates.isEmpty()) return false

        var found = false

        for (link in candidates) {

            try {
                val loaded = loadExtractor(
                    link,
                    data,
                    subtitleCallback,
                    callback
                )

                if (loaded) found = true

            } catch (_: Exception) {
                continue
            }
        }

        return found
    }
}
