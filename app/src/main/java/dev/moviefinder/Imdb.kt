package dev.moviefinder

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

/** Sorted (id, value) pairs, searched in place so they take no app memory. */
private class Table(private val b: ByteBuffer) {
    fun find(id: Int): Int? {
        var lo = 0; var hi = b.limit() / 8 - 1
        while (lo <= hi) { val mid = (lo + hi) ushr 1; val x = b.getInt(mid * 8); if (x == id) return b.getInt(mid * 8 + 4); if (x < id) lo = mid + 1 else hi = mid - 1 }
        return null
    }
}

/** IMDb's official daily ratings file (free for personal, non-commercial use), kept on the phone. */
class Imdb(private val ctx: Context) {
    private val file = File(ctx.filesDir, "imdb_ratings.bin")
    private val learnedFile = File(ctx.filesDir, "imdb_links.txt")
    private val shipped = Table(ByteBuffer.wrap(ctx.assets.open("imdb_links.bin").use { it.readBytes() }))
    private val learned = ConcurrentHashMap<Int, Int>()
    private var ratings: Table? = null
    private val lock = Mutex()
    var updated by mutableLongStateOf(0L); private set
    var busy by mutableStateOf(false); private set
    var problem by mutableStateOf<String?>(null); private set
    val ready get() = ratings != null

    init {
        val since = ctx.getSharedPreferences("imdb", Context.MODE_PRIVATE); val now = System.currentTimeMillis()
        if (now - since.getLong("linksSince", 0) > KEEP) { learnedFile.delete(); since.edit().putLong("linksSince", now).apply() }
        runCatching { learnedFile.forEachLine { l -> val (a, b) = l.split(' '); learned[a.toInt()] = b.toInt() } }
        load()
    }

    private fun load() {
        if (!file.exists()) return
        ratings = RandomAccessFile(file, "r").use { Table(it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length())) }
        updated = file.lastModified()
    }

    /** Runs when the app opens: at most weekly and only on Wi-Fi, unless you ask for it ([force]). */
    suspend fun refresh(force: Boolean = false) = lock.withLock {
        val old = System.currentTimeMillis() - updated > 7L * 24 * 3600 * 1000
        if (!force && (!old || ctx.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered)) return@withLock
        busy = true; problem = null
        try { withContext(Dispatchers.IO) { download() }; load() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { Log.w("MovieImdb", "update failed", e); problem = "Couldn't update IMDb scores" }
        finally { busy = false }
    }

    private fun download() {
        val start = System.currentTimeMillis()
        val c = URL("https://datasets.imdbws.com/title.ratings.tsv.gz").openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 30000; c.setRequestProperty("Accept-Encoding", "identity")
        var rows = LongArray(1 shl 20); var n = 0; var total = 0
        try {
            if (c.responseCode != 200) throw IOException("IMDb answered ${c.responseCode}")
            GZIPInputStream(c.inputStream, 1 shl 16).bufferedReader().useLines { lines ->
                for (l in lines) {
                    if (total++ == 0) { if (l != "tconst\taverageRating\tnumVotes") throw IOException("IMDb changed the file format"); continue }
                    val a = l.indexOf('\t'); val b = l.indexOf('\t', a + 1)
                    val votes = l.substring(b + 1).toInt(); if (votes < 10) continue
                    val score = Math.round(l.substring(a + 1, b).toDouble() * 10).toInt()
                    if (n == rows.size) rows = rows.copyOf(n * 2)
                    rows[n++] = (l.substring(2, a).toLong() shl 32) or ((votes shl 7) or score).toLong()
                }
            }
        } finally { c.disconnect() }
        if (total < 1_000_000) throw IOException("IMDb's file is incomplete ($total rows)") // keep the old scores
        rows.sort(0, n)
        val tmp = File(file.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered(1 shl 16)).use { o -> for (i in 0 until n) o.writeLong(rows[i]) }
        if (!tmp.renameTo(file)) throw IOException("Couldn't save the scores")
        Log.i("MovieImdb", "updated: $n of $total titles in ${System.currentTimeMillis() - start} ms")
    }

    private fun link(code: Int) = learned[code] ?: shipped.find(code)
    private fun link(t: Title) = link(t.code)

    fun learn(t: Title, imdbId: String?) {
        val id = imdbId?.removePrefix("tt")?.toIntOrNull() ?: return
        if (link(t) != id) { learned[t.code] = id; synchronized(learnedFile) { learnedFile.appendText("${t.code} $id\n") } }
    }

    /** (score, votes), or null when IMDb has fewer than 10 votes or the title isn't linked. */
    fun rating(t: Title, imdbId: String? = null): Pair<Double, Int>? {
        val id = imdbId?.removePrefix("tt")?.toIntOrNull() ?: link(t) ?: return null
        return ratings?.find(id)?.let { (it and 127) / 10.0 to (it ushr 7) }
    }

    /** Adds IMDb scores. With [ask], TMDB is asked once for the IMDb ID of titles that aren't in the shipped links. */
    suspend fun attach(list: List<Title>, ask: Boolean = true): List<Title> = coroutineScope {
        if (ask) list.filter { link(it) == null }.map { t -> async {
            try {
                learn(t, Api.tmdb("/3/${if (t.tv) "tv" else "movie"}/${t.id}/external_ids").str("imdb_id"))
                learned.putIfAbsent(t.code, 0) // no IMDb page: don't ask again until the app restarts
            } catch (e: CancellationException) { throw e } catch (e: Exception) { }
        } }.awaitAll()
        list.map { t -> rating(t)?.let { t.copy(imScore = it.first, imVotes = it.second) } ?: t }
    }
    fun linked(t: Title) = link(t) != null
}
