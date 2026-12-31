package dev.t3.mobile

import android.Manifest
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.t3.mobile.voice.Dictation
import dev.t3.mobile.voice.PlatformDictation
import dev.t3.mobile.voice.speechLocale
import kotlinx.coroutines.*

@Composable
fun VoiceControls(
    enabled: Boolean,
    append: (String) -> Unit,
    error: (String) -> Unit,
    language: String? = null,
    preview: ((String) -> Unit)? = null,
    listening: ((Boolean) -> Unit)? = null,
) {
    val context = LocalContext.current.applicationContext
    val prefs = remember { context.getSharedPreferences("speech", Context.MODE_PRIVATE) }
    var lang by remember { mutableStateOf(prefs.getString("lang", tr("it", "en")) ?: "it") }
    val selectedLanguage = language ?: lang
    val engine = remember { Dictation(context) }
    val platform = remember { PlatformDictation(context) }
    var partial by remember { mutableStateOf("") }
    // The engine of the recording in progress; the preference can change under it.
    var usingPlatform by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var finishing by remember { mutableStateOf(false) }
    val onText by rememberUpdatedState(append)
    fun cancel() {
        job?.let {
            it.cancel()
            engine.cancel()
        }
    }
    val androidVoice = LocalPrefs.current.androidVoice
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { cancel() }
    DisposableEffect(engine) { onDispose { cancel() } }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted)
                error(
                    tr(
                        "Consenti l’accesso al microfono per dettare.",
                        "Allow microphone access to dictate.",
                    )
                )
            else if (job == null) {
                usingPlatform = androidVoice
                job =
                    scope.launch(start = CoroutineStart.LAZY) {
                        try {
                            val show = { heard: String -> partial = heard }
                            val text =
                                (if (usingPlatform) platform.record(selectedLanguage, show)
                                    else engine.record(selectedLanguage, show))
                                    .trim()
                            if (text.isEmpty())
                                error(tr("Nessuna voce rilevata", "No speech detected"))
                            else onText(text)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error(e.message ?: "TinyASR")
                        } finally {
                            partial = ""
                            finishing = false
                            job = null
                        }
                    }
                job?.start()
            }
        }
    val systemInput =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result
            ->
            if (result.resultCode == android.app.Activity.RESULT_OK)
                result.data
                    ?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
                    ?.firstOrNull()
                    ?.let(onText)
        }
    var seconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(job, finishing) {
        seconds = 0
        while (job != null && !finishing) {
            delay(1000)
            seconds++
        }
    }
    LaunchedEffect(partial, job) {
        preview?.invoke(partial)
        listening?.invoke(job != null)
    }
    if (job != null) {
        Text(
            if (finishing) "…" else "%d:%02d".format(seconds / 60, seconds % 60),
            style = type.labelLarge,
            color = colors.error,
        )
    } else if (language == null)
        TextButton(
            {
                lang = if (lang == "it") "en" else "it"
                prefs.edit().putString("lang", lang).apply()
            },
            enabled = job == null,
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier.width(48.dp),
        ) {
            Text(lang.uppercase())
        }
    if (job != null) Glyph(Icons.Rounded.Close, tr("Annulla", "Cancel"), ::cancel)
    Box {
        if (job != null && preview == null && partial.isNotEmpty()) PartialTranscript(partial)
        FilledTonalIconButton(
            {
                if (job == null && androidVoice && !platform.available()) {
                    try {
                        systemInput.launch(
                            android.content
                                .Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                .putExtra(
                                    android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                    android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                                )
                                .putExtra(
                                    android.speech.RecognizerIntent.EXTRA_LANGUAGE,
                                    speechLocale(selectedLanguage),
                                )
                        )
                    } catch (e: android.content.ActivityNotFoundException) {
                        error(
                            tr(
                                "Servizio Android assente. Seleziona TinyASR.",
                                "Android recognizer unavailable. Select TinyASR.",
                            )
                        )
                    }
                } else if (job == null) permission.launch(Manifest.permission.RECORD_AUDIO)
                else {
                    finishing = true
                    if (usingPlatform) platform.stop() else engine.stop()
                }
            },
            enabled = (enabled || job != null) && !finishing,
            modifier = Modifier.size(48.dp),
            shape = if (job == null) CircleShape else RoundedCornerShape(14.dp),
        ) {
            if (finishing) CircularProgressIndicator(Modifier.size(22.dp))
            else if (job != null) Icon(Icons.Rounded.Stop, tr("Trascrivi", "Transcribe"))
            else
                Icon(
                    Icons.Rounded.Mic,
                    if (androidVoice) "Android"
                    else tr("Detta con TinyASR", "Dictate with TinyASR"),
                )
        }
    }
}

