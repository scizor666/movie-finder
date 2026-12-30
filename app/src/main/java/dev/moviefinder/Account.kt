package dev.moviefinder

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject

class App : Application() { override fun onCreate() { super.onCreate(); Account.open(this) } }

/** Your own TMDB token and the access you approved with it. Kept only in this app's private storage, which is left out of backups. */
object Account {
    private const val LIST = "Watched"
    private lateinit var prefs: android.content.SharedPreferences
    private fun get(k: String) = prefs.getString(k, "")!!
    val access get() = get("access"); val account get() = get("account"); val session get() = get("session"); val list get() = get("list")
    /** True once everything is in place. */
    var ready by mutableStateOf(false); private set
    /** True while TMDB is waiting for you to approve the app. */
    var asked by mutableStateOf(false); private set

    fun open(ctx: Context) { prefs = ctx.getSharedPreferences("account", Context.MODE_PRIVATE); refresh() }
    private fun refresh() { ready = list.isNotEmpty(); asked = !ready && get("request").isNotEmpty() }

    private suspend fun post(path: String, token: String, body: JSONObject) = Api.get("https://api.themoviedb.org$path", token, "POST", body)

    /** What's wrong with a pasted token, if anything. TMDB shows a short key right above the long token. */
    fun problem(s: String) = when {
        s.matches(Regex("[0-9a-f]{32}")) -> "That's the short API Key. Copy the long API Read Access Token below it."
        s.count { it == '.' } != 2 || s.length < 100 -> "That doesn't look like an API Read Access Token. It's long and starts with \"eyJ\"."
        else -> null
    }

    /** Returns the TMDB page where you approve the app. */
    suspend fun ask(token: String): Uri {
        val r = try { post("/4/auth/request_token", token, JSONObject().put("redirect_to", "moviefinder://connected")).getString("request_token") }
            catch (e: HttpError) { throw if (e.code == 401) java.io.IOException("TMDB doesn't know this token. Copy it again?") else e }
        prefs.edit().putString("token", token).putString("request", r).apply(); refresh()
        return page()
    }
    fun page(): Uri = Uri.parse("https://www.themoviedb.org/auth/access").buildUpon().appendQueryParameter("request_token", get("request")).build()
    fun cancel() { prefs.edit().clear().apply(); refresh() }

    /** After you approved it. Returns false while TMDB says you haven't. */
    suspend fun finish(): Boolean {
        if (access.isEmpty()) {
            val a = try { post("/4/auth/access_token", get("token"), JSONObject().put("request_token", get("request"))) }
                catch (e: HttpError) { if (e.code in 400..499) return false else throw e }
            prefs.edit().putString("access", a.getString("access_token")).putString("account", a.getString("account_id")).apply()
        }
        if (session.isEmpty()) prefs.edit().putString("session", post("/3/authentication/session/convert/4", get("token"), JSONObject().put("access_token", access)).getString("session_id")).apply()
        findList()
        prefs.edit().remove("request").apply(); refresh()
        return true
    }

    /** TMDB has no "watched, not rated", so the app keeps those in a private list on your account. */
    suspend fun findList() {
        var id: Int? = null; var page = 1
        while (id == null) {
            val o = Api.tmdb("/4/account/$account/lists", "page" to page)
            id = o.getJSONArray("results").objects().find { it.str("name") == LIST }?.getInt("id")
            if (page++ >= o.optInt("total_pages")) break
        }
        if (id == null) id = post("/4/list", access, JSONObject().put("name", LIST).put("description", "Watched but not rated").put("iso_639_1", "en").put("public", false)).getInt("id")
        prefs.edit().putString("list", id.toString()).apply()
    }
}
