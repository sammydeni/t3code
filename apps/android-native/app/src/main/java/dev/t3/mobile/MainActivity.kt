package dev.t3.mobile

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.*
import androidx.lifecycle.compose.*
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.t3.mobile.net.*
import kotlinx.coroutines.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { PersonalizedApp(T3.client(applicationContext)) }
    }
}

class Session : ViewModel() {
    var started = false
    val drafts = mutableStateMapOf<String, String>()
    val snackbar = SnackbarHostState()

    fun report(message: String) {
        viewModelScope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(message)
        }
    }

    fun runAction(block: suspend () -> Unit) = viewModelScope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report(e.message ?: tr("Operazione non riuscita", "Action failed"))
        }
    }
}

@Composable
fun App(client: T3Client, session: Session = viewModel()) {
    LifecycleStartEffect(client) {
        client.setForeground(true)
        if (!session.started) {
            session.started = true
            client.resume()
        }
        onStopOrDispose { client.setForeground(false) }
    }
    val servers by client.servers.collectAsStateWithLifecycle()
    val active by client.activeServerId.collectAsStateWithLifecycle()
    val connection by client.connection.collectAsStateWithLifecycle()
    val shell by client.shell.collectAsStateWithLifecycle()
    var adding by rememberSaveable { mutableStateOf(false) }
    var notebook by rememberSaveable { mutableStateOf(false) }
    var pairing by remember { mutableStateOf(false) }
    var pairError by remember { mutableStateOf<String?>(null) }
    var thread by rememberSaveable(active) { mutableStateOf<String?>(null) }
    var project by rememberSaveable(active) { mutableStateOf<String?>(null) }
    val alerts = LocalPrefs.current.alerts
    val observedThread by rememberUpdatedState(thread)
    LaunchedEffect(active, alerts) {
        if (!alerts || active == null) return@LaunchedEffect
        var before: Map<String, T3Thread> = emptyMap()
        client.shell.collect { snapshot ->
            val rows = snapshot?.threads.orEmpty()
            val change = rows.firstOrNull { row ->
                val old = before[row.id]
                old != null &&
                    row.id != observedThread &&
                    (row.needsAttention && old.pendingRequestId != row.pendingRequestId ||
                        old.working && !row.working)
            }
            before = rows.associateBy { it.id }
            if (change != null)
                launch {
                    session.snackbar.currentSnackbarData?.dismiss()
                    val message =
                        if (change.needsAttention) tr("Richiesta di conferma", "Needs attention")
                        else tr("Turno terminato", "Turn finished")
                    if (
                        session.snackbar.showSnackbar(
                            message + " · " + change.title,
                            tr("Apri", "Open"),
                            duration = SnackbarDuration.Short,
                        ) == SnackbarResult.ActionPerformed
                    ) {
                        project = null
                        thread = change.id
                    }
                }
        }
    }
    val server = servers.find { it.id == active }
    fun back() {
        when {
            notebook -> notebook = false
            adding -> {
                adding = false
                pairError = null
            }
            else -> {
                thread = null
                project = null
            }
        }
    }
    BackHandler(notebook || adding || project != null || thread != null) { back() }
    DisposableEffect(thread, active) {
        thread?.let(client::openThread)
        onDispose { client.closeThread() }
    }
    val scope = rememberCoroutineScope()
    val discovery: Login = viewModel()
    Box(Modifier.safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 820.dp).fillMaxSize()) {
            when {
                notebook ->
                    Notebook(
                        session.drafts["offline"].orEmpty(),
                        { session.drafts["offline"] = it },
                        ::back,
                        session::report,
                    )
                servers.isEmpty() || adding ->
                    Pairing(
                        servers,
                        {
                            client.connect(it)
                            discovery.reset()
                            adding = false
                        },
                        pairing,
                        pairError,
                        { url, code, expectedId ->
                            pairing = true
                            pairError = null
                            scope.launch {
                                try {
                                    when {
                                        expectedId != null ->
                                            client.pairDiscovered(url, expectedId, code)
                                        code.isBlank() -> client.pair(url)
                                        else -> client.pair(url, code)
                                    }
                                    discovery.reset()
                                    adding = false
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    pairError =
                                        e.message
                                            ?: tr("Abbinamento non riuscito", "Pairing failed")
                                } finally {
                                    pairing = false
                                }
                            }
                        },
                        { notebook = true },
                    )
                else -> {
                    if (connection !is T3Connection.Connected) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                when (val state = connection) {
                                    is T3Connection.Blocked -> state.message
                                    is T3Connection.Reconnecting -> state.message
                                    T3Connection.Idle -> tr("Disconnesso", "Disconnected")
                                    else -> tr("Connessione…", "Connecting…")
                                },
                                Modifier.weight(1f),
                                style = type.bodySmall,
                            )
                            TextButton({ client.connect(server?.id ?: servers.first().id) }) {
                                Text(tr("Riprova", "Retry"))
                            }
                        }
                    }
                    if (thread != null || project != null) {
                        key(active, thread, project) {
                            Chat(
                                client,
                                session,
                                thread,
                                shell?.projects?.find { it.id == project },
                                ::back,
                                {
                                    thread = it
                                    project = null
                                },
                            )
                        }
                    } else
                        Home(
                            client,
                            session,
                            server,
                            servers,
                            shell,
                            { adding = true },
                            { notebook = true },
                            { project = it },
                            { thread = it },
                        )
                }
            }
        }
        SnackbarHost(session.snackbar, Modifier.align(Alignment.BottomCenter))
    }
}