/** A preview above the microphone. Only the final transcript is added to the draft. */
@Composable
private fun PartialTranscript(text: String) {
    val above = remember {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ) =
                IntOffset(
                    (anchorBounds.right - popupContentSize.width).coerceAtLeast(0),
                    (anchorBounds.top - popupContentSize.height).coerceAtLeast(0),
                )
        }
    }
    Popup(above) {
        Surface(
            Modifier.padding(bottom = 8.dp).widthIn(max = 320.dp),
            shape = RoundedCornerShape(20.dp),
            color = colors.surfaceContainerHighest,
            shadowElevation = 3.dp,
        ) {
            // Reverse scrolling keeps the newest words in view.
            Text(
                text,
                Modifier.heightIn(max = 140.dp)
                    .verticalScroll(rememberScrollState(), reverseScrolling = true)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                style = type.bodyLarge,
            )
        }
    }
}

@Composable
fun Notebook(
    draft: String,
    edit: (String) -> Unit,
    back: () -> Unit,
    error: (String) -> Unit,
    insert: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("speech", Context.MODE_PRIVATE) }
    var lang by remember { mutableStateOf(prefs.getString("lang", tr("it", "en")) ?: "it") }
    var partial by remember { mutableStateOf("") }
    var recording by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(Icons.Rounded.Close, tr("Chiudi", "Close"), back)
            Text(
                tr("Dettatura", "Dictation"),
                style = type.headlineSmall,
                modifier = Modifier.weight(1f),
            )
            val clipboard = androidx.compose.ui.platform.LocalClipboard.current
            val scope = rememberCoroutineScope()
            Glyph(Icons.Rounded.ContentCopy, tr("Copia", "Copy")) {
                scope.launch {
                    clipboard.setClipEntry(
                        androidx.compose.ui.platform.ClipEntry(
                            android.content.ClipData.newPlainText("Cadenza", draft)
                        )
                    )
                }
            }
        }
        if (!recording)
            Choices(listOf("it", "en"), lang, { if (it == "it") "Italiano" else "English" }) {
                lang = it
                prefs.edit().putString("lang", it).apply()
            }
        Row(
            Modifier.fillMaxWidth().padding(vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            if (recording) Beats() else Icon(Icons.Rounded.GraphicEq, null, tint = colors.primary)
            Text(
                if (LocalPrefs.current.androidVoice)
                    tr("Android può usare la rete.", "Android may use the network.")
                else "Telegram TinyASR · Offline",
                style = type.bodyMedium,
                color = colors.onSurfaceVariant,
            )
        }
        TextField(
            if (recording) draft.appendSpeech(partial) else draft,
            edit,
            Modifier.fillMaxWidth().weight(1f),
            readOnly = recording,
            placeholder = { Text(tr("Scrivi o detta…", "Type or dictate…")) },
            shape = RoundedCornerShape(26.dp),
            colors = fieldColors(),
            textStyle = type.titleLarge,
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            VoiceControls(
                true,
                { edit(draft.appendSpeech(it)) },
                error,
                lang,
                { partial = it },
                { recording = it },
            )
            if (insert != null && !recording) {
                Spacer(Modifier.width(10.dp))
                FilledIconButton(insert, enabled = draft.isNotBlank()) {
                    Icon(Icons.Rounded.Check, tr("Inserisci nella chat", "Insert in chat"))
                }
            }
        }
    }
}

fun String.appendSpeech(text: String) = if (isBlank()) text else trimEnd() + " " + text

@Composable
fun fieldColors() =
    TextFieldDefaults.colors(
        focusedContainerColor = colors.surfaceContainer,
        unfocusedContainerColor = colors.surfaceContainer,
        focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
        unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
    )
