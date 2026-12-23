package com.zapline.books

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

class Settings(ctx: Context) {
    val p: SharedPreferences = ctx.getSharedPreferences("books", Context.MODE_PRIVATE)
    private fun s(k: String, d: String = "") = p.getString(k, d)!!
    private fun put(k: String, v: Any?) = p.edit().apply { when (v) { is String -> putString(k, v); is Int -> putInt(k, v); is Boolean -> putBoolean(k, v); is Float -> putFloat(k, v); is Long -> putLong(k, v); else -> remove(k) } }.apply()

    var torboxKey: String get() = s("torbox"); set(v) = put("torbox", v.trim())
    var addons: List<String> get() = s("addons").lines().filter { it.isNotBlank() }; set(v) = put("addons", v.joinToString("\n"))
    var indexers: List<String> get() = s("indexers").lines().filter { it.startsWith("http") }; set(v) = put("indexers", v.joinToString("\n"))
    /** Audible shop the catalogue comes from: "co.uk", "com", "de"… */
    var region: String get() = s("region", if (java.util.Locale.getDefault().country == "US") "com" else "co.uk"); set(v) = put("region", v)
    var welcomed: Boolean get() = p.getBoolean("welcomed", false); set(v) = put("welcomed", v)

    var back: Int get() = p.getInt("back", 30); set(v) = put("back", v)
    var forward: Int get() = p.getInt("forward", 30); set(v) = put("forward", v)
    /** Next / previous on headphones, the lock screen and the car: skip seconds, or whole chapters. */
    var buttonsSkipChapters: Boolean get() = p.getBoolean("btnChapters", false); set(v) = put("btnChapters", v)
    var speed: Float get() = p.getFloat("speed", 1f); set(v) = put("speed", v)
    var skipSilence: Boolean get() = p.getBoolean("silence", false); set(v) = put("silence", v)
    /** After a pause, go back a little: more the longer it was. */
    var smartRewind: Boolean get() = p.getBoolean("smartRewind", true); set(v) = put("smartRewind", v)
    var boost: Boolean get() = p.getBoolean("boost", false); set(v) = put("boost", v)
    var shakeExtends: Boolean get() = p.getBoolean("shake", true); set(v) = put("shake", v)
    var autoNext: Boolean get() = p.getBoolean("autoNext", false); set(v) = put("autoNext", v)
    var wifiOnly: Boolean get() = p.getBoolean("wifiOnly", true); set(v) = put("wifiOnly", v)

    /** 0 = only when asked, 1 = while charging, 2 = always. */
    var follow: Int get() = p.getInt("follow", 1); set(v) = put("follow", v)
    var pauseToAsk: Boolean get() = p.getBoolean("pauseToAsk", true); set(v) = put("pauseToAsk", v)
    var aiBase: String get() = s("aiBase"); set(v) = put("aiBase", v.trim())
    var aiKey: String get() = s("aiKey"); set(v) = put("aiKey", v.trim())
    var aiModel: String get() = s("aiModel"); set(v) = put("aiModel", v.trim())
    /** It may use what it knows of the whole book and the series' wiki, stopping at the listener's place. Off: only what was heard. */
    var aiKnows: Boolean get() = p.getBoolean("aiKnows", true); set(v) = put("aiKnows", v)
    val ai: Assistant.Setup? get() = if (aiKey.isBlank() || aiModel.isBlank()) null else Assistant.Setup(aiBase, aiKey, aiModel)

    /** What the listener thought of books: id → "loved", "fine", "no" (after listening) or "skip" (a suggestion turned down), with the title for the assistant. */
    fun tastes(): Map<String, Pair<String, String>> = runCatching { JSONObject(s("taste", "{}")).let { o -> o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { it.getString(0) to it.getString(1) } } } }.getOrDefault(emptyMap())
    fun taste(id: String): String? = tastes()[id]?.first
    fun setTaste(b: Book, v: String?) { val o = runCatching { JSONObject(s("taste", "{}")) }.getOrDefault(JSONObject()); if (v == null) o.remove(b.id) else o.put(b.id, org.json.JSONArray().put(v).put("${b.name} by ${b.authors.firstOrNull().orEmpty()}")); put("taste", o.toString()) }

    var lastBook: String? get() = p.getString("last", null); set(v) = put("last", v)
    var recent: List<String> get() = s("recent").lines().filter { it.isNotBlank() }; set(v) = put("recent", v.take(10).joinToString("\n"))

    // ---- time listened, per day ----
    fun addListened(ms: Long, day: LocalDate = LocalDate.now()) = put("day:$day", p.getLong("day:$day", 0) + ms)
    fun listened(day: LocalDate) = p.getLong("day:$day", 0)
    fun week(): List<Pair<LocalDate, Long>> = LocalDate.now().let { t -> (6 downTo 0).map { t.minusDays(it.toLong()) }.map { it to listened(it) } }
    /** Days in a row with at least five minutes. Today only counts once it's been earned. */
    fun streak(): Int { var d = LocalDate.now(); if (listened(d) < 300_000) d = d.minusDays(1); var n = 0; while (listened(d) >= 300_000) { n++; d = d.minusDays(1) }; return n }
}

/** The listener's books, one small file each, with their place saved separately because it changes every few seconds. */
class Shelf(private val dir: File, private val settings: Settings) {
    private val map = LinkedHashMap<String, Shelved>()
    val changes = MutableStateFlow(0)

    init {
        dir.mkdirs()
        dir.listFiles { f -> f.name.endsWith(".json") }?.forEach { f ->
            runCatching { Shelved.from(JSONObject(f.readText())) }.getOrNull()?.let { s ->
                val at = settings.p.getLong("pos:${s.book.id}", -1)
                map[s.book.id] = if (at >= 0) s.copy(positionMs = at, played = settings.p.getLong("at:${s.book.id}", s.played)) else s
            }
        }
    }

    @Synchronized fun all(): List<Shelved> = map.values.toList()
    @Synchronized fun get(id: String): Shelved? = map[id]
    fun orNew(b: Book) = get(b.id) ?: Shelved(b, speed = settings.speed, added = System.currentTimeMillis())

    @Synchronized fun save(s: Shelved) {
        map[s.book.id] = s
        val f = File(dir, safeName(s.book.id) + ".json")
        try { val t = File(f.path + ".new"); t.writeText(s.json().toString()); t.renameTo(f) } catch (_: Exception) {}
        settings.p.edit().putLong("pos:${s.book.id}", s.positionMs).putLong("at:${s.book.id}", s.played).apply()
        changes.value++
    }
    fun update(id: String, f: (Shelved) -> Shelved) { synchronized(this) { val s = map[id] ?: return; save(f(s)) } }

    /** Just the place: cheap enough for every few seconds. */
    @Synchronized fun place(id: String, ms: Long, now: Long = System.currentTimeMillis()) {
        val s = map[id] ?: return
        map[id] = s.copy(positionMs = ms, played = now)
        settings.p.edit().putLong("pos:$id", ms).putLong("at:$id", now).apply()
    }

    @Synchronized fun remove(id: String) { map.remove(id); File(dir, safeName(id) + ".json").delete(); settings.p.edit().remove("pos:$id").remove("at:$id").apply(); changes.value++ }

    fun listening() = all().filter { it.started || it.played > 0 && !it.finished }.sortedByDescending { it.played }
    fun wanted() = all().filter { it.wanted && !it.started && !it.finished }.sortedByDescending { it.added }
    fun finished() = all().filter { it.finished }.sortedByDescending { it.played }
}
