package dev.moviefinder

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable

/** Somewhere your ratings are saved. */
interface Destination {
    val id: String
    val label: String
    /** Time to leave between two ratings. */
    val pause: Long get() = 0
    suspend fun send(j: Job): Step
}

object Tmdb : Destination {
    override val id = "TMDB"; override val label = "TMDB"
    override suspend fun send(j: Job): Step { Api.save(j); return Step(State.DONE) }
}

/**
 * Lets you add your own destinations without changing the app: put a folder with java/ and assets/ anywhere, define
 * `val ADDON: Addon? = ...` in this package there, and set addon.dir in local.properties.
 */
interface Addon {
    val destinations: List<Destination>
    /** Called when the screen is created. Returns the view to show, usually [app] itself or something around it. */
    fun attach(activity: ComponentActivity, app: View, sender: Sender): View = app
    /** Shown at the top of Settings. */
    @Composable fun Settings() {}
    /** Also makes titles searchable in this language, for example "ru-RU". Without it the phone's own languages are used. */
    val titleLanguage: String? get() = null
}

val DESTINATIONS: List<Destination> = listOf(Tmdb) + ADDON?.destinations.orEmpty()
