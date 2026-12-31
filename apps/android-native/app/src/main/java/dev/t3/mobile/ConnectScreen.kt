package dev.t3.mobile

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.t3.mobile.net.*
import kotlinx.coroutines.*

internal class Login : ViewModel() {
    var verification by mutableStateOf<Verification?>(null)
    var hosts by mutableStateOf<List<CloudHost>?>(null)
    var failure by mutableStateOf<String?>(null)
    var selected by mutableStateOf<CloudHost?>(null)
    private var job: Job? = null

    fun reset() {
        job?.cancel()
        job = null
        verification = null
        hosts = null
        failure = null
        selected = null
    }

    fun begin() {
        if (job != null) return
        job = viewModelScope.launch {
            try {
                hosts = ConnectDiscovery().discover { verification = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure =
                    if (e is IllegalStateException) e.message
                    else tr("Connessione a T3 Connect non riuscita.", "Could not reach T3 Connect.")
            } finally {
                if (isActive) verification = null
            }
        }
    }
}

@Composable
internal fun ConnectScreen(
    saved: List<dev.t3.mobile.net.T3Server>,
    resume: (String) -> Unit,
    busy: Boolean,
    error: String?,
    pair: (String, String, String?) -> Unit,
    close: () -> Unit,
) {
    val login: Login = viewModel()
    val context = LocalContext.current
    var browserError by remember { mutableStateOf(false) }
    fun browser(url: String) {
        browserError =
            runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .addCategory(Intent.CATEGORY_BROWSABLE)
                )
            }
                .isFailure
    }
    fun tab(url: String) {
        browserError =
            runCatching {
                androidx.browser.customtabs.CustomTabsIntent.Builder()
                    .setShowTitle(true)
                    .build()
                    .launchUrl(context, Uri.parse(url))
            }
                .isFailure
    }
    fun back() {
        if (login.selected != null) login.selected = null
        else {
            login.reset()
            close()
        }
    }
    BackHandler { back() }
    LaunchedEffect(login) { login.begin() }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(Icons.AutoMirrored.Rounded.ArrowBack, tr("Indietro", "Back"), ::back)
            Text("T3 Connect", style = type.titleLarge)
        }
        val selected = login.selected
        val verify = login.verification
        val hosts = login.hosts
        when {
            selected != null -> {
                Heading(selected.name)
                Section(Icons.Rounded.Link, tr("Autorizza il telefono", "Authorize this phone")) {
                    Text(
                        tr(
                            "Crea un link monouso per questo computer con lo stesso account Google. Copia il codice, poi torna qui.",
                            "Create a one-time link for this computer with the same Google account. Copy the code, then return here.",
                        )
                    )
                    FilledTonalButton(
                        {
                            tab(
                                "https://app.t3.codes/settings/access?machine=" +
                                    Uri.encode(selected.id) +
                                    "#create-pairing-link"
                            )
                        },
                        Modifier.fillMaxWidth(),
                    ) {
                        Text(tr("Crea link su T3", "Create link on T3"))
                    }
                    Text(selected.url.host, style = type.bodySmall, color = colors.onSurfaceVariant)
                }
                var code by remember(selected) { mutableStateOf("") }
                OutlinedTextField(
                    code,
                    { code = it },
                    Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(tr("Codice o link monouso", "One-time code or link")) },
                    visualTransformation = PasswordVisualTransformation(),
                    shape = RoundedCornerShape(18.dp),
                )
                if (error != null) Text(error, color = colors.error)
                Button(
                    { pair(selected.url.toString(), code.trim(), selected.id) },
                    Modifier.fillMaxWidth().height(56.dp),
                    enabled = !busy && code.isNotBlank(),
                ) {
                    Text(tr("Collega e apri le chat", "Connect and open chats"))
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            hosts != null -> {
                Heading(tr("I tuoi computer", "Your computers"))
                if (hosts.isEmpty())
                    Text(
                        tr(
                            "Nessun computer con tunnel attivo in questo account.",
                            "No computers with a managed tunnel on this account.",
                        )
                    )
                Text(
                    tr(
                        "Scegli un computer per aprire i suoi progetti e le sue chat.",
                        "Choose a computer to open its projects and chats.",
                    )
                )
                hosts.forEach { host ->
                    val existing = saved.firstOrNull {
                        it.id == host.id + "@" + host.url &&
                            (it.expiresAt ?: Long.MAX_VALUE) > System.currentTimeMillis()
                    }
                    Surface(
                        { if (existing != null) resume(existing.id) else login.selected = host },
                        color =
                            if (existing != null) colors.primaryContainer
                            else colors.surfaceContainerLowest,
                        shape = RoundedCornerShape(24.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Icon(Icons.Rounded.Computer, null, tint = colors.primary)
                            Column(Modifier.weight(1f)) {
                                Text(host.name, style = type.titleMedium)
                                Text(
                                    if (existing != null) tr("Apri chat", "Open chats")
                                    else tr("Abbina telefono", "Pair phone"),
                                    style = type.labelLarge,
                                    color = colors.primary,
                                )
                            }
                            Icon(Icons.Rounded.ChevronRight, null)
                        }
                    }
                }
                TextButton({
                    login.reset()
                    login.begin()
                }) {
                    Text(tr("Cambia account", "Switch account"))
                }
            }
            login.failure != null -> {
                Text(login.failure.orEmpty(), color = colors.error)
                Button({
                    login.reset()
                    login.begin()
                }) {
                    Text(tr("Riprova", "Retry"))
                }
            }
            else -> {
                Heading(tr("Accedi con Google", "Sign in with Google"))
                Text(
                    tr(
                        "Apri la pagina ufficiale di T3, scegli Google e verifica il codice. Dopo l’autorizzazione torna qui per scegliere il computer.",
                        "Open the official T3 page, choose Google and check the code. After authorization, return here to select your computer.",
                    )
                )
                if (verify != null) {
                    Surface(color = colors.primaryContainer, shape = RoundedCornerShape(28.dp)) {
                        Column(
                            Modifier.fillMaxWidth().padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text("accounts.t3.codes", style = type.labelLarge)
                            Text(verify.code, style = type.headlineLarge)
                        }
                    }
                    Text(
                        tr(
                            "T3 può indicare “CLI” durante la verifica. Non condividere il codice.",
                            "T3 may display “CLI” during verification. Keep this code private.",
                        ),
                        style = type.bodySmall,
                    )
                    Button(
                        { browser(verify.url.toString()) },
                        Modifier.fillMaxWidth().height(56.dp),
                    ) {
                        Text(tr("Verifica nel browser", "Verify in browser"))
                    }
                }
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        HorizontalDivider()
        OutlinedButton(
            { tab("https://app.t3.codes/") },
            Modifier.fillMaxWidth().height(56.dp),
        ) {
            Text(tr("Apri le chat web", "Open web chats"))
        }
        if (browserError)
            Text(tr("Nessun browser disponibile.", "No browser available."), color = colors.error)
    }
}
