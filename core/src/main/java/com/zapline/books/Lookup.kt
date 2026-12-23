package com.zapline.books

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** A fan wiki's or Wikipedia's page about someone. These know the whole story, so they're only shown when asked for. */
data class WikiPage(val title: String, val url: String, val intro: String, val facts: List<Pair<String, String>>, val image: String?, val site: String)

class Wiki(private val http: OkHttpClient = Web.client, private val fandom: (String) -> String = { "https://$it.fandom.com" }, private val wikipedia: String = "https://en.wikipedia.org") {
    private val sites = ConcurrentHashMap<String, String>()

    /** Likely addresses of the wiki for a book: named after its series, its title, or its world. */
    fun guesses(b: Book): List<String> {
        fun slug(s: String) = Matcher.words(s).joinToString("")
        fun bare(s: String) = Matcher.words(s).filter { it !in setOf("the", "a", "an", "saga", "series", "trilogy", "cycle", "chronicles", "novels", "books", "book", "quartet", "sequence", "universe") }.joinToString("")
        val known = mapOf("stormlight" to "https://coppermind.net", "mistborn" to "https://coppermind.net", "cosmere" to "https://coppermind.net", "elantris" to "https://coppermind.net", "songoficeandfire" to "https://awoiaf.westeros.org",
            "wheeloftime" to "https://wot.fandom.com", "lordoftherings" to "https://tolkiengateway.net", "hobbit" to "https://tolkiengateway.net", "expanse" to "https://expanse.fandom.com", "discworld" to "https://wiki.lspace.org")
        val s = b.series.map { it.name } + Matcher.shortTitle(b.title)
        val direct = s.flatMap { n -> known.filter { it.key in slug(n) }.values }
        return (direct + s.flatMap { listOf(slug(it), bare(it)) }.filter { it.length > 2 }.map(fandom)).distinct().take(8)
    }

    private suspend fun search(site: String, name: String): String? {
        for (api in if ("fandom.com" in site || site.startsWith("http://")) listOf("$site/api.php") else listOf("$site/w/api.php", "$site/api.php", "$site/mw/api.php")) {
            val o = runCatching { JSONObject(Web.text("$api?action=query&list=search&srsearch=${enc(name)}&srlimit=5&format=json", http)) }.getOrNull() ?: continue
            val l = o.optJSONObject("query")?.optJSONArray("search").objects().map { it.optString("title") }.filter { ':' !in it && '/' !in it }
            // The page has to be about them, not just mention them.
            val w = Names.core(name)
            val hit = l.firstOrNull { it.equals(name, true) } ?: l.firstOrNull { t -> val c = Names.core(t.substringBefore(" (")); c.any { x -> x in w } && c.size <= 4 } ?: l.firstOrNull { Names.likeness(it, name) > 0.8 }
            if (hit != null) return "$api\n$hit"
            return null
        }
        return null
    }

    /** [site]: a wiki the user chose for this book, tried first. */
    suspend fun find(name: String, b: Book, site: String? = null): WikiPage? {
        val key = b.mainSeries?.name ?: b.title
        val list = (listOfNotNull(site?.trim()?.trimEnd('/')?.let { if (it.startsWith("http")) it.substringBefore("/wiki") else "https://$it" }, sites[key]) + guesses(b)).distinct()
        for (s in list) {
            val (api, title) = search(s, name)?.split('\n') ?: continue
            val p = runCatching { page(api, title, s) }.getOrNull() ?: continue
            sites[key] = s
            return p
        }
        return wikipedia(name, b)
    }

    private suspend fun page(api: String, title: String, site: String): WikiPage {
        val o = JSONObject(Web.text("$api?action=parse&page=${enc(title)}&prop=text&section=0&redirects=1&format=json", http)).getJSONObject("parse")
        return parse(o.getJSONObject("text").getString("*"), o.optString("title", title), "$site/wiki/${enc(o.optString("title", title).replace(' ', '_'))}", site.substringAfter("://"))
    }

