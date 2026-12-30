package dev.moviefinder

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

const val REGION = "US"

/**
 * A streaming service. [ids]: its TMDB numbers (one per plan). [idProperty] and [page]: the service's own movie ID on Wikidata and the link it goes in.
 * [search]: a link that opens the app's search with the title filled in. [open]: used when a search can't be filled in; the title is copied instead.
 */
class Service(val name: String, val ids: List<Int>, val pkg: String? = null, val idProperty: String? = null, val page: String? = null, val search: String? = null, val open: String? = null)

// Links were tried on the phone: Prime's movie links fail, and Prime, Apple TV, Hulu and Peacock ignore a search text.
val SERVICES = listOf(
    Service("Netflix", listOf(8, 1796, 175), "com.netflix.mediaclient", "P1874", "https://www.netflix.com/title/%s", "https://www.netflix.com/search?q=%s"),
    Service("Prime Video", listOf(9, 2100, 613), "com.amazon.avod.thirdpartyclient", open = "https://app.primevideo.com/search"),
    Service("Disney+", listOf(337), "com.disney.disneyplus", "P13902", "https://www.disneyplus.com/browse/%s", "https://www.disneyplus.com/search?q=%s"),
    Service("Hulu", listOf(15), "com.hulu.plus"),
    Service("HBO Max", listOf(1899), "com.wbd.stream", "P8298", "https://play.hbomax.com/%s"),
    Service("Apple TV", listOf(350), "com.apple.atve.androidtv.appletv", "P9586", "https://tv.apple.com/movie/%s", open = "https://tv.apple.com/search"),
    Service("Peacock", listOf(386, 387), "com.peacocktv.peacockandroid"),
    Service("Paramount+", listOf(2303, 2616), "com.cbs.app"),
    Service("Tubi", listOf(73), "com.tubitv", search = "https://tubitv.com/search/%s"),
    Service("Roku Channel", listOf(207)), Service("Pluto TV", listOf(300), "tv.pluto.android"), Service("Plex", listOf(538), "com.plexapp.android"),
    Service("YouTube Free", listOf(235), "com.google.android.youtube", search = "https://www.youtube.com/results?search_query=%s"),
    Service("Kanopy", listOf(191), "com.kanopy"), Service("Hoopla", listOf(212), "com.hoopladigital.android"), Service("Crunchyroll", listOf(283), "com.crunchyroll.crunchyroid"),
    Service("Starz", listOf(43), "com.bydeluxe.d3.android.program.starz"), Service("MGM+", listOf(34), "com.epix.epix.now"), Service("AMC+", listOf(526)), Service("Shudder", listOf(99)), Service("MUBI", listOf(11), "com.mubi"),
)
/** Shops: the same apps, under other numbers. They never count as "included". */
private val SHOPS = mapOf(10 to "Prime Video", 2 to "Apple TV", 192 to "YouTube Free")
private val BY_ID = SERVICES.flatMap { s -> s.ids.map { it to s } }.toMap()

/** One logo in the "Where to watch" box. */
class Offer(val id: Int, val name: String, val logo: String, label: String? = null) {
    /** An extra way to open a title that another service has; it doesn't count for the filters. */
    val shortcut = label != null
    val service = BY_ID[id]
    val label = label ?: service?.name ?: name
    private val app = service ?: SHOPS[id]?.let { n -> SERVICES.find { it.name == n } }

