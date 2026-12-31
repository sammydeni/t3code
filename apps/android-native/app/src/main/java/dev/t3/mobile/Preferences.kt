package dev.t3.mobile

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.speech.tts.TextToSpeech
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import dev.t3.mobile.net.*
import java.util.Locale
import kotlinx.coroutines.launch

internal class Preferences(context: Context) {
    private val store = context.getSharedPreferences("preferences", Context.MODE_PRIVATE)
    var theme by mutableIntStateOf(store.getInt("theme", 0))
    var dynamic by mutableStateOf(store.getBoolean("dynamic", false))
    var scale by mutableIntStateOf(store.getInt("scale", 100))
    var alerts by mutableStateOf(store.getBoolean("alerts", true))
    var androidVoice by mutableStateOf(store.getBoolean("androidVoice", false))

    fun save() {
        store
            .edit()
            .putInt("theme", theme)
            .putBoolean("dynamic", dynamic)
            .putInt("scale", scale)
            .putBoolean("alerts", alerts)
            .putBoolean("androidVoice", androidVoice)
            .apply()
    }
}

internal val LocalPrefs = staticCompositionLocalOf<Preferences> { error("Missing preferences") }

@Composable
internal fun MainActivity.PersonalizedApp(client: T3Client) {
    val prefs = remember { Preferences(applicationContext) }
    val density = LocalDensity.current
    val dark =
        when (prefs.theme) {
            1 -> false
            2 -> true
            else -> isSystemInDarkTheme()
        }
    SideEffect {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    CompositionLocalProvider(
        LocalPrefs provides prefs,
        LocalDensity provides Density(density.density, density.fontScale * prefs.scale / 100f),
    ) {
        CadenzaTheme(dark, prefs.dynamic) { App(client) }
    }
}

@Composable
internal fun Settings(close: () -> Unit) {
    BackHandler { close() }
    val prefs = LocalPrefs.current
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(Icons.AutoMirrored.Rounded.ArrowBack, tr("Indietro", "Back"), close)
            Text(tr("Impostazioni", "Settings"), style = type.headlineMedium)
        }
        Section(Icons.Rounded.Palette, tr("Aspetto", "Appearance")) {
            Choices(
                listOf(0, 1, 2),
                prefs.theme,
                { listOf(tr("Sistema", "System"), tr("Chiaro", "Light"), tr("Scuro", "Dark"))[it] },
            ) {
                prefs.theme = it
                prefs.save()
            }
            if (Build.VERSION.SDK_INT >= 31)
                ToggleRow(tr("Colori dello sfondo", "Wallpaper colors"), prefs.dynamic) {
                    prefs.dynamic = it
                    prefs.save()
                }
            Text(tr("Dimensione testo", "Text size"), style = type.labelLarge)
            Choices(listOf(90, 100, 115, 130), prefs.scale, { "$it%" }) {
                prefs.scale = it
                prefs.save()
            }
        }
        Section(Icons.Rounded.GraphicEq, tr("Dettatura", "Dictation")) {
            Choices(listOf(false, true), prefs.androidVoice, { if (it) "Android" else "TinyASR" }) {
                prefs.androidVoice = it
                prefs.save()
            }
            Text(
                if (prefs.androidVoice)
                    tr(
                        "Il servizio vocale di Android può inviare l’audio al proprio provider.",
                        "Android speech services may send audio to their provider.",
                    )
                else
                    tr(
                        "Telegram TinyASR funziona offline in italiano e inglese.",
                        "Telegram TinyASR works offline in Italian and English.",
                    ),
                style = type.bodyMedium,
            )
        }
        Section(Icons.Rounded.Notifications, tr("Chat", "Chats")) {
            ToggleRow(
                tr("Avvisi in app per le altre chat", "In-app alerts for other chats"),
                prefs.alerts,
            ) {
                prefs.alerts = it
                prefs.save()
            }
        }
        if (Build.VERSION.SDK_INT >= 33)
            OutlinedButton({
                context.startActivity(
                    Intent(
                        android.provider.Settings.ACTION_APP_LOCALE_SETTINGS,
                        Uri.parse("package:" + context.packageName),
                    )
                )
            }) {
                Text(tr("Lingua dell’app", "App language"))
            }
        Text(
            "Cadenza 0.5.0 · " +
                tr("Client non ufficiale per T3 Code", "Unofficial client for T3 Code"),
            style = type.bodySmall,
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
internal fun MessageActions(text: String) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var engine by remember { mutableStateOf<TextToSpeech?>(null) }
    var reading by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            engine?.shutdown()
            engine = null
        }
    }
    Row {
        Glyph(Icons.Rounded.ContentCopy, tr("Copia", "Copy")) {
            scope.launch {
                clipboard.setClipEntry(
                    ClipEntry(android.content.ClipData.newPlainText("Cadenza", text))
                )
            }
        }
        Glyph(
            if (reading) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.VolumeUp,
            tr("Lettura vocale", "Read aloud"),
        ) {
            if (reading) {
                engine?.stop()
                engine?.shutdown()
                engine = null
                reading = false
            } else {
                reading = true
                engine =
                    TextToSpeech(context.applicationContext) { status ->
                        scope.launch {
                            val tts = engine ?: return@launch
                            if (
                                status != TextToSpeech.SUCCESS ||
                                    tts.setLanguage(Locale.getDefault()) < 0
                            ) {
                                reading = false
                                tts.shutdown()
                                android.widget.Toast.makeText(
                                        context,
                                        tr("Voce non disponibile", "Voice unavailable"),
                                        android.widget.Toast.LENGTH_SHORT,
                                    )
                                    .show()
                                return@launch
                            }
                            val chunks = text.chunked(3000)
                            tts.setOnUtteranceProgressListener(
                                object : android.speech.tts.UtteranceProgressListener() {
                                    override fun onStart(id: String?) {}

                                    override fun onDone(id: String?) {
                                        if (id == chunks.lastIndex.toString())
                                            scope.launch {
                                                if (engine === tts) {
                                                    reading = false
                                                    tts.shutdown()
                                                    engine = null
                                                }
                                            }
                                    }

                                    @Deprecated("Android callback")
                                    override fun onError(id: String?) {
                                        scope.launch {
                                            if (engine === tts) {
                                                reading = false
                                                tts.shutdown()
                                                engine = null
                                            }
                                        }
                                    }
                                }
                            )
                            chunks.forEachIndexed { i, chunk ->
                                tts.speak(chunk, TextToSpeech.QUEUE_ADD, null, i.toString())
                            }
                        }
                    }
            }
        }
        Glyph(Icons.Rounded.Share, tr("Condividi", "Share")) {
            context.startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, text.take(100000)),
                    null,
                )
            )
        }
    }
}
