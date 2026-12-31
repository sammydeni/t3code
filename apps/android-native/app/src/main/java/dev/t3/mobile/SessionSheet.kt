@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package dev.t3.mobile

import androidx.compose.animation.*
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.t3.mobile.net.*
import kotlinx.coroutines.*

internal data class SessionSettings(
    val model: ModelChoice?,
    val mode: RuntimeMode,
    val plan: InteractionMode,
    val delivery: Delivery,
    val branch: String,
    val fromOrigin: Boolean,
)

internal fun RuntimeMode.label() =
    when (this) {
        RuntimeMode.SUPERVISED -> tr("Chiedi conferma", "Ask first")
        RuntimeMode.AUTO_ACCEPT_EDITS -> tr("Accetta modifiche", "Accept edits")
        RuntimeMode.AUTO -> tr("Automatico", "Auto")
        RuntimeMode.FULL_ACCESS -> tr("Accesso completo", "Full access")
    }

internal fun Delivery.label() =
    when (this) {
        Delivery.AUTO -> tr("Automatico", "Auto")
        Delivery.QUEUE -> tr("In coda", "Queue")
        Delivery.STEER -> tr("Guida il turno", "Steer")
        Delivery.RESTART -> tr("Interrompi e invia", "Restart")
    }

@Composable
internal fun <T> Choices(values: List<T>, current: T?, label: (T) -> String, change: (T) -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        values.forEach { item ->
            val active = item == current
            val radius by animateDpAsState(if (active) 24.dp else 10.dp)
            val tone by
                animateColorAsState(if (active) colors.primary else colors.surfaceContainerHigh)
            Surface(
                { change(item) },
                Modifier.heightIn(min = 48.dp).semantics {
                    selected = active
                    role = Role.RadioButton
                },
                shape = RoundedCornerShape(radius),
                color = tone,
                contentColor = if (active) colors.onPrimary else colors.onSurface,
            ) {
                Box(
                    Modifier.padding(horizontal = 15.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label(item),
                        style = type.labelLarge,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
internal fun Section(
    icon: ImageVector,
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        color = colors.surfaceContainerLowest,
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Icon(icon, null, tint = colors.primary, modifier = Modifier.size(21.dp))
                Text(title, style = type.titleMedium, fontWeight = FontWeight.Bold)
            }
            content()
        }
    }
}

@Composable
internal fun ToggleRow(text: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f).padding(end = 10.dp), style = type.bodyLarge)
        Switch(
            checked,
            change,
            thumbContent =
                if (checked) {
                    { Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) }
                } else null,
        )
    }
}

