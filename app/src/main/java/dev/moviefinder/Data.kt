package dev.moviefinder

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Title(
    val id: Int, val tv: Boolean, val name: String, val original: String, val date: String, val poster: String?,
    val score: Double, val votes: Int, val popularity: Double, val genres: List<Int>, val overview: String,
    val countries: List<String> = emptyList(), val keywords: List<Int> = emptyList(),
    val imScore: Double = 0.0, val imVotes: Int = 0, val runtime: Int = 0, val age: String = "",
) {
    val key get() = (if (tv) "t" else "m") + id
    val code get() = id * 2 + if (tv) 1 else 0
    val year get() = date.take(4)
}

data class Trailer(val name: String, val key: String)
data class Details(
    val title: Title, val runtime: Int, val tagline: String, val keywords: List<String>, val trailers: List<Trailer>,
    val cast: List<String>, val directors: List<String>, val imdb: String?, val wikidata: String?, val madeIn: List<String>, val offers: Offers?,
)

class HttpError(val code: Int) : IOException(if (code == 401) "TMDB no longer accepts this connection. Disconnect in Settings and connect again." else "Server error $code")

/** TMDB allows keeping its data for up to six months; everything is looked up again well before that. */
const val KEEP = 150L * 24 * 3600 * 1000

object Api {
    private val gate = Semaphore(12)

    suspend fun tmdb(path: String, vararg q: Pair<String, Any?>): JSONObject {
        val qs = q.filter { it.second != null }.joinToString("&") { "${it.first}=${URLEncoder.encode(it.second.toString(), "UTF-8")}" }
        return get("https://api.themoviedb.org$path?$qs", Account.access)
    }

    /** Writes a rating (or a place on the private Watched list) to TMDB, the master copy. */
    suspend fun save(j: Job) {
        val kind = if (j.tv) "tv" else "movie"
        val item = JSONObject().put("items", JSONArray().put(JSONObject().put("media_type", kind).put("media_id", j.id)))
        val list = "https://api.themoviedb.org/4/list/${Account.list}/items"
        if (j.rating > 0) {
            get("https://api.themoviedb.org/3/$kind/${j.id}/rating?session_id=${Account.session}", Account.access, "POST", JSONObject().put("value", j.rating))
            get(list, Account.access, "DELETE", item) // rated now, so no longer "watched, not rated"
        } else {
            val r = get(list, Account.access, "POST", item)
            val one = r.optJSONArray("results")?.optJSONObject(0)
            if (one != null && !one.optBoolean("success") && !one.toString().contains("taken")) throw IOException("TMDB refused the list entry")
        }
    }

    private var account = 0
    suspend fun want(tv: Boolean, id: Int, on: Boolean) {
        val s = "session_id=${Account.session}"
        if (account == 0) account = get("https://api.themoviedb.org/3/account?$s", Account.access).getInt("id")
        get("https://api.themoviedb.org/3/account/$account/watchlist?$s", Account.access, "POST",
            JSONObject().put("media_type", if (tv) "tv" else "movie").put("media_id", id).put("watchlist", on))
    }

