package com.akasend.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.akasend.app.storage.SourceFiles
import com.akasend.app.ui.AppRoot
import com.akasend.app.ui.Route
import com.akasend.app.ui.theme.AkasendTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val RouteStackSaver = listSaver<List<Route>, String>(
    save = { stack -> stack.map { it.name } },
    restore = { names -> names.mapNotNull { n -> Route.entries.firstOrNull { it.name == n } }.ifEmpty { listOf(Route.HOME) } },
)

class MainActivity : ComponentActivity() {
    private val app get() = application as AkasendApp
    /** Set when files arrive via the Share menu, so the UI jumps to Send. */
    private val sharedRoute = MutableStateFlow<Route?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handleShare(intent)
        setContent {
            val settings by app.settings.state.collectAsStateWithLifecycle()
            // Small back stack: Home → Settings → a settings page → About … ; Back goes one step up.
            var stack by rememberSaveable(stateSaver = RouteStackSaver) { mutableStateOf(listOf(Route.HOME)) }
            fun go(r: Route) {
                stack = when {
                    r == Route.HOME -> listOf(Route.HOME)
                    r == stack.last() -> stack
                    r in stack -> stack.subList(0, stack.indexOf(r) + 1)
                    else -> stack + r
                }
            }
            val shared by sharedRoute.collectAsStateWithLifecycle()
            LaunchedEffect(shared) {
                shared?.let { go(Route.HOME); go(it); sharedRoute.value = null }
            }
            AkasendTheme(settings.theme) {
                AppRoot(app, stack.last(), ::go) { stack = stack.dropLast(1).ifEmpty { listOf(Route.HOME) } }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    /**
     * ACTION_SEND / ACTION_SEND_MULTIPLE. The URI grants last while this task is alive, so file
     * metadata is read now and the bytes are read when sending; unreadable files are flagged.
     */
    private fun handleShare(intent: Intent?) {
        val uris: List<Uri> = when (intent?.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return
        }.filter { it.scheme == "content" } // file:// URIs are refused (no broad storage access)
        if (uris.isEmpty()) return
        lifecycleScope.launch {
            val files = withContext(Dispatchers.IO) { uris.take(1000).map { SourceFiles.describe(contentResolver, it) } }
            if (!app.controller.state.value.isActive) {
                app.selection.value = files
            } else {
                app.selection.value = (app.selection.value + files).distinctBy { it.uri }
            }
            sharedRoute.value = Route.SEND
        }
    }
}
