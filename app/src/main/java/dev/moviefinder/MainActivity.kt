package dev.moviefinder

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import java.time.Year
import java.util.Locale

private val Scheme = darkColorScheme(primary = Color(0xFFFFB020), onPrimary = Color(0xFF241900), secondaryContainer = Color(0xFF4A3610), onSecondaryContainer = Color(0xFFFFDDA6),
    background = Color(0xFF121316), surface = Color(0xFF121316), surfaceContainerLow = Color(0xFF1B1D22), surfaceContainer = Color(0xFF1F2127), surfaceContainerHigh = Color(0xFF272A31))

class MainActivity : ComponentActivity() {
    private val model by viewModels<SearchModel>()
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        enableEdgeToEdge(androidx.activity.SystemBarStyle.dark(0), androidx.activity.SystemBarStyle.dark(0))
        if (!Account.ready) { setContent { MaterialTheme(Scheme) { Surface(Modifier.fillMaxSize()) { SetupScreen { recreate() } } } }; return }
        val sender = Sender(model.jobs, lifecycleScope); model.onQueued = { sender.start() }
        val compose = androidx.compose.ui.platform.ComposeView(this)
        setContentView(ADDON?.attach(this, compose, sender) ?: compose)
        model.jobs.retry { _, _, s -> s.state == State.FAILED && s.tries < 4 }; sender.start()
        compose.setContent { MaterialTheme(Scheme) { Surface(Modifier.fillMaxSize()) {
            var open by remember { mutableStateOf<Title?>(null) }; var tab by remember { mutableIntStateOf(0) }
            val results = rememberLazyListState()
            val settings = { open = null; tab = 3 }
            Column {
                Box(Modifier.weight(1f)) { when (tab) {
                    0 -> SearchScreen(model, results, settings) { open = it }
                    1 -> ShelfScreen(model, model.watchlist) { open = it }
                    2 -> ShelfScreen(model, model.watchedList) { open = it }
                    else -> SettingsScreen(model) { w -> model.jobs.retry { j, _, _ -> j.time == w }; sender.start() }
                } }
                if (!keyboardOpen()) NavigationBar {
                    listOf("Search" to R.drawable.ic_search, "Watchlist" to R.drawable.ic_mark, "Watched" to R.drawable.ic_eye, "Settings" to R.drawable.ic_settings).forEachIndexed { n, (name, icon) ->
                        NavigationBarItem(tab == n, { tab = n }, { Icon(painterResource(icon), null) }, label = { Text(name) })
                    }
                }
            }
            if (tab != 0) BackHandler { tab = 0 }
            open?.let { t -> BackHandler { open = null }; Surface(Modifier.fillMaxSize()) { DetailsScreen(model, t, settings) { open = null } } }
        } } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun keyboardOpen() = androidx.compose.foundation.layout.WindowInsets.isImeVisible

private fun Context.view(url: String, pkg: String? = null) {
    val i = Intent(Intent.ACTION_VIEW, Uri.parse(url))
    try { startActivity(Intent(i).setPackage(pkg)) } catch (e: ActivityNotFoundException) { runCatching { startActivity(i) } }
}

private fun compact(n: Int) = when { n >= 1_000_000 -> String.format(Locale.US, "%.1fM", n / 1e6); n >= 1000 -> "${n / 1000}K"; else -> "$n" }
private fun score(d: Double) = if (d > 0) String.format(Locale.US, "%.1f", d) else "–"
private fun scoreColor(d: Double) = when { d >= 7 -> Color(0xFF6CCB73); d >= 5 -> Color(0xFFB9BDC6); d > 0 -> Color(0xFFEF7A72); else -> Color(0xFF8A8F99) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(m: SearchModel, list: LazyListState, sync: () -> Unit, open: (Title) -> Unit) {
    var sheet by remember { mutableStateOf(false) }; var sortMenu by remember { mutableStateOf(false) }
    val f = m.filters
    // While better matches are still arriving, stay at the top unless you've started scrolling.
    LaunchedEffect(f, m.text) { val now = f to m.text; if (m.scrolledFor != now) { m.scrolledFor = now; m.moved = false; list.scrollToItem(0) } }
    LaunchedEffect(list) { list.interactionSource.interactions.collect { if (it is androidx.compose.foundation.interaction.DragInteraction.Start) m.moved = true } }
    LaunchedEffect(m.progress) { if (!m.moved && f.ranked) list.scrollToItem(0) }
    val nearEnd by remember { derivedStateOf { (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= list.layoutInfo.totalItemsCount - 8 } }
    LaunchedEffect(nearEnd, m.items.size, m.loading) { if (nearEnd && m.items.isNotEmpty()) m.more() }
    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        OutlinedTextField(m.text, m::search, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), singleLine = true, shape = RoundedCornerShape(28.dp),
            placeholder = { Text("Title, any language") },
            trailingIcon = { if (m.text.isNotEmpty()) TextButton({ m.search("") }) { Text("Clear") } })
        if (m.text.isBlank()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp)) {
                FilterChip(f.count > 0, { sheet = true }, { Text(if (f.count > 0) "Filters · ${f.count}" else "Filters") })
                Box {
                    FilterChip(false, { sortMenu = true }, { Text(f.sort.label + " ▾") })
                    DropdownMenu(sortMenu, { sortMenu = false }) { Sort.entries.forEach { s -> DropdownMenuItem({ Text(s.label) }, { sortMenu = false; m.update(f.copy(sort = s)) }) } }
                }
                FilterChip(false, { m.update(f.with(if (f.source == Source.IMDB) Source.TMDB else Source.IMDB)) }, { Text(f.source.label + " scores") })
                FilterChip(f.hideSeen, { m.update(f.copy(hideSeen = !f.hideSeen)) }, { Text("Hide watched") })
                if (m.mine.isNotEmpty()) FilterChip(f.services.isNotEmpty(), { m.update(f.copy(services = if (f.services.isEmpty()) m.mine else emptySet())) }, { Text(if (f.services.isEmpty() || f.services == m.mine) "My services" else f.services.joinToString(", ")) })
                FilterChip(f.tv, { m.update(f.copy(tv = !f.tv, genres = emptySet(), noGenres = emptySet(), ages = emptySet())) }, { Text("Series") })
            }
            countText(m)?.let { Text(it, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            m.progress?.let { p -> LinearProgressIndicator({ p }, Modifier.fillMaxWidth().padding(16.dp, 4.dp)) }
            val sum = summary(f)
            if (sum.isNotEmpty()) Text(sum, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        syncNote(m)?.let { TextButton(sync, Modifier.padding(horizontal = 4.dp)) { Text(it) } }
        m.libraryError?.let { Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) { Text(it, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall); TextButton(m::refreshLibrary) { Text("Retry") } } }
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(12.dp, 6.dp, 12.dp, 48.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(m.items, { it.key }) { t -> Row(t, f.source, m.seen[t.key], t.key in m.want, { m.setWant(t, it) }) { open(t) } }
            item { // no key: a keyed footer would drag the scroll position down as results load above it
                Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    when {
                        m.error != null -> { Text(m.error!!); TextButton(m::retry) { Text("Try again") } }
                        m.loading -> CircularProgressIndicator()
                        m.end && m.items.isEmpty() -> Text(if (m.hidden > 0) "You've already seen all ${m.hidden} matches." else "Nothing matches. Try fewer filters or fewer votes.")
                        m.end -> Text("That's everything" + if (m.hidden > 0) ", ${m.hidden} watched hidden" else "", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else -> TextButton({ m.more() }) { Text("Load more") }
                    }
                }
            }
        }
    }
    if (sheet) FilterSheet(m, m.filters, m::count, m::update) { sheet = false }
}

fun mineText(f: Filters) = if (f.mineFrom == f.mineTo) "${f.mineFrom}" else if (f.mineTo == 10) "${f.mineFrom}+" else "${f.mineFrom} to ${f.mineTo}"

/** Vote counts mean different things on each site, so switching starts from that site's usual minimum. */
private fun Filters.with(s: Source) = copy(source = s, votes = if (list) 0 else s.votes)

/** TMDB stops counting at about 20,000. */
private fun many(n: Int) = if (n >= 20000) "20,000+" else String.format(Locale.US, "%,d", n)

private fun countText(m: SearchModel): String? {
    val n = m.about ?: return null
    val gone = if (m.hidden > 0) " · ${m.hidden} watched hidden" else ""
    return when {
        m.tooBroad -> "About ${many(n)} matches, too many to rank fully. Showing the best of the 3,000 best-known; add filters for a complete list."
        m.progress != null -> "About ${many(n)} matches, ranking by IMDb…"
        m.filters.ranked || (m.end && m.error == null) -> many(m.items.size) + (if (m.items.size == 1) " result" else " results") + gone
        else -> "About ${many(n)} matches$gone"
    }
}

fun summary(f: Filters) = (listOfNotNull(if (f.unrated) "Not rated" else if (f.rates) "My rating ${mineText(f)}" else null, (MOVIE_AGES + TV_AGES + NO_AGE).filter { it in f.ages }.joinToString(" or ").ifEmpty { null }) + f.genres.map { GENRE_NAMES[it]!! } + f.subs.map { it.name } + listOfNotNull(COUNTRIES.find { it.first == f.country }?.second)).joinToString(" + ") +
    (f.noGenres.map { GENRE_NAMES[it]!! } + f.noSubs.map { it.name } + COUNTRIES.filter { it.first in f.noCountries }.map { it.second }).joinToString("") { "  − $it" }

@Composable
fun Row(t: Title, src: Source, mine: Int?, wanted: Boolean, want: (Boolean) -> Unit, note: String? = null, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).clickable(onClick = click)) {
        AsyncImage(t.poster?.let { "https://image.tmdb.org/t/p/w185$it" }, null, Modifier.size(84.dp, 132.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentScale = ContentScale.Crop)
        Column(Modifier.weight(1f).padding(12.dp, 10.dp), Arrangement.spacedBy(3.dp)) {
            Text(t.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOf(if (t.original != t.name) t.original else "", t.year, if (t.tv) "series" else "").filter { it.isNotEmpty() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(t.genres.mapNotNull { GENRE_NAMES[it] }.joinToString(", "), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (mine != null) Text(if (mine > 0) "Your rating: $mine" else "Watched", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            if (note != null) Text(note, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (t.overview.isNotEmpty()) Text(t.overview, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Column(Modifier.padding(top = 10.dp, end = 12.dp), horizontalAlignment = Alignment.End) {
            val gray = MaterialTheme.colorScheme.onSurfaceVariant; val small = MaterialTheme.typography.bodySmall
            val other = if (src == Source.IMDB) Source.TMDB else Source.IMDB
            Text(src.label, style = MaterialTheme.typography.labelSmall, color = gray)
            Text(score(src.score(t)), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = scoreColor(src.score(t)))
            Text(compact(src.votes(t)), style = small, color = gray)
            Text("${other.label} ${score(other.score(t))}", style = MaterialTheme.typography.labelSmall, color = gray)
            if (mine == null || wanted) IconButton({ want(!wanted) }, Modifier.offset(x = 10.dp)) {
                Icon(painterResource(if (wanted) R.drawable.ic_marked else R.drawable.ic_mark), if (wanted) "Remove from watchlist" else "Add to watchlist", tint = if (wanted) MaterialTheme.colorScheme.primary else gray)
            }
        }
    }
}

/** [mine]: also offer your own rating. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FilterSheet(m: SearchModel, start: Filters, counter: suspend (Filters) -> Int?, apply: (Filters) -> Unit, mine: Boolean = false, close: () -> Unit) {
    var f by remember { mutableStateOf(start) }
    val done = { apply(f); close() }
    var count by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(f) { count = null; if (!f.list) kotlinx.coroutines.delay(350); count = try { counter(f) } catch (e: CancellationException) { throw e } catch (e: Exception) { null } }
    ModalBottomSheet(done, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.weight(1f, false).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(6.dp)) {
            Text("Genres and countries: tap once to require, twice to exclude, three times to clear.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (mine) {
                Head("My rating: " + if (f.unrated) "not rated" else if (f.rates) mineText(f) else "any")
                RangeSlider(f.mineFrom.toFloat()..f.mineTo.toFloat(), { r -> f = f.copy(mineFrom = Math.round(r.start), mineTo = Math.round(r.endInclusive), unrated = false) }, Modifier.padding(horizontal = 20.dp).systemGestureExclusion(), valueRange = 1f..10f, steps = 8)
                FilterChip(f.unrated, { f = f.copy(unrated = !f.unrated, mineFrom = 1, mineTo = 10) }, { Text("Not rated") })
            }
            Head("Age rating (US)"); Chips { ((if (f.both) MOVIE_AGES + TV_AGES else if (f.tv) TV_AGES else MOVIE_AGES) + (if (f.list) listOf(NO_AGE) else emptyList())).forEach { a -> FilterChip(a in f.ages, { f = f.copy(ages = if (a in f.ages) f.ages - a else f.ages + a) }, { Text(a) }) } }
            Head("Genres"); Chips { (if (f.list) LIST_GENRES else if (f.tv) TV_GENRES else MOVIE_GENRES).forEach { (id, n) -> Tri(n, id in f.genres, id in f.noGenres) {
                f = when (id) { in f.genres -> f.copy(genres = f.genres - id, noGenres = f.noGenres + id); in f.noGenres -> f.copy(noGenres = f.noGenres - id); else -> f.copy(genres = f.genres + id) } } } }
            Head("Subgenres"); Chips { SUBS.forEach { s -> Tri(s.name, s in f.subs, s in f.noSubs) {
                f = when (s) { in f.subs -> f.copy(subs = f.subs - s, noSubs = f.noSubs + s); in f.noSubs -> f.copy(noSubs = f.noSubs - s); else -> f.copy(subs = f.subs + s) } } } }
            Head("Streaming at no extra cost on"); Chips {
                if (m.mine.isNotEmpty()) FilterChip(f.services == m.mine, { f = f.copy(services = if (f.services == m.mine) emptySet() else m.mine) }, { Text("My services") })
                SERVICES.sortedBy { it.name !in m.mine }.forEach { s -> FilterChip(s.name in f.services, { f = f.copy(services = if (s.name in f.services) f.services - s.name else f.services + s.name) }, { Text(s.name) }) }
            }
            Head("Years"); Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pick("From", f.from?.toString()) { y -> f = f.copy(from = y, to = f.to?.let { t -> if (y != null && t < y) y else t }) }
                Pick("To", f.to?.toString()) { y -> f = f.copy(to = y, from = f.from?.let { s -> if (y != null && s > y) y else s }) }
            }
            Head("Scores from"); Chips { Source.entries.forEach { s -> FilterChip(f.source == s, { if (f.source != s) f = f.with(s) }, { Text(s.label) }) } }
            Head("${f.source.label} score: " + if (f.score == 0.0) "any" else "${f.score}+"); Slider(f.score.toFloat(), { f = f.copy(score = Math.round(it * 2) / 2.0) }, Modifier.padding(horizontal = 20.dp).systemGestureExclusion(), valueRange = 0f..9f, steps = 17)
            Head("${f.source.label} votes at least"); Chips { f.source.steps.forEach { v -> FilterChip(f.votes == v, { f = f.copy(votes = v) }, { Text(if (v == 0) "Any" else String.format(Locale.US, "%,d", v)) }) } }
            Head("Country"); Chips { COUNTRIES.forEach { (c, n) -> Tri(n, f.country == c, c in f.noCountries) {
                f = when (c) { f.country -> f.copy(country = null, noCountries = f.noCountries + c); in f.noCountries -> f.copy(noCountries = f.noCountries - c); else -> f.copy(country = c) } } } }
            if (!f.tv || f.both) { Head("Length"); FilterChip(!f.shorts, { f = f.copy(shorts = !f.shorts) }, { Text("Hide shorts (under 40 min)") }) }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp, 10.dp), Arrangement.spacedBy(12.dp)) {
            OutlinedButton({ f = if (f.list) Filters.forList().copy(tv = f.tv, both = f.both, source = f.source) else Filters(tv = f.tv, source = f.source, sort = f.sort, hideSeen = f.hideSeen) }) { Text("Reset") }
            Button(done, Modifier.weight(1f)) { Text(count?.let { if (it == 0) "No matches" else (if (f.list) "Show " else "Show about ") + many(it) } ?: "Show results") }
        }
    }
}

@Composable private fun Head(s: String) = Text(s, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleSmall)
@OptIn(ExperimentalLayoutApi::class)
@Composable private fun Chips(c: @Composable () -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { c() }

@Composable
private fun Tri(name: String, yes: Boolean, no: Boolean, click: () -> Unit) = FilterChip(yes || no, click, { Text(if (yes) "+ $name" else if (no) "− $name" else name) },
    colors = if (no) FilterChipDefaults.filterChipColors(selectedContainerColor = Color(0xFF5A2323), selectedLabelColor = Color(0xFFFFC9C4)) else FilterChipDefaults.filterChipColors())

@Composable
private fun Pick(label: String, value: String?, set: (Int?) -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    OutlinedButton({ open = true }) { Text("$label: ${value ?: "any"}") }
    DropdownMenu(open, { open = false }, Modifier.heightIn(max = 360.dp)) {
        DropdownMenuItem({ Text("Any") }, { open = false; set(null) })
        val now = Year.now().value
        ((now downTo 2000) + (1995 downTo 1920 step 5)).forEach { y -> DropdownMenuItem({ Text("$y") }, { open = false; set(y) }) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailsScreen(m: SearchModel, t: Title, sync: () -> Unit, close: () -> Unit) {
    val ctx = LocalContext.current
    var d by remember { mutableStateOf<Details?>(null) }; var err by remember { mutableStateOf(false) }; var tryNo by remember { mutableIntStateOf(0) }
    var claims by remember { mutableStateOf<Map<String, String>>(emptyMap()) }; val kp = claims["P2603"]; val rt = claims["P1258"]
    LaunchedEffect(tryNo) {
        err = false
        try { d = Api.details(t) } catch (e: CancellationException) { throw e } catch (e: Exception) { err = true }
        d?.wikidata?.let { w -> try { claims = Api.claims(w) } catch (e: CancellationException) { throw e } catch (e: Exception) { } }
    }
    val x = d?.title ?: t; val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(16.dp, 4.dp, 16.dp, 24.dp), Arrangement.spacedBy(12.dp)) {
        TextButton(close, contentPadding = PaddingValues(0.dp)) { Text("‹ Back") }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            AsyncImage(x.poster?.let { "https://image.tmdb.org/t/p/w342$it" }, null, Modifier.size(130.dp, 195.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentScale = ContentScale.Crop)
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(x.name, style = MaterialTheme.typography.headlineSmall)
                if (x.original != x.name) Text(x.original, color = dim)
                Text(listOf(x.year, x.age, d?.runtime?.takeIf { it > 0 }?.let { "${it / 60}h ${it % 60}m" } ?: "").filter { it.isNotEmpty() }.joinToString(" · "), color = dim)
                d?.madeIn?.takeIf { it.isNotEmpty() }?.let { Text(it.joinToString(", "), color = dim) }
                val im = m.imdb.rating(x, d?.imdb)
                Text("IMDb ${score(im?.first ?: 0.0)}  (${compact(im?.second ?: 0)})", fontWeight = FontWeight.Bold, color = scoreColor(im?.first ?: 0.0))
                Text("TMDB ${score(x.score)}  (${compact(x.votes)})", fontWeight = FontWeight.Bold, color = scoreColor(x.score))
                m.seen[t.key]?.let { Text(if (it > 0) "Your rating: $it" else "Watched, not rated", color = MaterialTheme.colorScheme.primary) }
            }
        }
        val on = t.key in m.want
        if (on || t.key !in m.seen) OutlinedButton({ m.setWant(x, !on) }, Modifier.fillMaxWidth()) {
            Icon(painterResource(if (on) R.drawable.ic_marked else R.drawable.ic_mark), null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text(if (on) "On your watchlist. Tap to remove" else "Add to watchlist")
        }
        RateBox(m, x, sync)
        d?.trailers?.take(3)?.forEachIndexed { i, v ->
            val go = { ctx.view("https://www.youtube.com/watch?v=${v.key}") }
            if (i == 0) Button(go, Modifier.fillMaxWidth()) { Text("▶  " + v.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            else OutlinedButton(go, Modifier.fillMaxWidth()) { Text("▶  " + v.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        d?.let { WhereBox(m, x, it.offers, claims) }
        if (d != null && d!!.trailers.isEmpty()) OutlinedButton({ ctx.view("https://www.youtube.com/results?search_query=" + Uri.encode("${x.name} ${x.year} trailer")) }, Modifier.fillMaxWidth()) { Text("Search YouTube for a trailer") }
        if (d == null && !err) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (err) Row(verticalAlignment = Alignment.CenterVertically) { Text("Couldn't load the details.", Modifier.weight(1f)); TextButton({ tryNo++ }) { Text("Try again") } }
        Text(x.genres.mapNotNull { GENRE_NAMES[it] }.joinToString(", "))
        if (x.overview.isNotEmpty()) Text(x.overview)
        d?.let { i ->
            if (i.directors.isNotEmpty()) Text((if (t.tv) "Created by " else "Directed by ") + i.directors.joinToString(", "), color = dim)
            if (i.cast.isNotEmpty()) Text("With " + i.cast.joinToString(", "), color = dim)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val q = Uri.encode("${x.name} ${x.year}")
                val b = Modifier.weight(1f); val p = PaddingValues(4.dp)
                OutlinedButton({ ctx.view(m.links.get(t.key, "KINOPOISK") ?: kp?.let { k -> "https://www.kinopoisk.ru/${if (t.tv) "series" else "film"}/$k/" } ?: "https://www.kinopoisk.ru/index.php?kp_query=$q", "ru.kinopoisk") }, b, contentPadding = p) { Text("Kinopoisk", maxLines = 1) }
                OutlinedButton({ ctx.view(i.imdb?.let { c -> "https://www.imdb.com/title/$c/" } ?: "https://www.imdb.com/find/?q=$q", "com.imdb.mobile") }, b, contentPadding = p) { Text("IMDb", maxLines = 1) }
                OutlinedButton({ ctx.view(m.links.get(t.key, "RT") ?: rt?.let { r -> "https://www.rottentomatoes.com/$r" } ?: "https://www.rottentomatoes.com/search?search=$q", "com.rottentomatoes.android") }, b, contentPadding = p) { Text("Rotten T.", maxLines = 1) }
            }
            if (!t.tv && x.keywords.none { it in DARK.ids }) FilterChip(t.id in m.myDark, { m.toggleDark(t) }, { Text(if (t.id in m.myDark) "Tagged as dark comedy" else "Tag as dark comedy") })
            if (i.keywords.isNotEmpty()) Text("Tags: " + i.keywords.joinToString(", "), style = MaterialTheme.typography.bodySmall, color = dim)
        }
    }
}

private fun syncNote(m: SearchModel): String? {
    val login = m.jobs.list.flatMap { j -> j.steps.filterValues { it.state == State.LOGIN }.keys }.distinct()
    val failed = m.jobs.list.count { j -> j.steps.values.any { it.state == State.FAILED } }; val busy = m.jobs.list.count { it.open }
    val ask = m.jobs.list.count { j -> j.steps.values.any { it.state == State.CHOOSE } }
    return when { login.isNotEmpty() -> "Log in needed: " + login.joinToString { id -> DESTINATIONS.find { it.id == id }?.label ?: id }; busy > 0 -> if (DESTINATIONS.size > 1) "Sending $busy to your sites…" else "Saving $busy…"; ask > 0 -> "Confirm the right page for $ask"; failed > 0 -> "$failed not fully sent. Tap to see why."; else -> null }
}

@Composable
private fun WhereBox(m: SearchModel, t: Title, o: Offers?, claims: Map<String, String>) {
    val ctx = LocalContext.current; val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).padding(12.dp), Arrangement.spacedBy(8.dp)) {
        Text("Where to watch", style = MaterialTheme.typography.titleSmall)
        if (o == null || o.empty) { Text("No streaming listed in the US right now.", color = dim, style = MaterialTheme.typography.bodyMedium); return@Column }
        for ((label, list) in listOf("Included with subscription" to o.included, "Free" to o.free, "Rent or buy" to o.buy)) if (list.isNotEmpty()) {
            Text(label, color = dim, style = MaterialTheme.typography.labelMedium)
            Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                list.sortedBy { it.service?.name !in m.mine }.forEach { p ->
                    val has = p.service?.name in m.mine && label != "Rent or buy"
                    Column(Modifier.width(72.dp).clip(RoundedCornerShape(10.dp)).clickable { p.open(ctx, t, claims, o.page) }.padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        AsyncImage("https://image.tmdb.org/t/p/w92${p.logo}", null, Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)))
                        Text(p.label, Modifier.padding(top = 4.dp), color = if (has) MaterialTheme.colorScheme.primary else dim, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
            }
        }
        Text("Streaming data from JustWatch", color = dim, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun RateBox(m: SearchModel, t: Title, sync: () -> Unit) {
    val now = m.seen[t.key]; var pick by remember(t.key) { mutableIntStateOf(now ?: 0) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).padding(12.dp), Arrangement.spacedBy(10.dp)) {
        Text(when { now == null -> "Seen it? Rate it"; now > 0 -> "Your rating: $now"; else -> "Watched, not rated" }, style = MaterialTheme.typography.titleSmall)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
            (1..10).forEach { n ->
                val on = n == pick
                Box(Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(8.dp)).background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh).clickable { pick = n }, Alignment.Center) {
                    Text("$n", color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
                }
            }
        }
        if (pick > 0 && pick != now) Button({ m.rate(t, pick) }, Modifier.fillMaxWidth()) { Text(if (DESTINATIONS.size > 1) "Save $pick to all sites" else "Save $pick") }
        if (now == null) OutlinedButton({ m.rate(t, 0) }, Modifier.fillMaxWidth()) { Text("Watched, no rating") }
        m.jobs.list.find { it.key == t.key }?.let { j -> Steps(m, j); if (j.stuck) TextButton(sync) { Text("Open Settings") } }
    }
}

@Composable
private fun Steps(m: SearchModel, j: Job) = Column { DESTINATIONS.forEach { s ->
    val x = j.steps[s.id] ?: Step()
    val (mark, color) = when (x.state) { State.DONE -> "✓" to Color(0xFF6CCB73); State.FAILED, State.LOGIN, State.CHOOSE -> "!" to Color(0xFFEF7A72); State.SKIPPED -> "–" to MaterialTheme.colorScheme.onSurfaceVariant; else -> "…" to MaterialTheme.colorScheme.primary }
    val word = when (x.state) { State.DONE -> "saved"; State.WAITING -> "waiting"; State.RUNNING -> "sending"; else -> x.note }
    Row { Text(mark, Modifier.width(20.dp), color = color, fontWeight = FontWeight.Bold); Text("${s.label}: $word", style = MaterialTheme.typography.bodyMedium) }
    if (x.state == State.CHOOSE) {
        val ctx = LocalContext.current
        x.options.forEach { f -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${f.name} (${f.year})", Modifier.weight(1f).padding(start = 20.dp).clickable { ctx.view(f.url) }, color = MaterialTheme.colorScheme.primary)
            TextButton({ m.choose(j, s.id, f) }) { Text("Yes, this one") }
        } }
        TextButton({ m.choose(j, s.id, null) }, Modifier.padding(start = 8.dp)) { Text("None of these") }
    }
} }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(m: SearchModel, retry: (Long) -> Unit) {
    val ctx = LocalContext.current; var leaving by remember { mutableStateOf(false) }
    if (leaving) AlertDialog({ leaving = false }, title = { Text("Disconnect from TMDB?") }, text = { Text("This clears the app's data on this phone and closes it. Everything saved on TMDB stays there. Anything not sent yet is lost.") },
        confirmButton = { TextButton({ ctx.getSystemService(android.app.ActivityManager::class.java).clearApplicationUserData() }) { Text("Disconnect") } }, dismissButton = { TextButton({ leaving = false }) { Text("Cancel") } })
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 48.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Settings", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.headlineSmall) }
        m.libraryError?.let { item { Text(it) } }
        ADDON?.let { item { it.Settings() } }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("TMDB account", style = MaterialTheme.typography.titleMedium)
                    Text("✓ Connected", color = Color(0xFF6CCB73), style = MaterialTheme.typography.bodyMedium)
                }
                TextButton({ leaving = true }) { Text("Disconnect") }
            }
        }
        item {
            Text("My services", style = MaterialTheme.typography.titleMedium)
            Text("Used by the My services filter. Listings are for the US.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Chips { SERVICES.forEach { s -> FilterChip(s.name in m.mine, { m.chooseMine(if (s.name in m.mine) m.mine - s.name else m.mine + s.name) }, { Text(s.name) }) } }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("IMDb scores", style = MaterialTheme.typography.titleMedium)
                    Text(when { m.imdb.busy -> "Updating…"; m.imdb.problem != null -> m.imdb.problem!!; m.imdb.updated == 0L -> "Not downloaded yet"
                        else -> "Updated " + java.text.DateFormat.getDateInstance().format(m.imdb.updated) + ". Refreshes weekly on Wi-Fi." }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!m.imdb.busy) TextButton(m::updateImdb) { Text("Update now") }
            }
        }
        if (m.jobs.list.isEmpty()) item { Text("Nothing sent yet.") }
        items(m.jobs.list, { it.time }) { j ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).padding(12.dp), Arrangement.spacedBy(4.dp)) {
                Text("${j.name} (${j.year}): " + if (j.rating > 0) "${j.rating}" else "watched", style = MaterialTheme.typography.titleSmall)
                Steps(m, j); if (j.stuck || j.lost) TextButton({ retry(j.time) }) { Text("Try again") }
            }
        }
        item {
            TmdbLogo(); Spacer(Modifier.height(8.dp))
            Text("${m.seen.count { it.value > 0 }} rated and ${m.seen.count { it.value == 0 }} watched titles, ${m.want.size} on your watchlist.\n\nInformation courtesy of IMDb (https://www.imdb.com). Used with permission.\n\nMovie data and images: TMDB (themoviedb.org). $CREDIT Streaming listings: JustWatch. Extra dark comedy tags and site links: Wikidata.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