    suspend fun get(url: String, token: String? = null, method: String = "GET", body: JSONObject? = null): JSONObject = gate.withPermit {
        withContext(Dispatchers.IO) {
            var attempt = 0
            while (true) {
                ensureActive()
                val c = URL(url).openConnection() as HttpURLConnection
                try {
                    c.connectTimeout = 15000; c.readTimeout = 20000
                    c.setRequestProperty("User-Agent", "MovieFinder/0.9")
                    if (token != null) c.setRequestProperty("Authorization", "Bearer $token")
                    if (body != null) { c.requestMethod = method; c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toString().toByteArray()) } }
                    val code = c.responseCode
                    if (code in 200..201) return@withContext JSONObject(c.inputStream.bufferedReader().readText())
                    if ((code == 429 || code >= 500) && attempt < 3) { attempt++; delay(1200L * attempt); continue }
                    throw HttpError(code)
                } finally { c.disconnect() }
            }
            @Suppress("UNREACHABLE_CODE") error("unreachable")
        }
    }

    /** The first US rating a title got. Later cuts can have another one: Deadpool 2 is R, its toned-down cut PG-13. */
    fun age(o: JSONObject): String {
        val us = (o.optJSONObject("release_dates") ?: o.optJSONObject("content_ratings"))?.optJSONArray("results")?.objects().orEmpty().filter { it.str("iso_3166_1") == "US" }
        return us.firstOrNull { it.str("rating") in TV_AGES }?.str("rating")
            ?: us.flatMap { it.optJSONArray("release_dates")?.objects().orEmpty() }.filter { it.str("certification") in MOVIE_AGES }.minByOrNull { it.str("release_date") }?.str("certification") ?: ""
    }

    fun title(o: JSONObject, tv: Boolean): Title {
        val g = o.optJSONArray("genre_ids")?.ints() ?: o.optJSONArray("genres")?.objects()?.map { it.getInt("id") } ?: emptyList()
        val kw = o.optJSONObject("keywords")?.let { it.optJSONArray("keywords") ?: it.optJSONArray("results") }
        return Title(
            o.getInt("id"), tv, o.str(if (tv) "name" else "title"), o.str(if (tv) "original_name" else "original_title"),
            o.str(if (tv) "first_air_date" else "release_date"), o.str("poster_path").ifEmpty { null },
            o.optDouble("vote_average", 0.0), o.optInt("vote_count"), o.optDouble("popularity", 0.0), g, o.str("overview"),
            o.optJSONArray("origin_country")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            kw?.objects()?.map { it.getInt("id") } ?: emptyList(), runtime = o.optInt("runtime"), age = o.str("age").ifEmpty { age(o) },
        )
    }

    suspend fun details(t: Title): Details {
        val o = tmdb(if (t.tv) "/3/tv/${t.id}" else "/3/movie/${t.id}", "append_to_response" to "keywords,videos,external_ids,credits,watch/providers," + if (t.tv) "content_ratings" else "release_dates")
        val kw = o.optJSONObject("keywords")?.let { it.optJSONArray("keywords") ?: it.optJSONArray("results") }
        val videos = o.optJSONObject("videos")?.optJSONArray("results")?.objects().orEmpty()
            .filter { it.str("site") == "YouTube" && it.str("type") in setOf("Trailer", "Teaser") }
            .sortedWith(compareByDescending<JSONObject> { it.str("type") == "Trailer" }.thenByDescending { it.optBoolean("official") })
        val credits = o.optJSONObject("credits"); val ids = o.optJSONObject("external_ids")
        return Details(
            title(o, t.tv), o.optInt("runtime"), o.str("tagline"), kw?.objects()?.map { it.str("name") }.orEmpty(),
            videos.map { Trailer(it.str("name"), it.str("key")) },
            credits?.optJSONArray("cast")?.objects().orEmpty().take(8).map { it.str("name") },
            if (t.tv) o.optJSONArray("created_by")?.objects().orEmpty().map { it.str("name") }
            else credits?.optJSONArray("crew")?.objects().orEmpty().filter { it.str("job") == "Director" }.map { it.str("name") },
            ids?.str("imdb_id")?.ifEmpty { null }, ids?.str("wikidata_id")?.ifEmpty { null },
            (o.optJSONArray("production_countries")?.objects()?.map { it.str("iso_3166_1") }.orEmpty().ifEmpty { title(o, t.tv).countries })
                .map { c -> COUNTRIES.find { it.first == c }?.second ?: java.util.Locale.Builder().setRegion(c).build().getDisplayCountry(java.util.Locale.US) },
            Streaming.read(o.optJSONObject("watch/providers")?.optJSONObject("results")),
        )
    }

    /** P2603 = Kinopoisk ID, P1258 = Rotten Tomatoes ID. Only the public Wikidata item ID is sent. */
    suspend fun siteId(wikidata: String, property: String): String? =
        get("https://www.wikidata.org/w/api.php?action=wbgetclaims&format=json&entity=$wikidata&property=$property")
            .optJSONObject("claims")?.optJSONArray(property)?.optJSONObject(0)?.optJSONObject("mainsnak")
            ?.optJSONObject("datavalue")?.optString("value")?.ifEmpty { null }
}

/** Every site and service ID Wikidata has for a title, by property. */
suspend fun Api.claims(wikidata: String): Map<String, String> {
    val c = get("https://www.wikidata.org/w/api.php?action=wbgetentities&format=json&props=claims&ids=$wikidata").optJSONObject("entities")?.optJSONObject(wikidata)?.optJSONObject("claims") ?: return emptyMap()
    return c.keys().asSequence().mapNotNull { p ->
        val v = c.getJSONArray(p).objects().filter { it.str("rank") != "deprecated" }.maxByOrNull { it.str("rank") == "preferred" }?.optJSONObject("mainsnak")?.optJSONObject("datavalue")?.opt("value")
        (v as? String)?.let { p to it }
    }.toMap()
}

fun JSONObject.str(k: String): String = if (isNull(k)) "" else optString(k)
fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
fun JSONArray.ints() = (0 until length()).map { getInt(it) }

