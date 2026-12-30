package dev.moviefinder

import android.content.Context
import android.util.Log
import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class State { WAITING, RUNNING, DONE, SKIPPED, LOGIN, FAILED, CHOOSE }
data class Found(val url: String, val name: String, val year: Int)
/** [options]: pages that might be this title, for you to confirm. */
data class Step(val state: State = State.WAITING, val note: String = "", val tries: Int = 0, val options: List<Found> = emptyList()) {
    val lost get() = state == State.SKIPPED && "not found" in note
}

/** One rating on its way. [rating] is 1..10, or 0 for watched without a rating; [steps] has one entry per destination. */
data class Job(val id: Int, val tv: Boolean, val name: String, val year: String, val rating: Int, val time: Long, val steps: Map<String, Step> = DESTINATIONS.associate { it.id to Step() }) {
    val key get() = (if (tv) "t" else "m") + id
    val open get() = steps.values.any { it.state == State.WAITING || it.state == State.RUNNING }
    val stuck get() = steps.values.any { it.state == State.LOGIN || it.state == State.FAILED || it.state == State.CHOOSE }
    val lost get() = steps.values.any { it.lost }
}

/** Saved after every change, so a rating is never lost if the app closes half way. */
class Jobs(ctx: Context) {
    private val file = File(ctx.filesDir, "jobs.json")
    val list = mutableStateListOf<Job>()

    init {
        runCatching { JSONArray(file.readText()).objects().forEach { o ->
            val s = o.getJSONObject("steps")
            list += Job(o.getInt("id"), o.getBoolean("tv"), o.getString("name"), o.getString("year"), o.getInt("rating"), o.getLong("time"), DESTINATIONS.associate { d ->
                val x = s.optJSONObject(d.id) ?: return@associate d.id to Step(State.SKIPPED, "wasn't set up then")
                val st = State.valueOf(x.getString("state"))
                d.id to Step(if (st == State.RUNNING) State.WAITING else st, x.getString("note"), x.getInt("tries"),
                    x.optJSONArray("options")?.objects().orEmpty().map { Found(it.getString("url"), it.getString("name"), it.getInt("year")) })
            })
        } }.onFailure { if (file.exists()) Log.w("MovieSync", "jobs file unreadable", it) }
    }

    private fun save() {
        val a = JSONArray(list.map { j -> JSONObject().put("id", j.id).put("tv", j.tv).put("name", j.name).put("year", j.year).put("rating", j.rating).put("time", j.time)
            .put("steps", JSONObject().also { o -> j.steps.forEach { (k, v) -> o.put(k, JSONObject().put("state", v.state.name).put("note", v.note).put("tries", v.tries)
                .put("options", JSONArray(v.options.map { JSONObject().put("url", it.url).put("name", it.name).put("year", it.year) }))) } }) })
        val tmp = File(file.path + ".tmp"); tmp.writeText(a.toString()); tmp.renameTo(file)
    }

    fun add(t: Title, rating: Int) {
        list.removeAll { it.key == t.key }
        list.add(0, Job(t.id, t.tv, t.name, t.year, rating, System.currentTimeMillis()))
        while (list.size > 100) { val i = list.indexOfLast { !it.open && !it.stuck }; if (i < 0) break; list.removeAt(i) }
        save()
    }

    /** [time] identifies the job, so a result for an old rating can't mark a newer one as done. */
    fun set(time: Long, to: String, step: Step) {
        val i = list.indexOfFirst { it.time == time }; if (i < 0) return
        list[i] = list[i].copy(steps = list[i].steps + (to to step)); save()
    }

    fun retry(which: (Job, String, Step) -> Boolean) {
        for (i in list.indices) list[i] = list[i].copy(steps = list[i].steps.mapValues { (d, st) -> if ((st.state == State.FAILED || st.state == State.LOGIN || st.lost) && which(list[i], d, st)) Step() else st })
        save()
    }
    fun next(): Pair<Job, Destination>? = list.asReversed().firstNotNullOfOrNull { j -> DESTINATIONS.firstOrNull { j.steps[it.id]?.state == State.WAITING }?.let { j to it } }
}

/** Pages found by searching or confirmed by you, so each title is only looked up once. */
class Links(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("links", Context.MODE_PRIVATE)
    fun get(key: String, site: String): String? = prefs.getString("$key $site", null)
    fun put(key: String, site: String, url: String) = prefs.edit().putString("$key $site", url).apply()
}

/** Works through the queue, one rating and one destination at a time. */
class Sender(val jobs: Jobs, private val scope: CoroutineScope) {
    private var work: kotlinx.coroutines.Job? = null
    var paused = false; private set
    /** Called when the queue is empty again. */
    var onIdle: () -> Unit = {}

    fun start() {
        if (paused || work?.isActive == true) return
        work = scope.launch {
            var any = false
            while (true) {
                val (job, to) = jobs.next() ?: break
                any = true
                val tries = (job.steps[to.id]?.tries ?: 0) + 1
                jobs.set(job.time, to.id, Step(State.RUNNING, "", tries))
                val r = try { to.send(job) } catch (e: CancellationException) { jobs.set(job.time, to.id, Step(State.WAITING, "", tries - 1)); throw e }
                    catch (e: Exception) { Step(State.FAILED, if (e is HttpError) e.message!! else "No connection") }
                Log.i("MovieSync", "${to.id} ${job.key} -> ${r.state} ${r.note}")
                jobs.set(job.time, to.id, r.copy(tries = tries))
                if (r.state != State.SKIPPED) delay(to.pause)
            }
            if (any) onIdle()
        }
    }

    fun pause() { paused = true; work?.cancel() }
    fun resume() { paused = false; scope.launch { work?.join(); start() } }
}
