package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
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

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val base = if (request.data.isBlank()) mainUrl else "$mainUrl/${request.data.trim('/')}"
        val targetUrl = if (page <= 1) base else "$base/page/$page"

        val items = try {
            val doc = app.get(targetUrl, referer = "$mainUrl/").document
            parseHtmlCards(doc)
        } catch (e: Throwable) {
            println("RebahinHtml [${request.name}] ERR: ${e.javaClass.simpleName}: ${e.message}")
            emptyList()
        }

        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    private fun parseHtmlCards(doc: org.jsoup.nodes.Document): List<SearchResponse> {
        val candidates = doc.select(
            "article, .movie-item, .film-item, .item, .card, a[href*=/movies/], a[href*=/tv/]"
        )

        val results = mutableListOf<SearchResponse>()
        val seenUrls = HashSet<String>()

        for (el in candidates) {
            val anchor = if (el.tagName() == "a") el else el.selectFirst("a[href]") ?: continue
            val href = anchor.attr("abs:href").ifBlank { fixUrl(anchor.attr("href")) }
            if (href.isBlank() || !seenUrls.add(href)) continue

            val img = el.selectFirst("img")
            val poster = img?.attr("data-src")?.ifBlank { null }
                ?: img?.attr("data-lazy-src")?.ifBlank { null }
                ?: img?.attr("src")?.ifBlank { null }
                ?: anchor.attr("data-poster").ifBlank { null }

            val title = img?.attr("alt")?.trim()?.ifBlank { null }
                ?: el.selectFirst("h2, h3, .title, .entry-title")?.text()?.trim()?.ifBlank { null }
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
        val encoded = URLEncoder.encode(query, "UTF-8")
        val doc = app.get("$mainUrl/?s=$encoded", referer = "$mainUrl/").document
        return parseHtmlCards(doc)
    }

    override suspend fun load(url: String): LoadResponse {
        val resp = app.get(url, referer = "$mainUrl/")
        val doc = resp.document
        val html = resp.text

        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: throw ErrorLoadingException("Title not found")

        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")?.ifBlank { null }
            ?: doc.selectFirst("img")?.attr("src")?.ifBlank { null }
        val description = doc.selectFirst("meta[property=og:description]")?.attr("content")?.ifBlank { null }
        val year = Regex("""\b(19|20)\d{2}\b""").find(html)?.groupValues?.firstOrNull()?.toIntOrNull()
        val tags = doc.select("a[href*=genre], a[href*=category]")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()

        return if (url.contains("/tv/", ignoreCase = true)) {
            val episodes = doc.select("a[href*=/episode-], a[href*=eps]")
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
                found = true
                callback(
                    newExtractorLink(
                        source = name,
                        name = "$name Embed",
                        url = fixUrl(src)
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