fun Title.toJson(): JSONObject = JSONObject().put("id", id).put("tv", tv).put(if (tv) "name" else "title", name).put(if (tv) "original_name" else "original_title", original)
    .put(if (tv) "first_air_date" else "release_date", date).put("poster_path", poster ?: JSONObject.NULL).put("vote_average", score).put("vote_count", votes).put("popularity", popularity)
    .put("genre_ids", JSONArray(genres)).put("overview", overview).put("origin_country", JSONArray(countries)).put("runtime", runtime).put("age", age)
    .put("keywords", JSONObject().put("keywords", JSONArray(keywords.map { JSONObject().put("id", it) })))

/** What TMDB's lists leave out about your own titles: country, tags, length and US age rating. Looked up once per title. */
class Facts(ctx: Context) {
    private class Fact(val at: Long, val countries: List<String>, val keywords: List<Int>, val runtime: Int, val age: String)
    private val file = File(ctx.filesDir, "facts.json")
    private val known = java.util.concurrent.ConcurrentHashMap<String, Fact>()
    private val lock = Mutex()

    init { runCatching { val o = JSONObject(file.readText()); o.keys().forEach { k -> val x = o.getJSONArray(k)
        known[k] = Fact(x.getLong(0), x.getJSONArray(1).let { a -> (0 until a.length()).map { a.getString(it) } }, x.getJSONArray(2).ints(), x.getInt(3), x.getString(4)) } } }

    fun attach(t: Title) = known[t.key]?.let { t.copy(countries = it.countries, keywords = it.keywords, runtime = it.runtime, age = it.age) } ?: t
    /** New titles often get their US rating late, so those are asked about again after a month. */
    fun missing(l: List<Title>): List<Title> { val now = System.currentTimeMillis(); val recent = java.time.LocalDate.now().minusYears(1).toString()
        return l.filter { t -> known[t.key]?.let { now - it.at > KEEP || it.age.isEmpty() && (t.date.isEmpty() || t.date > recent) && now - it.at > 30L * 24 * 3600 * 1000 } ?: true } }

    /** Saves after every part, so closing the app halfway loses little. [part] gets the number still to do. */
    suspend fun load(l: List<Title>, ids: (Title, String) -> Unit, part: suspend (Int) -> Unit) = lock.withLock {
        val todo = missing(l); var left = todo.size; if (left == 0) return@withLock
        part(left)
        for (some in todo.chunked(240)) {
            withContext(Dispatchers.IO) {
                some.map { t -> async {
                    val o = try { Api.tmdb("/3/${if (t.tv) "tv" else "movie"}/${t.id}", "append_to_response" to "keywords,external_ids," + if (t.tv) "content_ratings" else "release_dates") }
                        catch (e: HttpError) { if (e.code == 404) null else throw e }
                    val x = o?.let { Api.title(it, t.tv) }
                    known[t.key] = Fact(System.currentTimeMillis(), x?.countries.orEmpty(), x?.keywords.orEmpty(), x?.runtime ?: 0, x?.age.orEmpty())
                    o?.optJSONObject("external_ids")?.str("imdb_id")?.takeIf { it.isNotEmpty() }?.let { ids(t, it) }
                } }.awaitAll()
                val all = JSONObject(); known.forEach { (k, v) -> all.put(k, JSONArray().put(v.at).put(JSONArray(v.countries)).put(JSONArray(v.keywords)).put(v.runtime).put(v.age)) }
                val tmp = File(file.path + ".tmp"); tmp.writeText(all.toString()); tmp.renameTo(file)
            }
            left -= some.size; part(left)
        }
    }
}

/** A title in your watchlist or watched list. [at]: when you added or watched it (seconds). */
data class Entry(val t: Title, val ru: String, val at: Long, val rating: Int?) {
    val words = plain("${t.name} ${t.original} $ru ${t.year}")
}
fun plain(s: String) = s.lowercase().replace('ё', 'е')

/** Your lists, mirrored from TMDB: rated (1..10), watched without a rating (0), and the watchlist. */
class Library(ctx: Context, private val pending: () -> List<Job>) {
    private val file = File(ctx.filesDir, "library2.json")
    var seen: Map<String, Int> = emptyMap(); private set
    var want: Set<String> = emptySet(); private set
    private var titles: Map<String, Title> = emptyMap()
    private var ru: Map<String, String> = emptyMap()
    private var seenAt: Map<String, Long> = emptyMap()
    private var wantAt: Map<String, Long> = emptyMap()
    /** Watchlist changes: whether to add, when you did it, and whether TMDB has it. */
    private class Op(val on: Boolean, val at: Long, val sent: Boolean)
    private var ops: Map<String, Op> = emptyMap()
    /** Optional real dates from an add-on ("w m603 1490274240" per line: w added, s seen); TMDB only knows when something was put there. */
    private val shipped = runCatching { ctx.assets.open("dates.txt").bufferedReader().readLines() }.getOrDefault(emptyList()).filter { it.isNotBlank() }.associate { l -> l.substringBeforeLast(' ') to l.substringAfterLast(' ').toLong() }
    private val sending = Mutex()
    var loaded = false; private set
    /** The language to also find your titles in, besides English. */
    private val language = ADDON?.titleLanguage ?: ctx.resources.configuration.locales.let { l -> (0 until l.size()).map { l[it] } }.find { it.language != "en" }?.toLanguageTag()

