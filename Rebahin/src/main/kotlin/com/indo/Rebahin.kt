package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

class Rebahin : MainAPI() {
    override var mainUrl = "https://rebahinxxi3.website"
    override var name = "Rebahin"
    override val hasMainPage = true
    override var lang = "id"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    override val mainPage = mainPageOf(
        "api/movies" to "Movies",
        "api/tv" to "TV Series"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val items = try {
            fetchApiList("${request.data}?page=$page&limit=24", label = request.name)
        } catch (e: Throwable) {
            println("RebahinDebug [${request.name}] GET_MAIN_PAGE_ERR: ${e.javaClass.simpleName}: ${e.message}")
            emptyList()
        }
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    private suspend fun fetchApiList(path: String, label: String): List<SearchResponse> {
        val url = if (path.startsWith("http")) path else "$mainUrl/${path.trimStart('/')}"

        val resp = try {
            app.get(
                url = url,
                referer = "$mainUrl/",
                headers = mapOf(
                    "Accept" to "application/json, text/plain, */*",
                    "User-Agent" to "Mozilla/5.0 (Android 14; Mobile; rv:125.0) Gecko/125.0 Firefox/125.0"
                )
            )
        } catch (e: Exception) {
            println("RebahinDebug [$label] REQUEST_EXCEPTION url=$url err=${e.javaClass.simpleName}: ${e.message}")
            return emptyList()
        }

        val body = resp.text
        val snippet = sanitizeSnippet(body, limit = 300)
        println("RebahinDebug [$label] url=$url final=${resp.url} len=${body.length} body=$snippet")

        if (body.isBlank()) return emptyList()

        val trimmed = body.trimStart()
        val data: JSONArray = when {
            trimmed.startsWith("[") -> {
                runCatching { JSONArray(trimmed) }.getOrElse { e ->
                    println("RebahinDebug [$label] JSONArray_ERR=${e.message}")
                    return emptyList()
                }
            }
            trimmed.startsWith("{") -> {
                val root = runCatching { JSONObject(trimmed) }.getOrElse { e ->
                    println("RebahinDebug [$label] JSONObject_ERR=${e.message}")
                    return emptyList()
                }
                val arr = root.optJSONArray("data")
                    ?: root.optJSONArray("results")
                    ?: root.optJSONArray("items")
                    ?: root.optJSONArray("movies")
                    ?: root.optJSONArray("tv")
                if (arr == null) {
                    val keys = root.keys().asSequence().toList().joinToString(",")
                    println("RebahinDebug [$label] MISSING_ARRAY_KEY keys=[$keys]")
                    return emptyList()
                }
                arr
            }
            else -> {
                println("RebahinDebug [$label] NON_JSON_RESPONSE body=$snippet")
                return emptyList()
            }
        }

        val mapped = (0 until data.length()).mapNotNull { i ->
            val item = data.optJSONObject(i) ?: return@mapNotNull null
            val id = item.optString("id")
                .ifBlank { item.optString("tmdbId") }
                .ifBlank { item.optString("slug") }
            val title = item.optString("title")
                .ifBlank { item.optString("name") }
            if (id.isBlank() || title.isBlank()) return@mapNotNull null

            val posterPath = item.optString("posterPath")
                .ifBlank { item.optString("poster_path") }
                .ifBlank { item.optString("poster") }
            val poster = when {
                posterPath.startsWith("http") -> posterPath
                posterPath.isNotBlank() -> "https://image.tmdb.org/t/p/w500$posterPath"
                else -> null
            }

            val rawType = item.optString("type")
                .ifBlank { item.optString("media_type") }
                .lowercase()
            val isTv = rawType == "tv" || rawType == "series" || rawType == "tvseries"
            val href = "$mainUrl/${if (isTv) "tv" else "movies"}/$id"

            val voteAvg = item.optDouble("voteAverage", Double.NaN)
                .takeIf { !it.isNaN() && it > 0.0 }

            if (isTv) {
                newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                    posterUrl = poster
                    score = voteAvg?.let { Score.from10(it) }
                }
            } else {
                newMovieSearchResponse(title, href, TvType.Movie) {
                    posterUrl = poster
                    score = voteAvg?.let { Score.from10(it) }
                }
            }
        }

        println("RebahinDebug [$label] mapped=${mapped.size}")
        return mapped
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        return fetchApiList("api/search?q=$encoded", label = "Search")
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
        val description = doc.selectFirst("meta[property=og:description]")?.attr("content")?.ifBlank { null }
        val year = Regex("""\b(19|20)\d{2}\b""").find(html)?.groupValues?.firstOrNull()?.toIntOrNull()
        val voteAvg = Regex(""""voteAverage"\s*:\s*([0-9.]+)""").find(html)
            ?.groupValues?.getOrNull(1)?.toDoubleOrNull()

        val tags = doc.select("a[href*=genre], a[href*=category]")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()

        return if (url.contains("/tv/")) {
            val episodes = mutableListOf<Episode>()
            Regex("""/season-(\d+)/episode-(\d+)""").findAll(html).forEach { m ->
                val season = m.groupValues[1].toIntOrNull() ?: 1
                val ep = m.groupValues[2].toIntOrNull() ?: return@forEach
                episodes.add(
                    newEpisode("$url/season-$season/episode-$ep") {
                        this.name = "Eps $ep"
                        this.season = season
                        this.episode = ep
                    }
                )
            }
            val uniqueEpisodes = episodes.distinctBy { "${it.season}-${it.episode}" }
            newTvSeriesLoadResponse(title, url, TvType.TvSeries, uniqueEpisodes) {
                posterUrl = poster
                plot = description
                this.tags = tags
                this.year = year
                score = voteAvg?.let { Score.from10(it) }
            }
        } else {
            newMovieLoadResponse(title, url, TvType.Movie, url) {
                posterUrl = poster
                plot = description
                this.tags = tags
                this.year = year
                score = voteAvg?.let { Score.from10(it) }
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
        val html = resp.text.replace("\\\"", "\"")
        var found = false

        Regex(""""playbackUrl"\s*:\s*"([^"]+)"""").findAll(html).forEach { match ->
            val videoUrl = match.groupValues[1].replace("\\/", "/").trim()
            if (videoUrl.isNotBlank()) {
                found = true
                callback(
                    newExtractorLink(
                        source = name,
                        name = "$name Stream",
                        url = videoUrl
                    ) {
                        referer = "$mainUrl/"
                        quality = Qualities.Unknown.value
                    }
                )
            }
        }
        return found
    }

    private fun sanitizeSnippet(raw: String, limit: Int): String {
        val singleLine = raw.replace(Regex("""\s+"""), " ").trim()
        return if (singleLine.length <= limit) singleLine else singleLine.take(limit) + "..."
    }
}
