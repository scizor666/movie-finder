package dev.moviefinder

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class Order(val up: String, val down: String) { DATE("Oldest first", "Newest first"), MINE("Lowest first", "Highest first"), IMDB("Lowest first", "Highest first"), YEAR("Oldest first", "Newest first"), NAME("A to Z", "Z to A") }

/** What you've typed and chosen on the Watchlist or Watched tab; kept while you switch tabs. */
class Shelf(val watched: Boolean, private val prefs: android.content.SharedPreferences) {
    var text by mutableStateOf(""); var order by mutableStateOf(Order.DATE); var down by mutableStateOf(false)
    private val saved = if (watched) "watchedFilters" else "watchlistFilters"
    /** Separate from the ones in Search, and kept across restarts. */
    var filters by mutableStateOf(runCatching { Filters.parse(prefs.getString(saved, null)!!) }.getOrDefault(Filters.forList())); private set
    fun update(f: Filters) { filters = f; prefs.edit().putString(saved, f.save()).apply() }
    val list = LazyListState()
    fun label(o: Order) = when (o) { Order.DATE -> if (watched) "Date watched" else "Date added"; Order.MINE -> "My rating"; Order.IMDB -> "IMDb score"; Order.YEAR -> "Release date"; Order.NAME -> "Title" }

    /** Everything that fits, apart from where it's streaming. */
    fun fit(all: List<Entry>, f: Filters, dark: Set<Int>): List<Entry> {
        val words = plain(text).split(' ').filter { it.isNotEmpty() }
        return all.filter { e -> words.all { it in e.words } && f.fits(e, dark) }
    }
    fun sort(l: List<Entry>): List<Entry> {
        val by: Comparator<Entry> = when (order) {
            Order.DATE -> compareBy { it.at }; Order.MINE -> compareBy { it.rating ?: 0 }; Order.IMDB -> compareBy { it.t.imScore }
            Order.YEAR -> compareBy { it.t.date.ifEmpty { "9999" } }; Order.NAME -> compareBy { plain(it.t.name) }
        }
        return l.sortedWith(if (down) by.reversed() else by)
    }
}

private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)

@Composable
fun ShelfScreen(m: SearchModel, s: Shelf, open: (Title) -> Unit) {
    val all = if (s.watched) m.watched else m.wanted
    var ready by remember { mutableIntStateOf(0) }; var busy by remember { mutableStateOf(false) }; var failed by remember { mutableStateOf(false) }
    val f = s.filters; var sheet by remember { mutableStateOf(false) }
    val fit = remember(all, s.text, f, m.myDark) { s.fit(all, f, m.darkIds) }
    LaunchedEffect(f.services, fit) {
        failed = false; busy = false
        if (f.services.isNotEmpty() && !m.streaming.knows(fit.map { it.t })) { kotlinx.coroutines.delay(300); busy = true; try { m.streaming.load(fit.map { it.t }) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { failed = true }; busy = false; ready++ }
    }
    val shown = remember(fit, f.services, s.order, s.down, ready) { s.sort(if (f.services.isEmpty()) fit else fit.filter { m.streaming.on(it.t, f.services) }) }
    var menu by remember { mutableStateOf(false) }
    fun change(f: () -> Unit) { f(); s.list.requestScrollToItem(0) }
    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        OutlinedTextField(s.text, { change { s.text = it } }, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), singleLine = true, shape = RoundedCornerShape(28.dp),
            placeholder = { Text(if (s.watched) "Search watched" else "Search watchlist") }, trailingIcon = { if (s.text.isNotEmpty()) TextButton({ change { s.text = "" } }) { Text("Clear") } })
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp)) {
            FilterChip(f.count > 0, { sheet = true }, { Text(if (f.count > 0) "Filters · ${f.count}" else "Filters") })
            Box {
                FilterChip(false, { menu = true }, { Text(s.label(s.order) + " ▾") })
                DropdownMenu(menu, { menu = false }) { Order.entries.filter { s.watched || it != Order.MINE }.forEach { o ->
                    DropdownMenuItem({ Text(s.label(o)) }, { menu = false; change { s.order = o; s.down = o == Order.MINE || o == Order.IMDB } }) } }
            }
            FilterChip(false, { change { s.down = !s.down } }, { Text(if (s.down) s.order.down else s.order.up) })
            if (m.mine.isNotEmpty()) FilterChip(f.services.isNotEmpty(), { change { s.update(f.copy(services = if (f.services.isEmpty()) m.mine else emptySet())) } }, { Text(if (f.services.isEmpty() || f.services == m.mine) "My services" else f.services.joinToString(", ")) })
            FilterChip(!f.both && !f.tv, { change { s.update(if (!f.both && !f.tv) f.type(true, true) else f.type(true, false)) } }, { Text("Movies") })
            FilterChip(!f.both && f.tv, { change { s.update(if (!f.both && f.tv) f.type(true, true) else f.type(false, true)) } }, { Text("Series") })
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp, 4.dp))
        if (failed) Text("Couldn't check every title. Turn the filter off and on to retry.", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        val n = String.format(Locale.US, "%,d", shown.size); val wait = f.services.isNotEmpty() && !failed && !m.streaming.knows(fit.map { it.t })
        Text(if (wait) String.format(Locale.US, "Checking where %,d titles are streaming…", fit.size) else if (shown.size == all.size) "$n titles" else n + String.format(Locale.US, " of %,d titles", all.size), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val sum = summary(f); if (sum.isNotEmpty()) Text(sum, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        if (m.factsLeft > 0) Text(String.format(Locale.US, "Looking up country, age rating and tags for %,d titles; filters by those are incomplete until then.", m.factsLeft), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        LazyColumn(Modifier.fillMaxSize(), s.list, contentPadding = PaddingValues(12.dp, 6.dp, 12.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(shown, { it.t.key }) { e ->
                val day = if (e.at < 1_000_000) null else DAY.format(Instant.ofEpochSecond(e.at).atZone(ZoneId.systemDefault()))
                Row(e.t, f.source, e.rating, e.t.key in m.want, { m.setWant(e.t, it) }, day?.let { (if (s.watched) "Watched " else "Added ") + it }) { open(e.t) }
            }
            if (shown.isEmpty() && !wait) item { Text(when { all.isNotEmpty() -> "Nothing here matches."; s.watched -> "Nothing watched yet."; else -> "Your watchlist is empty. Add titles with the bookmark in Search." }, Modifier.fillMaxWidth().padding(20.dp)) }
        }
    }
    if (sheet) FilterSheet(m, f, { x ->
        val l = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { s.fit(all, x, m.darkIds) }
        if (x.services.isEmpty()) l.size else if (m.streaming.knows(l.map { it.t })) l.count { m.streaming.on(it.t, x.services) } else null
    }, { x -> change { s.update(x) } }, s.watched) { sheet = false }
}
