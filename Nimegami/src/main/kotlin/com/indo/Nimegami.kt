
package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import com.lagradost.nicehttp.Requests
import org.jsoup.nodes.Element
import org.jsoup.nodes.Document
import java.net.URLEncoder
import java.net.URL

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

    private val nimegamiHttp by lazy {
        Requests(
            baseClient = app.baseClient.newBuilder()
                .addNetworkInterceptor { chain ->
                    val request = chain.request()
                        .newBuilder()
                        .header("Accept-Encoding", "gzip")
                        .build()
                    chain.proceed(request)
                }
                .build(),
            defaultHeaders = app.defaultHeaders,
            defaultReferer = "$mainUrl/"
        )
    }

    override val mainPage = mainPageOf(
        "$mainUrl/anime/?sort=updated" to "Terbaru",
        "$mainUrl/anime/" to "Anime",
        "$mainUrl/movie/" to "Movie"
    )

    private fun getImage(element: Element): String? {
        val image = element.selectFirst("img") ?: return null

        val raw = image.attr("data-src")
            .ifBlank { image.attr("data-lazy-src") }
            .ifBlank { image.attr("data-original") }
            .ifBlank { image.attr("src") }

        return fixUrlNull(raw)
    }

    private fun Element.toAnimeResult(): AnimeSearchResponse? {
        val link = if (tagName() == "a") {
            this
        } else {
            selectFirst("a[href]") ?: return null
        }

        val href = fixUrlNull(link.attr("href")) ?: return null

        if (!href.startsWith("$mainUrl/")) return null

        val path = href.removePrefix(mainUrl)
            .substringBefore("?")
            .trim('/')

        if (path.isBlank()) return null

        val excluded = listOf(
            "anime", "movie", "genre", "category",
            "bookmark", "login", "register", "search",
            "about", "contact", "privacy-policy", "terms"
        )

        if (path.lowercase() in excluded) return null

        val image = link.selectFirst("img")
            ?: link.parent()?.selectFirst("img")
            ?: link.parent()?.parent()?.selectFirst("img")

        val title = image?.attr("alt")?.trim()
            .orEmpty()
            .ifBlank {
                link.attr("aria-label")
                    .removePrefix("Lihat ")
                    .trim()
            }
            .ifBlank { link.attr("title").trim() }
            .ifBlank { link.text().trim() }

        if (title.length < 2) return null

        val poster = image?.let {
            it.attr("srcset")
                .substringBefore(",")
                .substringBefore(" ")
                .ifBlank { it.attr("src") }
                .ifBlank { it.attr("data-src") }
                .ifBlank { it.attr("data-lazy-src") }
                .ifBlank { it.attr("data-original") }
        }?.let { fixUrlNull(it) }

        return newAnimeSearchResponse(
            title,
            href,
            TvType.Anime
        ) {
            this.posterUrl = poster
        }
    }

    private fun parseAnimeCards(doc: Document): List<SearchResponse> {
        val results = mutableListOf<SearchResponse>()

        doc.select("article.anime-card > a.poster-link")
            .forEach { link ->
                val result = link.toAnimeResult() ?: return@forEach
                results.add(result)
            }

        if (results.isEmpty()) {
            doc.select(
                ".anime-card a[href], .poster-link[href], .anime-item a[href]"
            ).forEach { element ->
                val result = element.toAnimeResult() ?: return@forEach
                results.add(result)
            }
        }

        return results.distinctBy { it.url }
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {

        val targetUrl = when {
            request.data.contains("/movie/") ->
                "$mainUrl/movie/" + if (page > 1) "?page=$page" else ""

            request.name == "Terbaru" ->
                "$mainUrl/anime/?sort=updated" +
                    if (page > 1) "&page=$page" else ""

            else ->
                "$mainUrl/anime/" + if (page > 1) "?page=$page" else ""
        }

        val doc = nimegamiHttp.get(targetUrl).document
        val results = parseAnimeCards(doc)

        val hasNext = doc.selectFirst(
            "a.page-arrow[aria-label=Halaman berikutnya]"
        ) != null

        return newHomePageResponse(
            listOf(HomePageList(request.name, results)),
            hasNext
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")

        val urls = listOf(
            "$mainUrl/anime/?q=$encoded",
            "$mainUrl/?q=$encoded"
        )

        for (url in urls) {
            val doc = nimegamiHttp.get(url).document
            val results = parseAnimeCards(doc)

            if (results.isNotEmpty()) return results
        }

        return emptyList()
    }

    override suspend fun load(url: String): LoadResponse {
        val doc = nimegamiHttp.get(url).document

        val title = doc.selectFirst(
            "header.post-header h1, h1"
        )?.text()?.trim()
            ?.replace(
                Regex("^Nonton\\s+", RegexOption.IGNORE_CASE),
                ""
            )
            ?.replace(
                Regex(
                    "\\s+Episode\\s+\\d+.*$",
                    RegexOption.IGNORE_CASE
                ),
                ""
            )
            ?.takeIf { it.isNotBlank() }
            ?: "Nimegami"

        val poster = doc.selectFirst(
            "meta[property=og:image]"
        )?.attr("content")
            ?.let { fixUrlNull(it) }
            ?: doc.selectFirst(
                "div.detail-poster img, img[alt]"
            )?.let { getImage(it) }

        val plot = doc.selectFirst(
            ".sinopsis, .description, .entry-content, " +
                "[class*=synopsis], .synopsis-block"
        )?.text()?.trim()

        val tags = doc.select(
            "a[href*=genre], a[href*=category], " +
                ".genres a, .tags a, .post-genres a"
        ).map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()

        val episodeNumbers = doc.select("a[href]")
            .mapNotNull { element ->
                Regex("""/download/(\d+)/""")
                    .find(element.attr("href"))
                    ?.groupValues
                    ?.getOrNull(1)
                    ?.toIntOrNull()
            }
            .distinct()
            .sorted()

        val episodes = episodeNumbers.map { number ->
            newEpisode("$url#episode_$number") {
                name = "Episode $number"
                episode = number
            }
        }

        val pageText = doc.text()

        val isMovie = pageText.contains(
            Regex("MOVIE", RegexOption.IGNORE_CASE)
        ) && !pageText.contains(
            Regex("TV SERIES", RegexOption.IGNORE_CASE)
        )

        if (isMovie && episodes.isEmpty()) {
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
                episodes
            )
        }
    }

    // HANYA SATU FUNGSI LOADLINKS
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {

        val episodeNumber = Regex("""#episode_(\d+)""")
            .find(data)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?: return false

        val pageUrl = data.substringBefore("#")
        val videoLinks = linkedMapOf<String, Pair<String, Int>>()

        fun extractVideo(
            doc: Document,
            referer: String,
            fallbackQuality: Int
        ) {
            val player = doc.selectFirst("#player")

            val videoUrl = player
                ?.attr("data-src")
                ?.takeIf { it.isNotBlank() }
                ?: doc.selectFirst("video source[src]")
                    ?.attr("src")
                    ?.takeIf { it.isNotBlank() }
                ?: doc.selectFirst("video[src]")
                    ?.attr("src")
                    ?.takeIf { it.isNotBlank() }

            if (videoUrl.isNullOrBlank()) return

            val quality = player
                ?.attr("data-quality")
                ?.removeSuffix("p")
                ?.toIntOrNull()
                ?: fallbackQuality

            val cleanUrl = videoUrl
                .replace("\\/", "/")
                .replace("&amp;", "&")
                .trim()
                .trim('"', '\'', '`')

            if (!cleanUrl.startsWith("http")) return

            videoLinks.putIfAbsent(
                cleanUrl,
                Pair(referer, quality)
            )
        }

        try {
            val detailDoc = nimegamiHttp.get(pageUrl).document

            val episodeLinks = detailDoc.select("a[href]")
                .mapNotNull { element ->
                    val href = element.attr("abs:href")
                        .ifBlank { element.attr("href") }

                    val match = Regex(
                        """/(?:streaming|download)/(\d+)/(\d+p)/([^/?#]+)"""
                    ).find(href) ?: return@mapNotNull null

                    val number = match.groupValues[1]
                        .toIntOrNull()
                        ?: return@mapNotNull null

                    if (number != episodeNumber) {
                        return@mapNotNull null
                    }

                    Triple(
                        href,
                        match.groupValues[2]
                            .removeSuffix("p")
                            .toIntOrNull() ?: 0,
                        element.text().trim()
                    )
                }
                .distinctBy { it.first }
                .sortedByDescending { it.second }

            if (episodeLinks.isEmpty()) return false

            for ((originalUrl, quality, _) in episodeLinks) {
                val streamingUrl = originalUrl.replace(
                    "/download/",
                    "/streaming/"
                )

                try {
                    val response = nimegamiHttp.get(streamingUrl)
                    val streamDoc = response.document
                    val finalUrl = response.url

                    extractVideo(streamDoc, finalUrl, quality)

                    val qualityOptions = streamDoc.select(
                        "#qualityPanel .quality-option"
                    )

                    for (option in qualityOptions) {
                        val qualityUrl = option.attr("data-quality-url")
                            .ifBlank { option.attr("href") }
                            .ifBlank { option.attr("data-href") }

                        if (qualityUrl.isBlank()) continue

                        val qualityNumber = Regex("""(\d{3,4})p""")
                            .find(qualityUrl)
                            ?.groupValues
                            ?.getOrNull(1)
                            ?.toIntOrNull()
                            ?: option.text()
                                .replace(Regex("""[^0-9]"""), "")
                                .toIntOrNull()
                            ?: quality

                        val targetUrl = try {
                            URL(URL(finalUrl), qualityUrl).toString()
                        } catch (_: Exception) {
                            continue
                        }

                        if (targetUrl == finalUrl) continue

                        try {
                            val qualityResponse = nimegamiHttp.get(
                                targetUrl,
                                headers = mapOf("Referer" to finalUrl)
                            )

                            extractVideo(
                                qualityResponse.document,
                                qualityResponse.url,
                                qualityNumber
                            )
                        } catch (_: Exception) {
                            continue
                        }
                    }
                } catch (_: Exception) {
                    continue
                }
            }

            var found = false

            for ((videoUrl, info) in videoLinks) {
                val referer = info.first
                val quality = info.second

                callback(
                    newExtractorLink(
                        "Nimegami",
                        "Nimegami ${quality}p",
                        videoUrl
                    ) {
                        this.referer = referer
                        this.quality = quality
                    }
                )

                found = true
            }

            return found

        } catch (e: Exception) {
            return false
        }
    }
}
