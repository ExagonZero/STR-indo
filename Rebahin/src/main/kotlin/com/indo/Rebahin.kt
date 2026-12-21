override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
    return try {
        val items = fetchApiList("${request.data}?page=$page&limit=24", label = request.name)
        newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    } catch (e: Throwable) {
        logBoth(true, "[${request.name}] GET_MAIN_PAGE_ERR: ${e.javaClass.simpleName}: ${e.message}")
        newHomePageResponse(request.name, emptyList(), hasNext = false)
    }
}
