
package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import org.jsoup.nodes.Element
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

    private val headers = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36",
        "Referer" to "$mainUrl/"
    )

    override val mainPage = mainPageOf(
        "$mainUrl/anime/" to "Anime Terbaru",
        "$mainUrl/anime/?status=ongoing" to "Sedang Tayang",
        "$mainUrl/anime/?sort=score" to "Anime Populer",
        "$mainUrl/movie/" to "Movie"
    )

    private fun absoluteUrl(url: String): String {
        if (url.isBlank()) return ""
        return if (url.startsWith("http")) url
        else if (url.startsWith("//")) "https:$url"
        else "$mainUrl/${url.trimStart('/')}"
    }

    private fun imageUrl(element: Element): String? {
        val img = if (element.tagName() == "img") {
            element
        } else {
            element.selectFirst("img")
        } ?: return null

        val src = listOf(
            "data-src",
            "data-lazy-src",
            "data-original",
            "src"
        ).firstNotNullOfOrNull { key ->
            img.attr(key).takeIf { it.isNotBlank() }
        } ?: return null

        return absoluteUrl(src)
    }

    private fun parseCard(element: Element): SearchResponse? {
        val anchor = if (element.tagName() == "a") {
            element
        } else {
            element.selectFirst("a[href]")
        } ?: return null

        val href = absoluteUrl(anchor.attr("href"))
        if (href.isBlank() || href == mainUrl) return null

        val title = sequenceOf(
            anchor.selectFirst("h2")?.text(),
            anchor.selectFirst("h3")?.text(),
            anchor.attr("title"),
            anchor.selectFirst("img")?.attr("alt"),
            element.selectFirst("h2, h3")?.text()
        ).firstOrNull { !it.isNullOrBlank() }
            ?.trim() ?: return null

        if (title.length < 2) return null

        val poster = imageUrl(element)

        val format = element.text().uppercase()
        val type = when {
            format.contains("MOVIE") -> TvType.AnimeMovie
            format.contains("OVA") -> TvType.OVA
            else -> TvType.Anime
        }

        return newAnimeSearchResponse(title, href, type) {
            this.posterUrl = poster
        }
    }

    private fun findCards(doc: org.jsoup.nodes.Document): List<SearchResponse> {
        val selectors = listOf(
            ".anime-card",
            ".anime-item",
            ".post-item",
            ".anime-grid article",
            ".anime-list article",
            "article",
            ".grid a[href]"
        )

        for (selector in selectors) {
            val elements = doc.select(selector)
            if (elements.isNotEmpty()) {
                val results = elements.mapNotNull { parseCard(it) }
                    .distinctBy { it.url }

                if (results.isNotEmpty()) return results
            }
        }

        return doc.select("a[href]")
            .mapNotNull { parseCard(it) }
            .distinctBy { it.url }
    }

    private fun pageUrl(base: String, page: Int): String {
        val separator = if (base.contains("?")) "&" else "?"
        return "$base${separator}page=$page"
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val url = pageUrl(request.data, page)
        val doc = app.get(url, headers = headers).document
        val items = findCards(doc)

        return newHomePageResponse(
            request.name,
            items
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "$mainUrl/anime/?q=$encoded"

        val doc = app.get(url, headers = headers).document
        return findCards(doc)
    }

    override suspend fun load(url: String): LoadResponse {
        val doc = app.get(url, headers = headers).document

        val rawTitle = doc.selectFirst("h1")?.text()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")
            ?: "Anime"

        val title = rawTitle
            .replace(Regex("(?i)^Nonton\\s+"), "")
            .replace(Regex("(?i)\\s+Episode\\s+\\d+.*$"), "")
            .replace(Regex("(?i)\\s+Subtitle Indonesia.*$"), "")
            .trim()

        val poster = doc.selectFirst(
            "meta[property=og:image]"
        )?.attr("content")?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("img")?.let { imageUrl(it) }

        val description = doc.selectFirst(
            ".synopsis, .anime-synopsis, #synopsis, " +
            "[class*=synopsis], meta[name=description]"
        )?.let {
            if (it.tagName() == "meta") it.attr("content")
            else it.text()
        }

        val genres = doc.select(
            "a[href*='/genre/'], a[href*='/genres/']"
        ).map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()

        val infoText = doc.text()

        val year = Regex("\\b(19\\d{2}|20\\d{2})\\b")
            .find(infoText)?.groupValues?.getOrNull(1)?.toIntOrNull()

        val episodeNumbers = mutableSetOf<Int>()

        // Ambil nomor episode dari daftar episode.
        val episodeSelectors = listOf(
            "a[href*=episode]",
            ".episode-list a",
            ".episodes a",
            "[class*=episode] a",
            "a[href*='#episode']"
        )

        for (selector in episodeSelectors) {
            doc.select(selector).forEach { element ->
                val text = element.text()
                val href = element.attr("href")

                val number = Regex(
                    "(?i)(?:episode|ep)[\\s\\-._]*(\\d+)"
                ).find("$text $href")
                    ?.groupValues?.getOrNull(1)
                    ?.toIntOrNull()

                if (number != null && number > 0) {
                    episodeNumbers.add(number)
                }
            }
        }

        // Fallback: nomor episode dari teks halaman.
        if (episodeNumbers.isEmpty()) {
            val total = Regex(
                "(?i)(\\d+)\\s*episode"
            ).find(infoText)?.groupValues?.getOrNull(1)
                ?.toIntOrNull() ?: 1

            for (i in 1..total.coerceAtMost(300)) {
                episodeNumbers.add(i)
            }
        }

        val episodes = episodeNumbers.sorted().map { number ->
            newEpisode("$url::${number}") {
                this.name = "Episode $number"
                this.episode = number
            }
        }

        val isMovie = infoText.contains(
            "Movie",
            ignoreCase = true
        ) && !infoText.contains(
            "TV Series",
            ignoreCase = true
        )

        if (isMovie || episodes.size <= 1) {
            return newMovieLoadResponse(
                title,
                url,
                TvType.AnimeMovie,
                "$url::1"
            ) {
                this.posterUrl = poster
                this.plot = description
                this.tags = genres
                this.year = year
            }
        }

        return newAnimeLoadResponse(
            title,
            url,
            TvType.Anime
        ) {
            this.posterUrl = poster
            this.plot = description
            this.tags = genres
            this.year = year
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {

        val parts = data.split("::")
        val pageUrl = parts[0]
        val episodeNumber = parts.getOrNull(1) ?: "1"

        val doc = app.get(
            pageUrl,
            headers = headers
        ).document

        var found = false

        // Cari link server dari halaman detail.
        val links = doc.select(
            "a[href], iframe[src]"
        )

        for (element in links) {
            val href = when (element.tagName()) {
                "iframe" -> element.attr("src")
                else -> element.attr("href")
            }

            if (href.isBlank()) continue

            val absolute = absoluteUrl(href)

            val text = element.text().trim()
            val context = element.parent()?.text().orEmpty()

            // Abaikan link navigasi biasa.
            val isVideoHost = listOf(
                "hianime",
                "stream",
                "player",
                "embed",
                "video"
            ).any {
                absolute.contains(it, ignoreCase = true)
            }

            val isDownload = absolute.contains(
                "/download/",
                ignoreCase = true
            )

            if (!isVideoHost && !isDownload) continue

            try {
                loadExtractor(
                    absolute,
                    pageUrl,
                    subtitleCallback,
                    callback
                )
                found = true
            } catch (_: Exception) {
                // Coba server berikutnya.
            }
        }

        return found
    }
}
