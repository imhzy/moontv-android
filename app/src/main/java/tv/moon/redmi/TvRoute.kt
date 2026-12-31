package tv.moon.redmi

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Route only within the current library. No external media, credentials or settings are accepted.
data class TvRoute(val page: String, val film: Film, val episode: Int?, val positionMs: Long?) {
    companion object {
        fun parse(raw: String?): TvRoute? {
            if (raw == null || raw.length > 2048 || raw.substringBefore(':') != "oriontv") return null
            val path = raw.substringAfter("://", "").trimStart('/')
            val uri = ("https://local.invalid/" + path).toHttpUrlOrNull() ?: return null
            val page = uri.encodedPath.trim('/')
            if (page !in setOf("search", "detail", "play", "favorites", "live", "settings")) return null
            fun param(name: String) = uri.queryParameter(name)?.trim().orEmpty()
            val title = param("q").ifBlank { param("title") }
            val source = param("source")
            val id = param("id")
            if (title.length > 128 || title.any(Char::isISOControl) ||
                source.length > 100 || source.any { it in "+,/?" || it.isISOControl() } ||
                !id.matches(Regex("[a-zA-Z0-9_-]{0,100}"))) return null
            val film = Film(title, source = source, id = id)
            if (page in setOf("play", "detail") && title.isEmpty() && !film.identified) return null
            val index = param("episodeIndex").toIntOrNull()?.takeIf { it in 0..9999 }
            val time = param("position").toLongOrNull()?.takeIf { it in 0L..86400000L }
            return TvRoute(page, film, index, time)
        }
    }
}