@Composable
internal fun SessionSheet(
    initial: SessionSettings,
    providers: List<T3Provider>,
    isNew: Boolean,
    working: Boolean,
    dismiss: () -> Unit,
    save: suspend (SessionSettings) -> Unit,
) {
    var state by remember { mutableStateOf(initial) }
    var choose by remember { mutableStateOf(initial.model == null) }
    var query by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val model = state.model
    val provider = providers.find { it.instanceId == model?.instanceId }
    val current = provider?.models?.find { it.slug == model?.model }
    val modes = provider?.runtimeModes.orEmpty().ifEmpty { RuntimeMode.entries }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val density = androidx.compose.ui.platform.LocalDensity.current
    ModalBottomSheet(
        { if (!saving) dismiss() },
        sheetState = sheet,
        containerColor = colors.surface,
        dragHandle = null,
        shape = RoundedCornerShape(topStart = 34.dp, topEnd = 34.dp),
    ) {
        CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides density) {
            Column(
                Modifier.fillMaxWidth().fillMaxHeight(.94f).imePadding().padding(horizontal = 16.dp)
            ) {
                Box(Modifier.align(Alignment.CenterHorizontally)) {
                    BottomSheetDefaults.DragHandle()
                }
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (choose) tr("Modelli", "Models") else tr("Sessione", "Session"),
                        Modifier.weight(1f).padding(start = 6.dp),
                        style = type.headlineMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    FilledTonalIconButton(
                        { if (choose) choose = false else dismiss() },
                        enabled = !saving,
                    ) {
                        Icon(
                            if (choose) Icons.AutoMirrored.Rounded.ArrowBack
                            else Icons.Rounded.Close,
                            tr("Chiudi", "Close"),
                        )
                    }
                }
                if (choose) {
                    TextField(
                        query,
                        { query = it },
                        Modifier.fillMaxWidth(),
                        placeholder = {
                            Text(tr("Cerca agente o modello", "Search providers and models"))
                        },
                        leadingIcon = { Icon(Icons.Rounded.Search, null) },
                        singleLine = true,
                        shape = pill,
                        colors = fieldColors(),
                    )
                    LazyColumn(
                        Modifier.weight(1f),
                        contentPadding = PaddingValues(vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        providers.forEach { p ->
                            val models =
                                p.models.filter {
                                    p.name.contains(query, true) ||
                                        it.name.contains(query, true) ||
                                        it.slug.contains(query, true)
                                }
                            if (models.isEmpty() && query.isNotBlank()) return@forEach
                            item {
                                Text(
                                    p.name,
                                    Modifier.padding(10.dp),
                                    style = type.titleMedium,
                                    color = colors.primary,
                                )
                                p.message?.let {
                                    Text(it, Modifier.padding(10.dp), style = type.bodySmall)
                                }
                            }
                            items(models) { m ->
                                val active =
                                    p.instanceId == model?.instanceId && m.slug == model.model
                                Surface(
                                    {
                                        if (!active)
                                            state =
                                                state.copy(
                                                    model = ModelChoice(p.instanceId, m.slug),
                                                    mode =
                                                        if (
                                                            p.runtimeModes.isEmpty() ||
                                                                state.mode in p.runtimeModes
                                                        )
                                                            state.mode
                                                        else RuntimeMode.SUPERVISED,
                                                    plan =
                                                        if (p.supportsPlanMode) state.plan
                                                        else InteractionMode.DEFAULT,
                                                )
                                        choose = false
                                    },
                                    enabled = p.usable,
                                    shape = RoundedCornerShape(18.dp),
                                    color =
                                        if (active) colors.primaryContainer
                                        else colors.surfaceContainerLowest,
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(16.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            m.name,
                                            Modifier.weight(1f),
                                            color =
                                                if (p.usable) colors.onSurface else colors.outline,
                                        )
                                        if (active)
                                            Icon(
                                                Icons.Rounded.CheckCircle,
                                                tr("Selezionato", "Selected"),
                                                tint = colors.primary,
                                            )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        Surface(
                            { choose = true },
                            Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(26.dp),
                            color = colors.primaryContainer,
                        ) {
                            Row(
                                Modifier.padding(18.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Box(
                                    Modifier.size(48.dp).background(colors.primary, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Rounded.AutoAwesome, null, tint = colors.onPrimary)
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        provider?.name ?: tr("Agente", "Agent"),
                                        style = type.labelLarge,
                                    )
                                    Text(
                                        current?.name
                                            ?: model?.model
                                            ?: tr("Scegli modello", "Choose model"),
                                        style = type.titleLarge,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                Icon(Icons.Rounded.UnfoldMore, tr("Cambia modello", "Change model"))
                            }
                        }
                        Section(Icons.Rounded.Shield, tr("Permessi", "Permissions")) {
                            Choices(modes, state.mode, { it.label() }) {
                                state = state.copy(mode = it)
                            }
                            if (state.mode !in modes)
                                Text(
                                    tr(
                                        "Scegli un livello di permesso per questo modello.",
                                        "Choose a permission level for this model.",
                                    ),
                                    color = colors.error,
                                )
                            if (state.mode == RuntimeMode.FULL_ACCESS)
                                Text(
                                    tr(
                                        "L’agente può eseguire comandi senza conferma.",
                                        "The agent can run commands without asking.",
                                    ),
                                    color = colors.error,
                                    style = type.bodySmall,
                                )
                            if (provider?.supportsPlanMode == true)
                                ToggleRow(
                                    tr("Pianifica prima di agire", "Plan mode"),
                                    state.plan == InteractionMode.PLAN,
                                ) {
                                    state =
                                        state.copy(
                                            plan =
                                                if (it) InteractionMode.PLAN
                                                else InteractionMode.DEFAULT
                                        )
                                }
                        }
                        if (current != null && model != null && current.options.isNotEmpty()) {
                            Section(
                                Icons.Rounded.Tune,
                                tr("Opzioni del modello", "Model options"),
                            ) {
                                current.options.forEach { option ->
                                    fun set(value: Any) {
                                        state =
                                            state.copy(
                                                model =
                                                    model.copy(
                                                        options =
                                                            model.options + (option.id to value)
                                                    )
                                            )
                                    }
                                    when (option) {
                                        is ModelOption.Select -> {
                                            Text(
                                                option.label,
                                                style = type.labelLarge,
                                                color = colors.onSurfaceVariant,
                                            )
                                            Choices(
                                                option.choices.map { it.id },
                                                model.options[option.id] as? String
                                                    ?: option.current,
                                                { id ->
                                                    option.choices.first { it.id == id }.label
                                                },
                                            ) {
                                                set(it)
                                            }
                                        }
                                        is ModelOption.Toggle ->
                                            ToggleRow(
                                                option.label,
                                                model.options[option.id] as? Boolean
                                                    ?: option.current,
                                            ) {
                                                set(it)
                                            }
                                    }
                                }
                            }
                        }
                        if (isNew)
                            Section(Icons.Rounded.AccountTree, tr("Area di lavoro", "Workspace")) {
                                OutlinedTextField(
                                    state.branch,
                                    { state = state.copy(branch = it) },
                                    Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    label = {
                                        Text(
                                            tr("Ramo di base (opzionale)", "Base branch (optional)")
                                        )
                                    },
                                    shape = RoundedCornerShape(16.dp),
                                )
                                if (state.branch.isNotBlank())
                                    ToggleRow(
                                        tr("Parti da origin", "Start from origin"),
                                        state.fromOrigin,
                                    ) {
                                        state = state.copy(fromOrigin = it)
                                    }
                                else
                                    Text(
                                        tr(
                                            "Lascia vuoto per lavorare nella cartella del progetto.",
                                            "Leave empty to work in the project folder.",
                                        ),
                                        style = type.bodySmall,
                                    )
                            }
                        if (working)
                            Section(
                                Icons.AutoMirrored.Rounded.Send,
                                tr("Prossimo messaggio", "Next message"),
                            ) {
                                Choices(Delivery.entries, state.delivery, { it.label() }) {
                                    state = state.copy(delivery = it)
                                }
                            }
                        Spacer(Modifier.height(6.dp))
                    }
                    error?.let { Text(it, color = colors.error) }
                    Button(
                        {
                            val result = state
                            saving = true
                            scope.launch {
                                try {
                                    save(result)
                                    dismiss()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    error = e.message
                                } finally {
                                    saving = false
                                }
                            }
                        },
                        Modifier.fillMaxWidth().padding(vertical = 10.dp).height(56.dp),
                        enabled = !saving && model != null && state.mode in modes,
                    ) {
                        if (saving) CircularProgressIndicator(Modifier.size(22.dp))
                        else {
                            Icon(Icons.Rounded.Check, null)
                            Spacer(Modifier.width(10.dp))
                            Text(tr("Applica", "Apply"), style = type.titleMedium)
                        }
                    }
                }
            }
        }
    }
}
