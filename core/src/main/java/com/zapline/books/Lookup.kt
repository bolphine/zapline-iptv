package com.zapline.books

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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

    /**
     * Everyone in a series, spelled properly, from its fan wiki: [here] are the ones listed for this very book. A
     * recogniser writes "Kabatchy"; this is how that becomes Kobachi.
     */
    class Roster(val site: String, val api: String, val here: List<String>, val all: List<String>, val made: Long = System.currentTimeMillis()) {
        private val links = setOf("au", "ti", "cu", "ag", "xe", "si", "of", "the", "von", "van", "de", "al", "el", "ap", "ban", "mc", "mr", "mrs", "lady", "lord", "sir")
        private val parts by lazy { (here + all).distinct().map { n -> n to (listOf(n) + n.substringBefore(" (").split(' ', '-').filter { it.length > 2 && it.lowercase() !in links }).distinct() } }
        private val mine by lazy { here.toSet() }
        /** Who was probably meant, likeliest first. People from this book win over others who sound the same. */
        fun meant(heard: String, n: Int = 1): List<String> {
            val least = if (heard.length <= 4) 0.9 else 0.8
            return parts.map { (full, w) -> full to w.withIndex().maxOf { (i, x) -> Names.likeness(heard, x) - (if (i > 1) 0.04 else 0.0) } + (if (full in mine) 0.05 else 0.0) }.filter { it.second >= least }.sortedByDescending { it.second }.take(n).map { it.first }
        }
        fun json(): JSONObject = JSONObject().put("site", site).put("api", api).put("here", JSONArray(here)).put("all", JSONArray(all)).put("made", made)
        companion object { fun from(o: JSONObject) = Roster(o.getString("site"), o.getString("api"), o.optJSONArray("here").strings(), o.optJSONArray("all").strings(), o.optLong("made")) }
    }

    private suspend fun api(site: String): String? = (if ("fandom.com" in site || site.startsWith("http://")) listOf("$site/api.php") else listOf("$site/w/api.php", "$site/api.php", "$site/mw/api.php")).firstOrNull { a -> runCatching { JSONObject(Web.text("$a?action=query&meta=siteinfo&format=json", http)).has("query") }.getOrDefault(false) }

    private suspend fun members(api: String, category: String, most: Int = 1500): List<String> {
        val out = ArrayList<String>(); var next = ""
        while (out.size < most) {
            val o = JSONObject(Web.text("$api?action=query&list=categorymembers&cmtitle=${enc("Category:$category")}&cmlimit=500&cmnamespace=0&format=json$next", http))
            out += o.optJSONObject("query")?.optJSONArray("categorymembers").objects().map { it.optString("title") }.filter { '/' !in it && !it.startsWith("List of", true) }
            next = o.optJSONObject("continue")?.str("cmcontinue")?.let { "&cmcontinue=${enc(it)}" } ?: break
        }
        return out
    }

    /** Null when the series has no wiki, or one without lists of characters. */
    suspend fun roster(b: Book, site: String? = null): Roster? {
        val list = (listOfNotNull(site?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }?.let { if (it.startsWith("http")) it.substringBefore("/wiki") else "https://$it" }) + guesses(b)).distinct()
        for (s in list) {
            val a = api(s) ?: continue
            val cats = runCatching { JSONObject(Web.text("$a?action=query&list=allcategories&aclimit=500&acprop=size&format=json", http)).getJSONObject("query").optJSONArray("allcategories").objects().associate { it.optString("*") to it.optInt("pages") } }.getOrNull() ?: continue
            val people = cats.filter { (n, k) -> k > 2 && Regex("(?i)\\b(characters|people|individuals)\\b").containsMatchIn(n) }.keys
            val t = Matcher.words(Matcher.short(b))
            val here = people.filter { Matcher.words(it).let { w -> w.windowed(t.size.coerceAtLeast(1)).any { x -> x == t } } }.flatMap { runCatching { members(a, it) }.getOrDefault(emptyList()) }.distinct()
            val all = (listOf("Characters", "People", "Individuals").firstOrNull { it in people } ?: people.maxByOrNull { cats[it] ?: 0 })?.let { runCatching { members(a, it) }.getOrDefault(emptyList()) }.orEmpty().filter { "characters" !in it.lowercase() }
            if (here.size + all.size < 5) continue
            sites[b.mainSeries?.name ?: b.title] = s
            return Roster(s, a, here, all)
        }
        return null
    }

    /** A page as plain text. It covers the whole story, so it's for the assistant to sift, or for someone who asked for spoilers. */
    suspend fun words(r: Roster, title: String, most: Int = 3_000): String? = runCatching {
        val h = JSONObject(Web.text("${r.api}?action=parse&page=${enc(title)}&prop=text&redirects=1&format=json", http)).getJSONObject("parse").getJSONObject("text").getString("*")
        val facts = parse(h, title, "", "").facts.joinToString("; ") { "${it.first}: ${it.second}" }
        val body = h.replace(Regex("<(aside|table|style|script|figure|nav)[\\s\\S]*?</\\1>"), " ").replace(Regex("<div[^>]*(?:toc|navbox)[\\s\\S]*?</div>"), " ").replace(Regex("<sup[\\s\\S]*?</sup>|<span class=\"mw-editsection\"[\\s\\S]*?</span></span>"), "").replace(Regex("</(p|h[1-6]|li)>"), "\n").replace(Regex("<[^>]+>"), "")
        (facts + "\n" + BookText.entities(body).lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")).trim().take(most).ifEmpty { null }
    }.getOrNull()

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

/** Optional: an AI service the user has a key for. What it's told, and what it may use, is in [Guide]. */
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

    /** One side of a conversation. */
    data class Turn(val mine: Boolean, val text: String)

    suspend fun ask(s: Setup, system: String, user: String, effort: String = "low"): String = talk(s, system, null, listOf(Turn(true, user)), effort)

    /**
     * Asks, handing over the answer as it's written ([onText] gets everything so far). [context] goes in front of the
     * first question and is kept by the service between questions, so follow-ups are quick and cheap.
     */
    suspend fun talk(s: Setup, system: String, context: String?, turns: List<Turn>, effort: String = "low", onText: (String) -> Unit = {}): String {
        return try { once(s, system, context, turns, effort, onText) }
        // Older models don't have an effort setting.
        catch (e: Refused) { if (e.code == 400 && s.anthropic && Regex("(?i)effort|output_config").containsMatchIn(e.message.orEmpty())) once(s, system, context, turns, null, onText) else throw e }
    }
    private class Refused(val code: Int, m: String) : java.io.IOException(m)

    private suspend fun once(s: Setup, system: String, context: String?, turns: List<Turn>, effort: String?, onText: (String) -> Unit): String = withContext(Dispatchers.IO) {
        val (url, body) = request(s, system, context, turns, effort)
        val call = http.newCall(Request.Builder().url(url).apply { auth(this, s) }.post(body.toString().toRequestBody("application/json".toMediaType())).build())
        // Closing the question stops the answer.
        val watch = launch { try { kotlinx.coroutines.awaitCancellation() } finally { call.cancel() } }
        try {
            call.execute().use { r ->
                if (!r.isSuccessful) { val t = r.body?.string().orEmpty(); throw Refused(r.code, try { check(r.code, t) } catch (e: java.io.IOException) { e.message ?: "" }) }
                val out = StringBuilder(); val src = r.body!!.source(); var cut = false
                if (r.header("Content-Type").orEmpty().contains("event-stream")) while (true) {
                    val l = src.readUtf8Line() ?: break
                    if (!l.startsWith("data:")) continue
                    val d = l.substring(5).trim(); if (d == "[DONE]") break
                    val o = runCatching { JSONObject(d) }.getOrNull() ?: continue
                    o.optJSONObject("error")?.let { throw java.io.IOException(if (it.optString("type") == "overloaded_error") "The AI service is busy. Try again in a moment." else it.str("message") ?: "The AI service stopped.") }
                    val t = if (s.anthropic) o.optJSONObject("delta")?.let { if (it.optString("stop_reason") == "max_tokens") cut = true; if (it.optString("type") == "text_delta") it.optString("text") else null }
                        else o.optJSONArray("choices").objects().firstOrNull()?.optJSONObject("delta")?.str("content")
                    if (!t.isNullOrEmpty()) { out.append(t); onText(out.toString()) }
                } else {
                    val o = JSONObject(src.readUtf8())
                    out.append(if (s.anthropic) o.optJSONArray("content").objects().filter { it.optString("type") == "text" }.joinToString("") { it.optString("text") } else o.optJSONArray("choices").objects().firstOrNull()?.optJSONObject("message")?.optString("content").orEmpty())
                    onText(out.toString())
                }
                out.toString().trim().ifEmpty { throw java.io.IOException(if (cut) "The AI ran out of room before it answered. Try again." else "The AI service sent an empty answer.") }
            }
        } catch (e: java.io.IOException) { if (!isActive) throw kotlinx.coroutines.CancellationException("closed"); throw e }
        finally { watch.cancel() }
    }

    companion object {
        /** Claude 5 and later think before they answer, and that counts towards the length: leave room, and keep it brief. */
        private fun thinks(model: String) = Regex("claude-[a-z]+-(\\d+)").find(model)?.groupValues?.get(1)?.toIntOrNull()?.let { it in 5..99 } == true
        fun request(s: Setup, system: String, context: String?, turns: List<Turn>, effort: String? = "low"): Pair<String, JSONObject> = if (s.anthropic) {
            fun text(t: String, keep: Boolean = false) = JSONObject().put("type", "text").put("text", t).apply { if (keep) put("cache_control", JSONObject().put("type", "ephemeral")) }
            "https://api.anthropic.com/v1/messages" to JSONObject().put("model", s.model).put("max_tokens", 6_000).put("stream", true).put("system", JSONArray().put(text(system)))
                .put("messages", JSONArray(turns.mapIndexed { i, t -> JSONObject().put("role", if (t.mine) "user" else "assistant").put("content", JSONArray().apply { if (i == 0 && context != null) put(text(context, true)); put(text(t.text)) }) }))
                .apply { if (effort != null && thinks(s.model)) put("output_config", JSONObject().put("effort", effort)) }
        } else s.base.trimEnd('/') + "/chat/completions" to JSONObject().put("model", s.model).put("stream", true).put("messages", JSONArray().put(JSONObject().put("role", "system").put("content", system)).apply {
            turns.forEachIndexed { i, t -> put(JSONObject().put("role", if (t.mine) "user" else "assistant").put("content", if (i == 0 && context != null) context + "\n\n" + t.text else t.text)) } })
    }
}