    private suspend fun wikipedia(name: String, b: Book): WikiPage? = runCatching {
        val l = JSONObject(Web.text("$wikipedia/w/api.php?action=query&list=search&srsearch=${enc("$name ${b.mainSeries?.name ?: Matcher.shortTitle(b.title)} character")}&srlimit=4&format=json", http)).getJSONObject("query").optJSONArray("search").objects().map { it.optString("title") }
        val w = Names.core(name)
        val t = l.firstOrNull { p -> Names.core(p.substringBefore(" (")).any { it in w } } ?: return null
        val s = JSONObject(Web.text("$wikipedia/api/rest_v1/page/summary/${enc(t.replace(' ', '_'))}", http))
        WikiPage(s.optString("title", t), s.optJSONObject("content_urls")?.optJSONObject("mobile")?.str("page") ?: "$wikipedia/wiki/${enc(t)}", s.optString("extract"), emptyList(), s.optJSONObject("thumbnail")?.str("source"), "Wikipedia")
    }.getOrNull()

    companion object {
        fun parse(html: String, title: String, url: String, site: String): WikiPage {
            val aside = Regex("<aside[\\s\\S]*?</aside>").findAll(html).map { it.value }.maxByOrNull { it.length }
            val table = Regex("<table[^>]*(?:infobox|infotable|toccolours)[\\s\\S]*?</table>").find(html)?.value
            fun clean(s: String) = BookText.entities(s.replace(Regex("<sup[\\s\\S]*?</sup>|<style[\\s\\S]*?</style>"), "").replace(Regex("<br ?/?>|</li>"), ", ").replace(Regex("<[^>]+>"), "")).replace(Regex("\\[\\d+\\]"), "").replace(Regex("\\s+"), " ").trim(' ', ',')
            val facts = if (aside != null) Regex("pi-data-label[^>]*>([\\s\\S]*?)</h3>\\s*<div[^>]*pi-data-value[^>]*>([\\s\\S]*?)</div>").findAll(aside).map { clean(it.groupValues[1]) to clean(it.groupValues[2]) }.toList()
                else Regex("<tr[^>]*>\\s*<th[^>]*>([\\s\\S]*?)</th>\\s*<td[^>]*>([\\s\\S]*?)</td>").findAll(table.orEmpty()).map { clean(it.groupValues[1]) to clean(it.groupValues[2]) }.toList()
            val img = Regex("<img[^>]+src=\"(https?:)?(//[^\"]+|[^\"]+)\"").find(aside ?: table.orEmpty())?.let { (it.groupValues[1].ifEmpty { "https:" }) + it.groupValues[2] }?.takeIf { it.startsWith("https://") }
            val body = html.replace(Regex("<aside[\\s\\S]*?</aside>"), "").let { h -> table?.let { h.replace(it, "") } ?: h }
            val intro = Regex("<p\\b[^>]*>([\\s\\S]*?)</p>").findAll(body).map { clean(it.groupValues[1]) }.filter { it.length > 60 }.take(2).joinToString("\n\n")
            return WikiPage(title, url, intro.take(1200), facts.filter { it.first.isNotBlank() && it.second.length in 1..160 }.distinctBy { it.first }.take(10), img, site)
        }
    }
}

/**
 * Optional: answers in plain words from an AI service the user has a key for. It's only ever given what has been read
 * out so far, and told to use nothing else, so it can't give the ending away.
 */
class Assistant(private val http: OkHttpClient = Web.client.newBuilder().readTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build()) {
    /** [base] empty = Anthropic; otherwise any service that speaks the OpenAI format (Gemini, OpenAI, OpenRouter, a home server…). */
    data class Setup(val base: String, val key: String, val model: String) { val anthropic get() = base.isBlank() || "anthropic.com" in base }

    suspend fun models(s: Setup): List<String> = withContext(Dispatchers.IO) {
        val url = if (s.anthropic) "https://api.anthropic.com/v1/models?limit=50" else s.base.trimEnd('/') + "/models"
        val r = Request.Builder().url(url).apply { auth(this, s) }.build()
        http.newCall(r).execute().use { JSONObject(check(it.code, it.body?.string().orEmpty())).optJSONArray("data").objects().mapNotNull { m -> m.str("id")?.removePrefix("models/") } }
    }

