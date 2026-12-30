package dev.moviefinder

import android.app.Application
import android.util.Log
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import java.time.LocalDate

/** [ids]: the first is the main TMDB keyword; the others are duplicates of it. */
data class Sub(val name: String, val ids: List<Int>)
val DARK = Sub("Dark comedy", listOf(10123, 383021))
val SUBS = listOf(
    DARK, Sub("Psychological thriller", listOf(12565)), Sub("Suspense", listOf(288394, 314730)), Sub("Satire", listOf(8201)),
    Sub("Whodunit", listOf(12570)), Sub("Neo-noir", listOf(207268)), Sub("Slasher", listOf(12339)), Sub("Folk horror", listOf(209568)), Sub("Mockumentary", listOf(11800)),
)
val MOVIE_GENRES = listOf(28 to "Action", 12 to "Adventure", 16 to "Animation", 35 to "Comedy", 80 to "Crime", 99 to "Documentary", 18 to "Drama", 10751 to "Family", 14 to "Fantasy", 36 to "History", 27 to "Horror", 10402 to "Music", 9648 to "Mystery", 10749 to "Romance", 878 to "Sci-Fi", 53 to "Thriller", 10752 to "War", 37 to "Western")
val TV_GENRES = listOf(10759 to "Action & Adventure", 16 to "Animation", 35 to "Comedy", 80 to "Crime", 99 to "Documentary", 18 to "Drama", 10751 to "Family", 10762 to "Kids", 9648 to "Mystery", 10764 to "Reality", 10765 to "Sci-Fi & Fantasy", 10768 to "War & Politics", 37 to "Western")
val GENRE_NAMES = (MOVIE_GENRES + TV_GENRES).toMap()
val COUNTRIES = listOf("US" to "USA", "GB" to "UK", "FR" to "France", "DE" to "Germany", "IT" to "Italy", "ES" to "Spain", "KR" to "South Korea", "JP" to "Japan", "RU" to "Russia", "SU" to "USSR", "DK" to "Denmark", "SE" to "Sweden", "NO" to "Norway", "CA" to "Canada", "AU" to "Australia", "IN" to "India",
    "CN" to "China", "HK" to "Hong Kong", "TR" to "Turkey", "PL" to "Poland", "BR" to "Brazil", "MX" to "Mexico", "AR" to "Argentina", "TH" to "Thailand", "IE" to "Ireland", "NZ" to "New Zealand", "FI" to "Finland", "BE" to "Belgium")

val MOVIE_AGES = listOf("G", "PG", "PG-13", "R", "NC-17")
val TV_AGES = listOf("TV-Y", "TV-Y7", "TV-G", "TV-PG", "TV-14", "TV-MA")

const val NO_AGE = "No US rating"
/** Movies and series use different genres for some of the same things. Your lists mix both, so there one name covers all. */
private val SAME = listOf(setOf(28, 10759), setOf(12, 10759), setOf(878, 10765), setOf(14, 10765), setOf(10752, 10768))
val LIST_GENRES = MOVIE_GENRES + TV_GENRES.filter { it.first == 10762 || it.first == 10764 }
private fun Title.has(genre: Int) = genre in genres || SAME.any { genre == it.first() && it.last() in genres }

/** Whose scores and vote counts the filters and sorting use. */
enum class Source(val label: String, val votes: Int, val steps: List<Int>) {
    IMDB("IMDb", 1000, listOf(0, 100, 1000, 5000, 25000, 100000)), TMDB("TMDB", 100, listOf(0, 20, 100, 500, 2000, 10000));
    fun score(t: Title) = if (this == IMDB) t.imScore else t.score
    fun votes(t: Title) = if (this == IMDB) t.imVotes else t.votes
}

enum class Sort(val label: String) { POPULAR("Popular"), SCORE("Highest score"), VOTES("Most votes"), NEWEST("Newest") }

