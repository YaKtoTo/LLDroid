package com.lldroid.agent

enum class SearchProvider(
    val id: String,
    val label: String,
    val needsEndpoint: Boolean = false,
    val needsKey: Boolean = false,
) {
    DUCKDUCKGO("duckduckgo", "DuckDuckGo / Bing"),
    SEARXNG("searxng", "SearXNG", needsEndpoint = true),
    DEEPSEEK("deepseek", "DeepSeek Search"),
    TAVILY("tavily", "Tavily", needsKey = true),
    EXA("exa", "Exa", needsKey = true),
    BRAVE("brave", "Brave Search", needsKey = true),
    SERPER("serper", "Serper", needsKey = true),
    ;

    companion object {
        fun fromId(id: String?): SearchProvider =
            entries.firstOrNull { it.id == id } ?: DUCKDUCKGO
    }
}