    private fun auth(b: Request.Builder, s: Setup) { if (s.anthropic) b.header("x-api-key", s.key).header("anthropic-version", "2023-06-01") else b.header("Authorization", "Bearer ${s.key}") }
    private fun check(code: Int, body: String): String {
        if (code in 200..299) return body
        val m = runCatching { JSONObject(body.trim().removePrefix("[").removeSuffix("]")).optJSONObject("error")?.str("message") }.getOrNull()
        throw java.io.IOException(when (code) { 401, 403 -> "The AI service didn't accept your key."; 429 -> "The AI service says you've used up your allowance for now."; else -> m ?: "The AI service replied with HTTP $code." })
    }

    suspend fun ask(s: Setup, system: String, user: String, maxTokens: Int = 500): String = withContext(Dispatchers.IO) {
        val (url, body) = request(s, system, user, maxTokens)
        http.newCall(Request.Builder().url(url).apply { auth(this, s) }.post(body.toString().toRequestBody("application/json".toMediaType())).build()).execute().use { r ->
            val o = JSONObject(check(r.code, r.body?.string().orEmpty()))
            (if (s.anthropic) o.optJSONArray("content").objects().filter { it.optString("type") == "text" }.joinToString("") { it.optString("text") }
            else o.optJSONArray("choices").objects().firstOrNull()?.optJSONObject("message")?.optString("content").orEmpty()).trim().ifEmpty { throw java.io.IOException("The AI service sent an empty answer.") }
        }
    }

    companion object {
        fun request(s: Setup, system: String, user: String, maxTokens: Int): Pair<String, JSONObject> = if (s.anthropic)
            "https://api.anthropic.com/v1/messages" to JSONObject().put("model", s.model).put("max_tokens", maxTokens).put("system", system).put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", user)))
        else s.base.trimEnd('/') + "/chat/completions" to JSONObject().put("model", s.model).put("messages", JSONArray().put(JSONObject().put("role", "system").put("content", system)).put(JSONObject().put("role", "user").put("content", user)))

        const val RULES = "You help someone listening to an audiobook. You are given only the parts they have heard so far. Answer only from those parts. Never use anything you know about this book from elsewhere, never hint at what happens later, and if the parts don't say, say so. Plain words, no headings, no lists."

        /** What's been said about someone, trimmed to fit, first lines and latest lines kept. */
        fun aboutPrompt(b: Book, k: Known, story: Memory.Story, question: String? = null): String {
            val p = story.cast.find(k.name)
            val bits = ArrayList<String>(); var end = -1
            p?.mentions?.filter { it < story.upTo }?.let { m -> if (m.size > 60) m.take(30) + m.takeLast(30) else m }?.forEach { at -> if (at > end) { val a = (at - 160).coerceAtLeast(0); end = (at + 240).coerceAtMost(story.upTo); bits += story.text.substring(a, end).replace(Regex("\\s+"), " ") } }
            return "Book: ${b.title} by ${b.author}\nPassages heard so far that name ${k.name}, in order:\n" + bits.joinToString("\n---\n").take(24_000) + "\n\n" + (question ?: "Who is ${k.name}? Two or three short sentences: who they are, who they're connected to, and what they were last doing.")
        }

        fun recapPrompt(b: Book, story: Memory.Story, chars: Int = 60_000) = "Book: ${b.title} by ${b.author}\nThe latest part heard:\n" + story.text.substring((story.upTo - chars).coerceAtLeast(0), story.upTo) + "\n\nRemind me what's just happened, in at most six short sentences, ending with exactly where things stand now."
        fun questionPrompt(b: Book, story: Memory.Story, q: String, chars: Int = 60_000) = "Book: ${b.title} by ${b.author}\nThe latest part heard:\n" + story.text.substring((story.upTo - chars).coerceAtLeast(0), story.upTo) + "\n\nQuestion: $q"
    }
}