    init {
        runCatching {
            val o = JSONObject(file.readText())
            fun <T> map(k: String, f: JSONObject.(String) -> T) = o.getJSONObject(k).let { x -> x.keys().asSequence().associateWith { x.f(it) } }
            seen = map("seen") { getInt(it) }; ru = map("ru") { getString(it) }; seenAt = map("seenAt") { getLong(it) }; wantAt = map("wantAt") { getLong(it) }
            ops = map("ops") { k -> getJSONObject(k).let { Op(it.getBoolean("on"), it.getLong("at"), it.getBoolean("sent")) } }
            titles = o.getJSONArray("titles").objects().map { Api.title(it, it.getBoolean("tv")) }.associateBy { it.key }
            want = o.getJSONArray("want").let { a -> (0 until a.length()).map { a.getString(it) } }.toSet()
            loaded = true
        }
    }

    private suspend fun save() = withContext(Dispatchers.IO) { synchronized(file) {
        val o = JSONObject().put("seen", JSONObject(seen)).put("ru", JSONObject(ru)).put("seenAt", JSONObject(seenAt)).put("wantAt", JSONObject(wantAt)).put("want", JSONArray(want))
            .put("ops", JSONObject().also { x -> ops.forEach { (k, v) -> x.put(k, JSONObject().put("on", v.on).put("at", v.at).put("sent", v.sent)) } })
            .put("titles", JSONArray(titles.values.map { it.toJson() }))
        val tmp = File(file.path + ".tmp"); tmp.writeText(o.toString()); tmp.renameTo(file)
    } }

    private suspend fun all(path: String, lang: String?): List<JSONObject> = coroutineScope {
        val first = Api.tmdb(path, "page" to 1, "language" to lang)
        val rest = (2..first.getInt("total_pages")).map { p -> async { Api.tmdb(path, "page" to p, "language" to lang) } }.awaitAll()
        (listOf(first) + rest).flatMap { it.getJSONArray("results").objects() }
    }

    private class Lists(val watched: List<JSONObject>, val movies: List<JSONObject>, val shows: List<JSONObject>, val wantMovies: List<JSONObject>, val wantShows: List<JSONObject>) {
        val each get() = watched.map { (it.str("media_type") == "tv") to it } + (movies + wantMovies).map { false to it } + (shows + wantShows).map { true to it }
    }
    private suspend fun lists(lang: String?) = coroutineScope {
        val acc = Account.account
        listOf("/4/list/${Account.list}", "/4/account/$acc/movie/rated", "/4/account/$acc/tv/rated", "/4/account/$acc/movie/watchlist", "/4/account/$acc/tv/watchlist")
            .map { async { all(it, lang) } }.awaitAll().let { Lists(it[0], it[1], it[2], it[3], it[4]) }
    }

