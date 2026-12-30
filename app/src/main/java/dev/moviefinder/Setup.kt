package dev.moviefinder

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

const val CREDIT = "This application uses TMDB and the TMDB APIs but is not endorsed, certified, or otherwise approved by TMDB."

@Composable
fun TmdbLogo() = Image(painterResource(R.drawable.tmdb_logo), "TMDB", Modifier.size(123.dp, 16.dp))

/** First start: connects the app to your own TMDB account. */
@Composable
fun SetupScreen(done: () -> Unit) {
    val ctx = LocalContext.current; val scope = rememberCoroutineScope(); val dim = MaterialTheme.colorScheme.onSurfaceVariant
    var token by remember { mutableStateOf("") }; var busy by remember { mutableStateOf(false) }; var note by remember { mutableStateOf<String?>(null) }
    fun view(u: Uri) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, u)) }.onFailure { note = "No browser found on this phone." } }
    fun run(f: suspend () -> Unit) { if (busy) return; busy = true; note = null; scope.launch {
        try { f() } catch (e: CancellationException) { throw e } catch (e: Exception) { note = e.message?.takeIf { "TMDB" in it || e is HttpError } ?: "No connection to TMDB" } finally { busy = false }
    } }
    fun finish(quiet: Boolean) = run { if (Account.finish()) done() else if (!quiet) note = "TMDB says it isn't approved yet." }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (Account.asked) finish(true) }
    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(20.dp), Arrangement.spacedBy(14.dp)) {
        Text("Movie Finder", style = MaterialTheme.typography.headlineMedium)
        Text("Connect your free TMDB account. Your ratings, watched titles and watchlist are kept there.", color = dim)
        if (!Account.asked) {
            Text("1. Get your token", style = MaterialTheme.typography.titleMedium)
            Text("Sign in on TMDB, open Settings → API, request a key for personal use, then copy the \"API Read Access Token\".", color = dim)
            OutlinedButton({ view(Uri.parse("https://www.themoviedb.org/settings/api")) }, Modifier.fillMaxWidth()) { Text("Open TMDB") }
            Text("2. Paste it here", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(token, { token = it.trim(); note = null }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("API Read Access Token") }, visualTransformation = PasswordVisualTransformation())
            Button({ Account.problem(token)?.let { note = it } ?: run { view(Account.ask(token)) } }, Modifier.fillMaxWidth(), enabled = token.isNotEmpty() && !busy) { Text("Connect") }
        } else {
            Text("3. Approve it on TMDB", style = MaterialTheme.typography.titleMedium)
            Text("Approve Movie Finder on the page that opened, then come back here.", color = dim)
            Button({ finish(false) }, Modifier.fillMaxWidth(), enabled = !busy) { Text("I've approved it") }
            OutlinedButton({ view(Account.page()) }, Modifier.fillMaxWidth(), enabled = !busy) { Text("Open the page again") }
            TextButton({ Account.cancel(); note = null }, enabled = !busy) { Text("Start over") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        note?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.height(8.dp)); TmdbLogo(); Text(CREDIT, style = MaterialTheme.typography.bodySmall, color = dim)
    }
}