data class Filters(
    val tv: Boolean = false, val genres: Set<Int> = emptySet(), val noGenres: Set<Int> = emptySet(),
    val subs: Set<Sub> = emptySet(), val noSubs: Set<Sub> = emptySet(),
    val from: Int? = null, val to: Int? = null, val source: Source = Source.IMDB, val score: Double = 0.0, val votes: Int = source.votes, val country: String? = null, val noCountries: Set<String> = emptySet(), val shorts: Boolean = false, val services: Set<String> = emptySet(), val ages: Set<String> = emptySet(),
    val sort: Sort = Sort.POPULAR, val hideSeen: Boolean = true,
    /** For the Watchlist and Watched tabs. [both]: movies and series together; [unrated]: only watched without a rating. */
    val list: Boolean = false, val both: Boolean = false, val mineFrom: Int = 1, val mineTo: Int = 10, val unrated: Boolean = false,
) {
    val rates get() = mineFrom > 1 || mineTo < 10 || unrated
    fun type(movies: Boolean, series: Boolean) = copy(both = movies == series, tv = series && !movies,
        ages = if (movies == series) ages else ages.filter { it == NO_AGE || it in (if (series) TV_AGES else MOVIE_AGES) }.toSet())

    /** The same rules for a title in your lists. Services are checked separately, because they have to be looked up. */
    fun fits(e: Entry, dark: Set<Int>): Boolean {
        val t = e.t; val y = t.year.toIntOrNull()
        fun tagged(s: Sub) = s.ids.any { it in t.keywords } || (s == DARK && !t.tv && t.id in dark)
        return (both || t.tv == tv) && genres.all { t.has(it) } && noGenres.none { t.has(it) } && subs.all(::tagged) && noSubs.none(::tagged) &&
            (from == null || (y != null && y >= from)) && (to == null || (y != null && y <= to)) && rated(t) &&
            (country == null || country in t.countries) && noCountries.none { it in t.countries } && (shorts || t.tv || t.runtime == 0 || t.runtime >= 40) &&
            (ages.isEmpty() || t.age.ifEmpty { NO_AGE } in ages) &&
            (if (unrated) e.rating == 0 else !rates || (e.rating ?: 0) in mineFrom..mineTo)
    }

    val count get() = genres.size + noGenres.size + subs.size + noSubs.size + listOf(from != null, to != null, score > 0, votes != (if (list) 0 else source.votes), country != null, shorts != list, services.isNotEmpty(), ages.isNotEmpty(), rates).count { it } + noCountries.size
    /** Kept across restarts: Android may close the app while you're in Kinopoisk or YouTube. */
    fun save(): String = org.json.JSONObject().put("tv", tv).put("g", org.json.JSONArray(genres)).put("ng", org.json.JSONArray(noGenres))
        .put("s", org.json.JSONArray(subs.map { it.ids[0] })).put("ns", org.json.JSONArray(noSubs.map { it.ids[0] }))
        .put("from", from).put("to", to).put("source", source.name).put("score", score).put("votes", votes).put("country", country).put("noCountries", org.json.JSONArray(noCountries)).put("shorts", shorts).put("services", org.json.JSONArray(services)).put("ages", org.json.JSONArray(ages)).put("sort", sort.name).put("hide", hideSeen).put("list", list).put("both", both).put("mineFrom", mineFrom).put("mineTo", mineTo).put("unrated", unrated).toString()
    companion object {
        /** Everything you put in a list yourself is shown until you filter it: no minimum votes, shorts included. */
        fun forList() = Filters(votes = 0, shorts = true, hideSeen = false, list = true, both = true)
        fun parse(j: String): Filters {
            val o = org.json.JSONObject(j); fun subs(k: String) = o.getJSONArray(k).ints().mapNotNull { id -> SUBS.find { it.ids[0] == id } }.toSet()
            val src = Source.entries.find { it.name == o.str("source") }
            return Filters(o.getBoolean("tv"), o.getJSONArray("g").ints().toSet(), o.getJSONArray("ng").ints().toSet(), subs("s"), subs("ns"),
                if (o.has("from")) o.getInt("from") else null, if (o.has("to")) o.getInt("to") else null, src ?: Source.IMDB, o.getDouble("score"), if (src == null) Source.IMDB.votes else o.getInt("votes"),
                o.str("country").ifEmpty { null }, o.optJSONArray("noCountries")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty().toSet(), o.optBoolean("shorts"), o.optJSONArray("services")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty().toSet(), o.optJSONArray("ages")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty().toSet(), Sort.valueOf(o.getString("sort")), o.getBoolean("hide"), o.optBoolean("list"), o.optBoolean("both"), o.optInt("mineFrom", 1), o.optInt("mineTo", 10), o.optBoolean("unrated"))
        }
    }

    fun order(t: Title): Comparable<*> = when (sort) { Sort.POPULAR -> t.popularity; Sort.SCORE -> if (source == Source.IMDB) t.imScore + t.imVotes / 1e8 else t.score; Sort.VOTES -> source.votes(t); Sort.NEWEST -> t.date }
    /** TMDB can't sort by IMDb, so for these the app collects the matches and ranks them itself. */
    val ranked get() = source == Source.IMDB && (sort == Sort.SCORE || sort == Sort.VOTES)
    fun rated(t: Title) = source.score(t) >= score && source.votes(t) >= votes
    /** Titles with many IMDb votes nearly always have a few on TMDB, so this skips pages of unknown ones. */
    val floor get() = if (source == Source.TMDB) votes else minOf(votes / 200, 20)
    val path get() = if (tv) "/3/discover/tv" else "/3/discover/movie"

    /** TMDB can't leave a country out, so the app also asks for that country's titles and removes them. */
    val banned get() = when { noCountries.isEmpty() -> emptyList(); country != null -> noCountries.map { "$country,$it" }; else -> listOf(noCountries.joinToString("|")) }

    fun query(page: Int, origin: String? = country): Array<Pair<String, Any?>> {
        val d = if (tv) "first_air_date" else "primary_release_date"
        val today = LocalDate.now().toString()
        val until = to?.let { minOf("$it-12-31", today) } ?: today
        val by = if (ranked) "vote_count" else when (sort) { Sort.POPULAR -> "popularity"; Sort.SCORE -> "vote_average"; Sort.VOTES -> "vote_count"; Sort.NEWEST -> d }
        val yes = if (subs.size == 1) subs.first().ids.joinToString("|") else subs.joinToString(",") { it.ids.first().toString() }
        return arrayOf("page" to page, "sort_by" to "$by.desc", "with_genres" to genres.joinToString(",").ifEmpty { null },
            "without_genres" to noGenres.joinToString(",").ifEmpty { null }, "with_keywords" to yes.ifEmpty { null },
            "without_keywords" to noSubs.flatMap { it.ids }.joinToString(",").ifEmpty { null },
            "$d.gte" to from?.let { "$it-01-01" }, "$d.lte" to until, "vote_average.gte" to score.takeIf { it > 0 && source == Source.TMDB },
            "vote_count.gte" to floor.takeIf { it > 0 }, "with_origin_country" to origin,
            "with_runtime.gte" to 40.takeIf { !shorts && !tv },
            "certification_country" to "US".takeIf { ages.isNotEmpty() }, "certification" to ages.joinToString("|").ifEmpty { null },
            "watch_region" to REGION.takeIf { services.isNotEmpty() }, "with_watch_monetization_types" to "flatrate|free|ads".takeIf { services.isNotEmpty() },
            "with_watch_providers" to SERVICES.filter { it.name in services }.flatMap { it.ids }.joinToString("|").ifEmpty { null })
    }

    /** The same rules, applied on the phone to dark comedies that TMDB hasn't tagged. */
    fun accepts(t: Title): Boolean {
        val y = t.year.toIntOrNull() ?: return false
        return t.tv == tv && t.genres.containsAll(genres) && noGenres.none { it in t.genres } &&
            subs.all { s -> s == DARK || s.ids.any { it in t.keywords } } && noSubs.none { s -> s == DARK || s.ids.any { it in t.keywords } } &&
            (from == null || y >= from) && (to == null || y <= to) && t.date <= LocalDate.now().toString() &&
            rated(t) && (country == null || country in t.countries) && noCountries.none { it in t.countries } && (shorts || t.runtime == 0 || t.runtime >= 40) && (ages.isEmpty() || t.age in ages)
    }
}

