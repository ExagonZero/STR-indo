package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.net.URLEncoder

class Rebahin : MainAPI() {
    override var mainUrl = "https://rebahinxxi3.website"
    override var name = "Rebahin"
    override val hasMainPage = true
    override var lang = "id"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    override val mainPage = mainPageOf(
        "" to "Home",
        "movies" to "Movies",
        "tv" to "TV Series"
    )

    
override suspend fun getMainPage(
    page: Int,
    request: MainPageRequest
): HomePageResponse {

    val base = if (request.data.isBlank()) {
        mainUrl
    } else {
        "$mainUrl/${request.data.trim('/')}"
    }

    val targetUrl = if (page <= 1) {
        base
    } else {
        "$base/page/$page"
    }

    return try {
        val response = app.get(
            targetUrl,
            referer = "$mainUrl/"
        )

        val doc = response.document
        val html = response.text

        println("========== REBAHIN DEBUG ==========")
        println("URL: $targetUrl")
        println("HTTP: ${response.code}")
        println("TITLE: ${doc.title()}")
        println("HTML LENGTH: ${html.length}")
        println("BODY: ${doc.body()?.text()?.take(1500)}")
        println("TOTAL LINKS: ${doc.select("a[href]").size}")

        doc.select("a[href]").take(30).forEach {
            println("LINK: ${it.attr("abs:href")} TITLE: ${it.text()}")
        }

        val items = parseHtmlCards(doc)

        println("FILM FOUND: ${items.size}")
        println("===================================")

        newHomePageResponse(
            request.name,
            items,
            hasNext = items.isNotEmpty()
        )

    } catch (e: Exception) {
        println("REBAHIN ERROR: ${e.message}")

        newHomePageResponse(
            request.name,
            emptyList(),
            hasNext = false
        )
    }
}


    private fun isNonContentUrl(href: String): Boolean {
        val lower = href.lowercase()
        return lower.contains("/page/") ||
            lower.contains("/genre/") ||
            lower.contains("/category/") ||
            lower.contains("/tag/") ||
            lower.contains("/year/") ||
            lower.contains("/country/") ||
            lower.endsWith("/movies/") ||
            lower.endsWith("/tv/") ||
            lower.endsWith("/series/")
    }

    private fun parseHtmlCards(doc: org.jsoup.nodes.Document): List<SearchResponse> {
        val candidates = doc.select(
            "article, .movie-item, .film-item, .item, .card, .ml-item"
        ).ifEmpty {
            doc.select("a[href*=/movies/], a[href*=/tv/], a[href*=/series/]")
        }

        val results = mutableListOf<SearchResponse>()
        val seenUrls = HashSet<String>()

        for (el in candidates) {
            val anchor = if (el.tagName() == "a") el else el.selectFirst("a[href]") ?: continue
            val href = anchor.attr("abs:href").ifBlank { fixUrl(anchor.attr("href")) }
            if (href.isBlank() || isNonContentUrl(href) || !seenUrls.add(href)) continue

            val img = el.selectFirst("img")
            val poster = img?.attr("data-src")?.ifBlank { null }
                ?: img?.attr("data-lazy-src")?.ifBlank { null }
                ?: img?.attr("data-original")?.ifBlank { null }
                ?: img?.attr("src")?.ifBlank { null }
                ?: anchor.attr("data-poster").ifBlank { null }

            val title = el.selectFirst("h2, h3, .title, .entry-title, .film-name")?.text()?.trim()?.ifBlank { null }
                ?: img?.attr("alt")?.trim()?.ifBlank { null }
                ?: anchor.attr("title").trim().ifBlank { null }
                ?: continue

            val isTv = href.contains("/tv/", ignoreCase = true) ||
                href.contains("/series/", ignoreCase = true)

            val item = if (isTv) {
                newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                    posterUrl = poster?.let { fixUrl(it) }
                }
            } else {
                newMovieSearchResponse(title, href, TvType.Movie) {
                    posterUrl = poster?.let { fixUrl(it) }
                }
            }
            results.add(item)
        }
        return results
    }

    override suspend fun search(query: String): List<SearchResponse> {
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val doc = app.get("$mainUrl/?s=$encoded", referer = "$mainUrl/").document
            parseHtmlCards(doc)
        } catch (e: Throwable) {
            println("RebahinHtml [search] ERR: ${e.message}")
            emptyList()
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val resp = app.get(url, referer = "$mainUrl/")
        val doc = resp.document

        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?.substringBefore(" - ")?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: throw ErrorLoadingException("Title not found")

        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")?.ifBlank { null }
            ?: doc.selectFirst("img")?.attr("src")?.ifBlank { null }
        val description = doc.selectFirst("meta[property=og:description]")?.attr("content")?.ifBlank { null }
        val year = doc.selectFirst(".year, .release, span:contains(20), span:contains(19)")
            ?.text()
            ?.let { Regex("""\b(19|20)\d{2}\b""").find(it)?.groupValues?.firstOrNull()?.toIntOrNull() }
        val tags = doc.select("a[href*=genre], a[href*=category]")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()

        val isTv = url.contains("/tv/", ignoreCase = true) || url.contains("/series/", ignoreCase = true)

        return if (isTv) {
            val episodes = doc.select("a[href*=/episode-], a[href*=eps], .ep-list a, .episodes a")
                .mapNotNull { a ->
                    val epUrl = a.attr("abs:href").ifBlank { fixUrl(a.attr("href")) }
                    if (epUrl.isBlank()) return@mapNotNull null
                    val text = a.text().trim()
                    val epNum = Regex("""(\d+)""").find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    newEpisode(epUrl) {
                        name = text.ifBlank { "Episode ${epNum ?: ""}".trim() }
                        episode = epNum
                    }
                }
                .distinctBy { it.data }

            newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                posterUrl = poster?.let { fixUrl(it) }
                plot = description
                this.tags = tags
                this.year = year
            }
        } else {
            newMovieLoadResponse(title, url, TvType.Movie, url) {
                posterUrl = poster?.let { fixUrl(it) }
                plot = description
                this.tags = tags
                this.year = year
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val resp = app.get(data, referer = "$mainUrl/")
        val doc = resp.document
        val html = resp.text.replace("\\\"", "\"")
        var found = false

        doc.select("iframe[src], source[src], video[src]").forEach { el ->
            val src = el.attr("abs:src").ifBlank { el.attr("src") }.trim()
            if (src.isNotBlank()) {
                val fixed = fixUrl(src)
                found = true
                loadExtractor(fixed, "$mainUrl/", subtitleCallback) { link ->
                    callback(link)
                }
                callback(
                    newExtractorLink(
                        source = name,
                        name = "$name Embed",
                        url = fixed
                    ) {
                        referer = "$mainUrl/"
                        quality = Qualities.Unknown.value
                    }
                )
            }
        }

        Regex(""""playbackUrl"\s*:\s*"([^"]+)"""").findAll(html).forEach { match ->
            val videoUrl = match.groupValues[1].replace("\\/", "/").trim()
            if (videoUrl.isNotBlank()) {
                found = true
                callback(
                    newExtractorLink(
                        source = name,
                        name = "$name Stream",
                        url = fixUrl(videoUrl)
                    ) {
                        referer = "$mainUrl/"
                        quality = Qualities.Unknown.value
                    }
                )
            }
        }
        return found
    }

    private fun fixUrl(url: String): String {
        val trimmed = url.trim()
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
        if (trimmed.startsWith("//")) return "https:$trimmed"
        return "$mainUrl/${trimmed.trimStart('/')}"
    }
}
