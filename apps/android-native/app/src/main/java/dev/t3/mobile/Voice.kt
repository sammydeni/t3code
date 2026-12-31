package dev.t3.mobile

import android.Manifest
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.t3.mobile.voice.Dictation
import kotlinx.coroutines.*

@Composable
fun VoiceControls(enabled: Boolean, append: (String) -> Unit, error: (String) -> Unit) {
    val context = LocalContext.current.applicationContext
    val prefs = remember { context.getSharedPreferences("speech", Context.MODE_PRIVATE) }
    var lang by remember { mutableStateOf(prefs.getString("lang", tr("it", "en")) ?: "it") }
    val engine = remember { Dictation(context) }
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
                job =
                    scope.launch(start = CoroutineStart.LAZY) {
                        try {
                            val text = withContext(Dispatchers.IO) { engine.record(lang) }.trim()
                            if (text.isEmpty())
                                error(tr("Nessuna voce rilevata", "No speech detected"))
                            else onText(text)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error(e.message ?: "TinyASR")
                        } finally {
                            finishing = false
                            job = null
                        }
                    }
                job?.start()
            }
        }
    val androidVoice = LocalPrefs.current.androidVoice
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
    if (job != null) {
        Text(
            if (finishing) "…" else "%d:%02d".format(seconds / 60, seconds % 60),
            style = type.labelLarge,
            color = colors.error,
        )
    } else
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
    FilledTonalIconButton(
        {
            if (job == null && androidVoice) {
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
                                if (lang == "it") "it-IT" else "en-US",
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
                engine.stop()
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
                if (androidVoice) "Android" else tr("Detta con TinyASR", "Dictate with TinyASR"),
            )
    }
}

@Composable
fun Notebook(draft: String, edit: (String) -> Unit, back: () -> Unit, error: (String) -> Unit) {
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(Icons.Rounded.Close, tr("Chiudi", "Close"), back)
            Text(
                if (LocalPrefs.current.androidVoice) "Android" else "Telegram TinyASR",
                style = type.titleMedium,
            )
        }
        Spacer(Modifier.height(24.dp))
        Heading(
            if (LocalPrefs.current.androidVoice) tr("Bozza", "Draft")
            else tr("Bozza offline", "Offline draft")
        )
        Text(
            if (LocalPrefs.current.androidVoice)
                tr("Il servizio Android può usare la rete.", "Android speech may use the network.")
            else
                tr(
                    "L’audio resta sul dispositivo. Tocca IT o EN per cambiare lingua.",
                    "Audio stays on this device. Tap IT or EN to switch languages.",
                ),
            Modifier.padding(vertical = 12.dp),
            color = colors.onSurfaceVariant,
        )
        TextField(
            draft,
            edit,
            Modifier.fillMaxWidth().weight(1f),
            placeholder = { Text(tr("Scrivi o detta…", "Type or dictate…")) },
            shape = RoundedCornerShape(26.dp),
            colors = fieldColors(),
            textStyle = type.titleLarge,
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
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
            Spacer(Modifier.weight(1f))
            VoiceControls(true, { edit(draft.appendSpeech(it)) }, error)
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