private const val MAX_PAGES = 150 // 3,000 titles

/** The few movies with several US ratings (other cuts, re-releases), by their first one. TMDB would find them under any of them. */
private class Ages(private val prefs: android.content.SharedPreferences) {
    private val lock = kotlinx.coroutines.sync.Mutex()
    private var known: Map<Int, String>? = null
    suspend fun mixed(): Map<Int, String> { lock.lock(); try {
        known?.let { return it }
        if (System.currentTimeMillis() - prefs.getLong("agesAt", 0) < 30L * 24 * 3600 * 1000) {
            val o = org.json.JSONObject(prefs.getString("ages", "{}")!!)
            return o.keys().asSequence().associate { it.toInt() to o.getString(it) }.also { known = it }
        }
        val pairs = MOVIE_AGES.flatMapIndexed { i, a -> MOVIE_AGES.drop(i + 1).map { "$a,$it" } }
        return coroutineScope {
            val ids = pairs.map { p -> async {
                suspend fun page(n: Int) = Api.tmdb("/3/discover/movie", "certification_country" to "US", "certification" to p, "page" to n)
                val first = page(1); (listOf(first) + (2..first.optInt("total_pages")).map { page(it) }).flatMap { it.getJSONArray("results").objects() }.map { it.getInt("id") }
            } }.awaitAll().flatten().toSet()
            ids.map { id -> async { id to Api.age(org.json.JSONObject().put("release_dates", Api.tmdb("/3/movie/$id/release_dates"))) } }.awaitAll().toMap()
        }.also { known = it; prefs.edit().putString("ages", org.json.JSONObject(it.mapKeys { e -> e.key.toString() }).toString()).putLong("agesAt", System.currentTimeMillis()).apply() }
    } finally { lock.unlock() } }
}