    /** Best link first: the exact page, then a filled-in search, then the app with the title copied, then TMDB's page. */
    fun open(ctx: Context, t: Title, claims: Map<String, String>, tmdbPage: String) {
        val s = app
        val q = if (s?.name == "Tubi") simple(t.name) else Uri.encode(t.name)
        val exact = s?.idProperty?.let { claims[it] }?.let { id -> s.page?.format(id) }
        val link = exact ?: s?.search?.format(q)
        if (link != null) {
            if (ctx.start(Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(s!!.pkg)) || ctx.start(Intent(Intent.ACTION_VIEW, Uri.parse(link)))) return
        } else if (s?.pkg != null) {
            val i = s.open?.let { Intent(Intent.ACTION_VIEW, Uri.parse(it)).setPackage(s.pkg) } ?: ctx.packageManager.getLaunchIntentForPackage(s.pkg)
            if (i != null && ctx.start(i)) {
                ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("title", t.name))
                Toast.makeText(ctx, "Title copied. Paste it into ${s.name}'s search.", Toast.LENGTH_LONG).show()
                return
            }
        }
        ctx.start(Intent(Intent.ACTION_VIEW, Uri.parse(tmdbPage)))
    }
}
/** Tubi shows encoded characters as they are ("Hot%20Summer"), so it gets plain letters joined by hyphens. */
fun simple(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(Regex("[\\p{M}'’]"), "").replace("&", " and ")
    .split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.joinToString("-")

private fun Context.start(i: Intent) = try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (e: ActivityNotFoundException) { false }

class Offers(val page: String, val included: List<Offer>, val free: List<Offer>, val buy: List<Offer>) {
    val empty get() = included.isEmpty() && free.isEmpty() && buy.isEmpty()
}

object Streaming {
    fun read(results: JSONObject?): Offers? {
        val o = results?.optJSONObject(REGION) ?: return null
        fun of(vararg kinds: String): List<Offer> = kinds.flatMap { o.optJSONArray(it)?.objects().orEmpty() }.sortedBy { it.optInt("display_priority", 999) }
            .map { Offer(it.getInt("provider_id"), it.str("provider_name"), it.str("logo_path")) }.distinctBy { it.service?.name ?: it.name }
        val inc = of("flatrate").toMutableList()
        // The Disney+ app also plays Hulu's titles, but listings only name Hulu.
        val hulu = inc.indexOfFirst { it.service?.name == "Hulu" }
        if (hulu >= 0 && inc.none { it.service?.name == "Disney+" }) inc.add(hulu, Offer(337, "Disney Plus", "/5eZ872CghnHFLB1j8grszbrx0dx.png", "Disney+ (Hulu)"))
        val names = inc.map { it.service?.name ?: it.name }.toSet()
        return Offers(o.str("link"), inc, of("free", "ads").filter { (it.service?.name ?: it.name) !in names }, of("rent", "buy"))
    }

    fun installed(ctx: Context) = SERVICES.filter { s -> s.pkg != null && ctx.packageManager.getLaunchIntentForPackage(s.pkg) != null && s.name != "YouTube Free" }.map { it.name }.toSet()
}

/** Which services have a title at no extra cost. Kept for three days, for the filters on your lists. */
class Availability(ctx: Context) {
    private val file = File(ctx.filesDir, "streaming.json")
    private val known = ConcurrentHashMap<String, Pair<Long, Set<String>>>()

    init { runCatching { val o = JSONObject(file.readText()); o.keys().forEach { k -> val a = o.getJSONArray(k); known[k] = a.getLong(0) to (1 until a.length()).map { a.getString(it) }.toSet() } } }

    private fun fresh(t: Title) = known[t.key]?.let { System.currentTimeMillis() - it.first < 3L * 24 * 3600 * 1000 } == true
    fun knows(l: List<Title>) = l.all(::fresh)
    fun on(t: Title, services: Set<String>) = known[t.key]?.second?.any { it in services } == true

    suspend fun load(list: List<Title>) = coroutineScope {
        val todo = list.filter { !fresh(it) }; if (todo.isEmpty()) return@coroutineScope
        todo.map { t -> async {
            val r = Api.tmdb("/3/${if (t.tv) "tv" else "movie"}/${t.id}/watch/providers")
            val o = Streaming.read(r.optJSONObject("results"))
            known[t.key] = System.currentTimeMillis() to (o?.included.orEmpty() + o?.free.orEmpty()).filter { !it.shortcut }.mapNotNull { it.service?.name }.toSet()
        } }.awaitAll()
        withContext(Dispatchers.IO) { synchronized(file) { file.writeText(JSONObject().also { o -> known.forEach { (k, v) -> o.put(k, JSONArray().put(v.first).also { a -> v.second.forEach { a.put(it) } }) } }.toString()) } }
    }
}
