package com.lagradost.cloudstream3.animeproviders

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element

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

    override val mainPage = mainPageOf(
        "$mainUrl/" to "Terbaru",
        "$mainUrl/page/2/" to "Halaman 2",
        "$mainUrl/category/anime/" to "Anime",
        "$mainUrl/category/movie/" to "Movie"
    )

    private fun Element.toSearchResult(): AnimeSearchResponse? {
        val linkEl = selectFirst("a[href]") ?: return null
        val href = fixUrl(linkEl.attr("href"))
        val title = selectFirst(".entry-title, .title, h2, h3")?.text()?.trim()
            ?: linkEl.attr("title").trim()
        if (title.isBlank()) return null

        val imgEl = selectFirst("img")
        val poster = imgEl?.let {
            fixUrlNull(
                it.attr("data-src").ifBlank {
                    it.attr("data-lazy-src").ifBlank { it.attr("src") }
                }
            )
        }

        return newAnimeSearchResponse(title, href, TvType.Anime) {
            this.posterUrl = poster
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val targetUrl = if (page <= 1) {
            request.data
        } else {
            val base = request.data.trimEnd('/')
            if (base.contains("/page/")) {
                base.replace(Regex("/page/\\d+"), "/page/$page")
            } else {
                "$base/page/$page/"
            }
        }

        val doc = app.get(targetUrl).document
        val items = doc.select("article, .bs, .animpost, .post-item")
            .mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }

        return newHomePageResponse(
            list = listOf(HomePageList(request.name, items)),
            hasNext = items.isNotEmpty()
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val doc = app.get("$mainUrl/?s=${encodeQuery(query)}").document
        return doc.select("article, .bs, .animpost, .search-item")
            .mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }
    }

    override suspend fun load(url: String): LoadResponse {
        val doc = app.get(url).document

        val title = doc.selectFirst("h1.entry-title, .entry-title, h1")
            ?.text()
            ?.trim()
            ?: "Nimegami"

        val poster = doc.selectFirst(".thumb img, .poster img, article img")
            ?.let {
                fixUrlNull(
                    it.attr("data-src").ifBlank {
                        it.attr("data-lazy-src").ifBlank { it.attr("src") }
                    }
                )
            }

        val plot = doc.selectFirst(".sinopsis, .entry-content p, .desc")
            ?.text()
            ?.trim()

        val tags = doc.select(".genxed a, .genres a, a[rel='tag']")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()

        val episodes = doc.select(".eplister ul li a, .episodelist ul li a, .episode-list a")
            .mapNotNull { el ->
                val epUrl = fixUrlNull(el.attr("href")) ?: return@mapNotNull null
                val epText = el.text().trim()
                val epNum = Regex("""(?:Episode|Ep\.?|E)\s*(\d+)""", RegexOption.IGNORE_CASE)
                    .find(epText)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: Regex("""(\d+)""").find(epText)?.groupValues?.getOrNull(1)?.toIntOrNull()

                newEpisode(epUrl) {
                    name = epText.ifBlank { "Episode ${epNum ?: ""}".trim() }
                    episode = epNum
                }
            }
            .reversed()

        val type = when {
            tags.any { it.equals("Movie", ignoreCase = true) } -> TvType.AnimeMovie
            episodes.size <= 1 -> TvType.AnimeMovie
            else -> TvType.Anime
        }

        return if (type == TvType.AnimeMovie && episodes.size <= 1) {
            newMovieLoadResponse(title, url, TvType.AnimeMovie, episodes.firstOrNull()?.data ?: url) {
                this.posterUrl = poster
                this.plot = plot
                this.tags = tags
            }
        } else {
            newAnimeLoadResponse(title, url, TvType.Anime) {
                this.posterUrl = poster
                this.plot = plot
                this.tags = tags
                addEpisodes(DubStatus.Subbed, episodes)
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = app.get(data).document
        val candidates = mutableSetOf<String>()

        doc.select("iframe[src], video source[src], .mirror option[value], [data-src]").forEach { el ->
            val raw = el.attr("src")
                .ifBlank { el.attr("value") }
                .ifBlank { el.attr("data-src") }
            val fixed = fixUrlNull(raw)
            if (fixed != null && fixed.startsWith("http")) {
                candidates.add(fixed)
            }
        }

        if (candidates.isEmpty()) return false

        var found = false
        for (link in candidates) {
            val loaded = loadExtractor(link, data, subtitleCallback, callback)
            if (loaded) found = true
        }
        return found
    }

    private fun encodeQuery(q: String): String =
        java.net.URLEncoder.encode(q, "UTF-8")
}