/** Titles from excluded countries, and movies whose first rating isn't one you chose. They come in the same order as the search itself, so page N of these covers page N of the search. */
private class Bans(private val f: Filters, private val ages: Ages) {
    private val done = f.banned.associateWith { 0 }.toMutableMap(); private val pages = f.banned.associateWith { 1 }.toMutableMap()
    val ids = HashSet<Int>(); var total = 0; private set
    suspend fun upTo(page: Int) = coroutineScope {
        if (f.ages.isNotEmpty() && !f.tv) ages.mixed().forEach { (id, a) -> if (a !in f.ages) ids += id }
        for (c in f.banned) {
            if (done[c] == 0) Api.tmdb(f.path, *f.query(1, c)).let { pages[c] = it.optInt("total_pages"); total += it.optInt("total_results"); read(it); done[c] = 1 }
            val to = minOf(page, pages[c]!!, 500)
            (done[c]!! + 1..to).map { p -> async { Api.tmdb(f.path, *f.query(p, c)) } }.awaitAll().forEach(::read)
            done[c] = maxOf(done[c]!!, to)
        }
    }
    private fun read(o: org.json.JSONObject) = o.getJSONArray("results").objects().forEach { ids += it.getInt("id") }
    fun left(all: Int) = if (all >= 20000) all else (all - total).coerceAtLeast(0)
}

