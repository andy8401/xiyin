package com.andy8401.mygo.car.bridge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

/**
 * Community plugin catalogue.
 *
 * The upstream project publishes its plugin list as a server-rendered HTML
 * page (no JSON API, no auth, no rate limit): each `<article class="plugin-card">`
 * carries the plugin title, the GitHub `owner/repo`, a one-line description,
 * the author avatar and the star count, plus a
 * `mygo-music://install-plugin?repo=owner/repo` link.
 *
 * We deliberately parse the HTML instead of bundling a hard-coded list: a new
 * community plugin shows up in the car without shipping a new APK. The parser
 * is intentionally conservative — a card whose repo cannot be read is skipped
 * rather than shown with a broken install button. If the site ever changes its
 * markup, [load] reports "no plugins parsed" and the UI offers a retry; the
 * existing manual `owner/repo` install in 插件管理 still works.
 */
object PluginCatalog {

    const val PageUrl = "https://mygo-music.egoist.dev/zh/plugins/"

    data class Item(
        val name: String,
        /** GitHub owner/repo, already URL-decoded. */
        val repo: String,
        val description: String,
        val avatarUrl: String,
        val stars: Int
    )

    suspend fun load(): Result<List<Item>> = withContext(Dispatchers.IO) {
        runCatching {
            val connection = URL(PageUrl).openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = 15_000
            connection.readTimeout = 20_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", "mygocar-community/1.0")
            connection.setRequestProperty("Accept", "text/html")
            try {
                val code = connection.responseCode
                if (code !in 200..299) error("插件社区页面返回 HTTP $code")
                val html = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val items = parse(html)
                if (items.isEmpty()) error("插件社区页面没有解析到插件，请稍后重试")
                items
            } finally {
                connection.disconnect()
            }
        }
    }

    /** Visible for testing: turn the SSR document into catalogue rows. */
    fun parse(html: String): List<Item> {
        val article = Regex("<article\\b[^>]*class=\"[^\"]*plugin-card[^\"]*\"[^>]*>([\\s\\S]*?)</article>")
        val installLink = Regex("install-plugin\\?repo=([^\"&<\\s]+)")
        val title = Regex("<h2[^>]*>([\\s\\S]*?)</h2>")
        val repoText = Regex("<a class=\"plugin-repo\"[^>]*>([\\s\\S]*?)</a>")
        val note = Regex("<p class=\"platform-note\">([\\s\\S]*?)</p>")
        val avatar = Regex("<img class=\"plugin-avatar\"[^>]*src=\"([^\"]+)\"")
        val stars = Regex("aria-label=\"(\\d+)\\s*个星标\"")
        val validRepo = Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")

        val seen = HashSet<String>()
        val out = ArrayList<Item>()
        for (card in article.findAll(html)) {
            val block = card.groupValues[1]
            val rawRepo = installLink.find(block)?.groupValues?.getOrNull(1)
                ?: repoText.find(block)?.groupValues?.getOrNull(1)?.let(::plainText)
            val repo = rawRepo?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
                ?.trim().orEmpty()
            // Only a well-formed owner/repo can be handed to the Go installer.
            // Anything else (a promo card, a heading, a broken link) is dropped.
            if (!validRepo.matches(repo)) continue
            if (!seen.add(repo.lowercase())) continue
            out.add(
                Item(
                    name = title.find(block)?.groupValues?.getOrNull(1)?.let(::plainText)
                        ?.takeIf { it.isNotBlank() } ?: repo.substringAfterLast('/'),
                    repo = repo,
                    description = note.find(block)?.groupValues?.getOrNull(1)?.let(::plainText).orEmpty(),
                    avatarUrl = avatar.find(block)?.groupValues?.getOrNull(1)?.let(::plainText).orEmpty(),
                    stars = stars.find(block)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                )
            )
        }
        // Highest-starred first: the page already sorts this way, but do not
        // depend on remote ordering staying stable.
        return out.sortedByDescending { it.stars }
    }

    /** Strip SolidJS hydration comments / tags and decode the few entities the
     *  catalogue actually emits. Kept local so no HTML parser dependency is
     *  added to the head-unit build. */
    private fun plainText(raw: String): String {
        val noComments = raw.replace(Regex("<!--[\\s\\S]*?-->"), "")
        val noTags = noComments.replace(Regex("<[^>]*>"), "")
        val decoded = noTags
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace(Regex("&#(\\d+);")) { m ->
                m.groupValues[1].toIntOrNull()
                    ?.takeIf { it in 0..0x10FFFF }
                    ?.let { it.toChar().toString() } ?: m.value
            }
        return decoded.replace(Regex("\\s+"), " ").trim()
    }
}