    /** Replaces the local copy only when every page arrived, so a dropped connection can't un-watch things. */
    suspend fun refresh() {
        val l = try { lists(null) } catch (e: HttpError) { if (e.code != 404) throw e; Account.findList(); lists(null) } // the Watched list was deleted
        // TMDB doesn't say when something was added, only in which order. Small numbers keep that order and are shown without a date.
        val fresh = !loaded; val order = if (fresh) l.each.withIndex().associate { (i, x) -> (if (x.first) "t" else "m") + x.second.getInt("id") to i + 1L } else emptyMap()
        val now = System.currentTimeMillis() / 1000
        val rated = HashMap<String, Int>(); val made = HashMap<String, Long>()
        l.watched.forEach { rated[(if (it.str("media_type") == "tv") "t" else "m") + it.getInt("id")] = 0 }
        for ((k, x) in listOf("m" to l.movies, "t" to l.shows)) x.forEach { o ->
            val a = o.getJSONObject("account_rating"); rated[k + o.getInt("id")] = a.getDouble("value").toInt()
            runCatching { made[k + o.getInt("id")] = java.time.Instant.parse(a.getString("created_at")).epochSecond }
        }
        val known = l.each.map { (tv, o) -> Api.title(o, tv) }.associateBy { it.key }
        val names = if (language == null || known.keys.all { it in ru }) ru else ru + lists(language).each.associate { (tv, o) -> (if (tv) "t" else "m") + o.getInt("id") to o.str(if (tv) "name" else "title") }
        val wanted = (l.wantMovies.map { "m" + it.getInt("id") } + l.wantShows.map { "t" + it.getInt("id") }).toMutableSet()
        // From here on nothing suspends, so changes you make meanwhile can't get lost.
        // TMDB can lag behind a change made moments ago, and queued ones aren't there at all yet.
        pending().forEach { rated[it.key] = it.rating }
        ops = ops.filter { !it.value.sent || now - it.value.at < 600 }
        ops.forEach { (k, op) -> if (op.on) wanted += k else wanted -= k }
        titles = titles.filterKeys { it in rated || it in wanted } + known; ru = names; seen = rated; want = wanted
        seenAt = rated.keys.associateWith { seenAt[it] ?: shipped["s $it"] ?: made[it] ?: order[it] ?: now }
        wantAt = wanted.associateWith { wantAt[it] ?: shipped["w $it"] ?: order[it] ?: now }
        loaded = true; save()
    }

    suspend fun put(t: Title, rating: Int) {
        titles = titles + (t.key to t); seen = seen + (t.key to rating)
        if (t.key !in seenAt) seenAt = seenAt + (t.key to System.currentTimeMillis() / 1000)
        save()
    }

    suspend fun setWant(t: Title, on: Boolean) {
        val now = System.currentTimeMillis() / 1000
        titles = titles + (t.key to t); ops = ops + (t.key to Op(on, now, false))
        if (on) { want = want + t.key; wantAt = wantAt + (t.key to now) } else { want = want - t.key; wantAt = wantAt - t.key }
        save()
    }

    /** Sends watchlist changes to TMDB. Whatever fails stays queued for the next time. */
    suspend fun send() = sending.withLock {
        for ((k, op) in ops.filter { !it.value.sent }) {
            Api.want(k[0] == 't', k.drop(1).toInt(), op.on)
            if (ops[k] === op) { ops = ops + (k to Op(op.on, op.at, true)); save() }
        }
    }

    fun watched() = seen.mapNotNull { (k, n) -> titles[k]?.let { Entry(it, ru[k].orEmpty(), seenAt[k] ?: 0, n) } }
    fun wanted() = want.mapNotNull { k -> titles[k]?.let { Entry(it, ru[k].orEmpty(), wantAt[k] ?: 0, seen[k]) } }
}

/** Dark comedies TMDB hasn't tagged: a Wikidata list shipped with the app, plus your own tags. */
class DarkComedies(ctx: Context) {
    private val file = File(ctx.filesDir, "dark_details3.json")
    private var cache: Map<Int, Title>? = null
    private val prefs = ctx.getSharedPreferences("dark", Context.MODE_PRIVATE)
    private val shipped = ctx.assets.open("dark_comedy_ids.txt").bufferedReader().readLines().mapNotNull { it.trim().toIntOrNull() }.toSet()
    var mine: Set<Int> = prefs.getStringSet("mine", emptySet())!!.map { it.toInt() }.toSet(); private set
    val ids get() = shipped + mine

    fun toggle(t: Title) {
        mine = if (t.id in mine) mine - t.id else mine + t.id
        prefs.edit().putStringSet("mine", mine.map { it.toString() }.toSet()).apply()
    }

    private val lock = Mutex()

    suspend fun titles(): List<Title> = lock.withLock { withContext(Dispatchers.IO) {
        val fresh = System.currentTimeMillis() - file.lastModified() < 30L * 24 * 3600 * 1000
        val have = cache ?: runCatching { if (fresh) JSONArray(file.readText()).objects().associate { it.getInt("id") to Api.title(it, false) } else emptyMap() }.getOrDefault(emptyMap())
        val missing = ids.filter { it !in have }
        if (missing.isEmpty()) { cache = have; return@withContext ids.mapNotNull { have[it] } }
        val got = coroutineScope { missing.map { id -> async {
            try { Api.tmdb("/3/movie/$id", "append_to_response" to "keywords,release_dates") } catch (e: HttpError) { if (e.code == 404) null else throw e }
        } }.awaitAll() }.filterNotNull().map { Api.title(it, false) }
        val all = have + got.associateBy { it.id }
        file.writeText(JSONArray(all.values.map { it.toJson() }).toString()); cache = all
        ids.mapNotNull { all[it] }
    } }
}