class SearchModel(app: Application) : AndroidViewModel(app) {
    val jobs = Jobs(app)
    private val library = Library(app) { jobs.list.filter { it.steps[Tmdb.id]?.state != State.DONE || System.currentTimeMillis() - it.time < 600_000 } }
    var onQueued: () -> Unit = {}
    val links = Links(app)
    val streaming = Availability(app)
    /** Services you have. Starts with the ones whose apps are installed; you can change it in Settings. */
    var mine by mutableStateOf(app.getSharedPreferences("search", android.content.Context.MODE_PRIVATE).getStringSet("mine", null)?.toSet() ?: Streaming.installed(app)); private set
    fun chooseMine(s: Set<String>) {
        val was = mine; mine = s; for (x in listOf(watchlist, watchedList)) if (was.isNotEmpty() && x.filters.services == was) x.update(x.filters.copy(services = s))
        prefs.edit().putStringSet("mine", s).apply()
        if (was.isNotEmpty() && filters.services == was) update(filters.copy(services = s)) // "My services" is on: keep it in step
    }
    /** Dark comedies TMDB hasn't tagged also have to be checked against the chosen services. */
    private suspend fun streamable(f: Filters, l: List<Title>) = if (f.services.isEmpty()) l else { streaming.load(l); l.filter { streaming.on(it, f.services) } }
    val imdb = Imdb(app)
    private val dark = DarkComedies(app)
    private val prefs = app.getSharedPreferences("search", android.content.Context.MODE_PRIVATE)
    private val ages = Ages(prefs)
    private val facts = Facts(app)
    /** Titles in your lists whose details are still to be looked up. */
    var factsLeft by mutableIntStateOf(0); private set
    val watchlist = Shelf(false, prefs); val watchedList = Shelf(true, prefs)
    val darkIds get() = dark.ids
    private suspend fun learnFacts() = try {
        facts.load((library.watched() + library.wanted()).map { it.t }.distinctBy { it.key }, { t, id -> imdb.learn(t, id) }) { factsLeft = it; publish() }
    } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("MovieSync", "title details continue at the next start", e) }
    var filters by mutableStateOf(runCatching { Filters.parse(prefs.getString("filters", null)!!) }.getOrDefault(Filters())); private set
    var text by mutableStateOf(""); private set
    val items = mutableStateListOf<Title>()
    var loading by mutableStateOf(false); private set
    var end by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var hidden by mutableIntStateOf(0); private set
    /** Matches according to TMDB, before IMDb scores and watched titles are taken into account. */
    var about by mutableStateOf<Int?>(null); private set
    /** 0..1 while matches are being collected and ranked, otherwise null. */
    var progress by mutableStateOf<Float?>(null); private set
    var seen by mutableStateOf(library.seen); private set
    var want by mutableStateOf(library.want); private set
    var watched by mutableStateOf<List<Entry>>(emptyList()); private set
    var wanted by mutableStateOf<List<Entry>>(emptyList()); private set
    // Remembered here so that switching tabs keeps your place in the results.
    var scrolledFor: Any? = null; var moved = false
    var libraryError by mutableStateOf<String?>(null); private set
    var myDark by mutableStateOf(dark.mine); private set
    val tooBroad get() = filters.ranked && (about ?: 0) > MAX_PAGES * 20
    private var job: kotlinx.coroutines.Job? = null
    private var page = 0
    private val shown = HashSet<String>()
    private var extras: MutableList<Title>? = null
    private var bans: Bans? = null

    /** Brings the screens up to date with the library. */
    private suspend fun publish() {
        seen = library.seen; want = library.want
        suspend fun scored(l: List<Entry>) = imdb.attach(l.map { facts.attach(it.t) }, false).zip(l) { t, e -> e.copy(t = t) }
        withContext(Dispatchers.Default) { scored(library.watched()) to scored(library.wanted()) }.let { (a, b) -> watched = a; wanted = b }
    }

    fun setWant(t: Title, on: Boolean) = viewModelScope.launch { library.setWant(t, on); publish(); sendWants(); learnFacts() }
    private suspend fun sendWants() = try { library.send() } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("MovieSync", "watchlist change waits for the next start", e) }

    init {
        viewModelScope.launch { publish() }
        refreshLibrary()
        viewModelScope.launch { val had = imdb.ready; imdb.refresh(); publish(); if (!had && imdb.ready) restart() }
    }

    fun updateImdb() { viewModelScope.launch { imdb.refresh(true); publish(); if (imdb.problem == null) restart() } }

    /** You confirmed which page is this title ([f]), or that none of them is (null). */
    fun choose(j: Job, s: String, f: Found?) {
        if (f != null) links.put(j.key, s, f.url)
        jobs.set(j.time, s, if (f != null) Step() else Step(State.SKIPPED, "not found there")); onQueued()
    }

    /** [rating] 0 means watched without a rating. */
    fun rate(t: Title, rating: Int) {
        jobs.add(t, rating)
        viewModelScope.launch {
            library.put(t, rating)
            if (t.key in library.want) library.setWant(t, false) // seen now, so it leaves the watchlist
            publish(); sendWants(); learnFacts()
        }
        if (filters.hideSeen && text.isBlank()) items.removeAll { it.key == t.key }
        onQueued()
    }

    fun refreshLibrary() {
        val first = !library.loaded
        if (first) loading = true else restart()
        viewModelScope.launch {
            try { sendWants(); library.refresh(); libraryError = null; val changed = seen != library.seen; publish()
                if (!first && changed && filters.hideSeen && text.isBlank()) items.removeAll { it.key in seen }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                libraryError = if (first) "Couldn't load your watched list, so watched titles aren't hidden yet." else "Using your last saved watched list."
            }
            if (first) restart()
            launch { learnFacts() }
            // Fetch the extra dark comedies early, so the first search for them is quick.
            try { dark.titles() } catch (e: CancellationException) { throw e } catch (e: Exception) { }
        }
    }

    fun update(f: Filters) { if (f != filters) { filters = f; prefs.edit().putString("filters", f.save()).apply(); restart() } }
    fun search(s: String) { text = s; restart(if (s.isBlank()) 0 else 400) }
    fun toggleDark(t: Title) { dark.toggle(t); myDark = dark.mine; if (DARK in filters.subs || DARK in filters.noSubs) restart() }
    fun retry() { error = null; if (page == 0) restart() else more() }

    /** For the counter on the filter sheet. */
    suspend fun count(f: Filters): Int = coroutineScope {
        val bans = Bans(f, ages); val b = async { bans.upTo(1) }
        val n = Api.tmdb(f.path, *f.query(1)).optInt("total_results"); b.await(); bans.left(n)
    }

    private fun restart(wait: Long = 0) {
        job?.cancel(); items.clear(); shown.clear(); page = 0; extras = null; bans = null; end = false; error = null; hidden = 0; loading = false; about = null; progress = null
        more(wait)
    }

    private fun best(f: Filters) = Comparator<Title> { a, b -> @Suppress("UNCHECKED_CAST") compareValues(f.order(b) as Comparable<Any>, f.order(a) as Comparable<Any>) }

    /** Collects the matches a few pages at a time, showing the best so far. */
    private suspend fun rank(f: Filters) = coroutineScope {
        val start = System.currentTimeMillis()
        val extra = if (DARK in f.subs && !f.tv) async { streamable(f, imdb.attach(dark.titles()).filter(f::accepts)) } else null
        val bans = Bans(f, ages); val b = async { bans.upTo(1) }
        val first = Api.tmdb(f.path, *f.query(1)); b.await(); about = bans.left(first.optInt("total_results"))
        val pages = minOf(first.optInt("total_pages"), MAX_PAGES)
        fun read(o: org.json.JSONObject) = o.getJSONArray("results").objects().map { Api.title(it, f.tv) }.filter { f.tv || DARK !in f.noSubs || it.id !in dark.ids }
        val all = LinkedHashMap<String, Title>()
        suspend fun show(new: List<Title>) {
            val list = withContext(Dispatchers.Default) { new.forEach { all[it.key] = it }; all.values.filter { f.rated(it) && it.id !in bans.ids }.sortedWith(best(f)) }
            val keep = if (f.hideSeen) list.filter { it.key !in seen } else list
            hidden = list.size - keep.size
            androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot { items.clear(); items.addAll(keep) }
        }
        progress = 0f; show(imdb.attach(read(first), false))
        Log.i("MovieSearch", "first results after ${System.currentTimeMillis() - start} ms, $about matches")
        for (part in (2..pages).chunked(24)) {
            val b = async { bans.upTo(part.last()) }
            val got = part.map { p -> async { read(Api.tmdb(f.path, *f.query(p))) } }.awaitAll().flatten()
            b.await(); show(imdb.attach(got, false))
            progress = part.last().toFloat() / pages
        }
        extra?.let { show(it.await()) }
        // Last, the few titles whose IMDb ID isn't known yet.
        val rest = all.values.filter { !imdb.linked(it) }
        if (rest.isNotEmpty()) show(imdb.attach(rest))
        progress = null; end = true
        Log.i("MovieSearch", "$pages pages, ${all.size} titles, ${rest.size} looked up, ${items.size} shown in ${System.currentTimeMillis() - start} ms")
    }

    fun more(wait: Long = 0) {
        if (loading || end || error != null) return
        loading = true
        job = viewModelScope.launch {
            try {
                delay(wait)
                val f = filters; val q = text.trim(); var added = 0; var tries = 0
                if (q.isEmpty() && f.source == Source.IMDB && !imdb.ready) {
                    error = if (imdb.busy) "Getting IMDb scores, a few seconds…" else "IMDb scores aren't on this phone yet. Get them in Settings (9 MB), or they arrive by themselves on Wi-Fi."
                    loading = false; return@launch
                }
                if (q.isEmpty() && f.ranked) { rank(f); loading = false; return@launch }
                if (q.isEmpty() && DARK in f.subs && !f.tv && extras == null)
                    extras = streamable(f, (if (f.source == Source.IMDB) imdb.attach(dark.titles()) else dark.titles()).filter(f::accepts)).sortedWith(best(f)).toMutableList()
                // Hidden titles can empty a whole page, so keep going until there is something to show.
                while (added < 12 && !end && tries++ < 30) {
                    val p = page + 1
                    val o = if (q.isEmpty()) Api.tmdb(f.path, *f.query(p)) else Api.tmdb("/3/search/multi", "query" to q, "page" to p)
                    val ban = if (q.isEmpty() && (f.noCountries.isNotEmpty() || f.ages.isNotEmpty())) (bans ?: Bans(f, ages).also { bans = it }).also { it.upTo(p + 1) } else null
                    if (q.isEmpty()) about = o.optInt("total_results").let { ban?.left(it) ?: it }
                    var got = o.getJSONArray("results").objects().filter { q.isEmpty() || it.str("media_type") in setOf("movie", "tv") }
                        .map { Api.title(it, if (q.isEmpty()) f.tv else it.str("media_type") == "tv") }
                    val last = p >= minOf(o.optInt("total_pages"), 500)
                    if (q.isEmpty()) {
                        if (DARK in f.noSubs && !f.tv) got = got.filter { it.id !in dark.ids }
                        extras?.let { x ->
                            val edge = got.lastOrNull()
                            val take = if (last || edge == null) x.toList() else x.takeWhile { best(f).compare(it, edge) <= 0 }
                            x.subList(0, take.size).clear()
                            if (take.isNotEmpty()) got = (got + take).sortedWith(best(f))
                        }
                    }
                    page = p; end = last
                    if (imdb.ready) got = imdb.attach(got)
                    if (q.isEmpty()) got = got.filter { f.rated(it) && ban?.ids?.contains(it.id) != true }
                    for (t in got) if (shown.add(t.key)) { if (q.isEmpty() && f.hideSeen && t.key in seen) hidden++ else { items.add(t); added++ } }
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { progress = null; error = if (e is HttpError) e.message else "No connection to TMDB" }
            loading = false
        }
    }
}
