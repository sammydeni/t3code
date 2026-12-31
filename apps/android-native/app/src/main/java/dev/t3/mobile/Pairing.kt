package dev.t3.mobile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.journeyapps.barcodescanner.*
import dev.t3.mobile.net.PairingTarget

@Composable
fun Pairing(
    saved: List<dev.t3.mobile.net.T3Server>,
    resume: (String) -> Unit,
    busy: Boolean,
    error: String?,
    pair: (String, String, String?) -> Unit,
    notes: () -> Unit,
) {
    var settings by remember { mutableStateOf(false) }
    if (settings) {
        Settings { settings = false }
        return
    }
    var cloud by rememberSaveable { mutableStateOf(false) }
    if (cloud) {
        ConnectScreen(saved, resume, busy, error, pair) { cloud = false }
        return
    }
    var manual by rememberSaveable { mutableStateOf(false) }
    var url by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf<PairingTarget?>(null) }
    fun submit(address: String, code: String) {
        val target = runCatching {
            if (code.isBlank()) PairingTarget.fromPayload(address)
            else PairingTarget.fromHost(address, code)
        }
            .getOrNull()
        if (target != null && !target.baseUrl.isHttps) confirm = target
        else pair(address, code, null)
    }
    confirm?.let { target ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(tr("Connessione HTTP", "HTTP connection")) },
            text = {
                Text(
                    target.baseUrl.toString() +
                        "\n\n" +
                        tr(
                            "Il codice e i messaggi viaggeranno in chiaro. Continua solo se ti fidi della rete e del computer.",
                            "Your code and messages will be sent unencrypted. Continue only on a trusted network and computer.",
                        )
                )
            },
            confirmButton = {
                Button({
                    confirm = null
                    pair(target.baseUrl.toString(), target.credential, null)
                }) {
                    Text(tr("Collega", "Connect"))
                }
            },
            dismissButton = { TextButton({ confirm = null }) { Text(tr("Annulla", "Cancel")) } },
        )
    }
    val scan =
        rememberLauncherForActivityResult(ScanContract()) { result ->
            result.contents?.let { submit(it, "") }
        }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Mark(40.dp)
            Spacer(Modifier.width(12.dp))
            Text("Cadenza", style = type.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Glyph(Icons.Rounded.Settings, tr("Impostazioni", "Settings")) { settings = true }
        }
        Spacer(Modifier.weight(1f))
        Spacer(Modifier.height(32.dp))
        if (!manual) Hero()
        Spacer(Modifier.height(28.dp))
        Heading(tr("Collega il tuo computer", "Connect your computer"), Modifier.fillMaxWidth())
        Spacer(Modifier.height(10.dp))
        Text(
            tr(
                "Accedi a T3 Connect con Google oppure usa un link di abbinamento.",
                "Sign in to T3 Connect with Google or use a pairing link.",
            ),
            style = type.bodyLarge,
            color = colors.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(26.dp))
        if (!manual) {
            Button({ cloud = true }, Modifier.fillMaxWidth().height(62.dp), enabled = !busy) {
                Icon(Icons.Rounded.AccountCircle, null)
                Spacer(Modifier.width(10.dp))
                Text(tr("Continua con Google", "Continue with Google"), style = type.titleMedium)
            }
            Spacer(Modifier.height(10.dp))
        }
        if (manual) {
            OutlinedTextField(
                url,
                { url = it },
                label = { Text(tr("Link o indirizzo server", "Link or server address")) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
            )
            OutlinedTextField(
                token,
                { token = it },
                label = { Text(tr("Codice separato (facoltativo)", "Separate code (optional)")) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
                visualTransformation = PasswordVisualTransformation(),
            )
            Spacer(Modifier.height(14.dp))
        }
        if (!error.isNullOrBlank())
            Text(error, Modifier.padding(bottom = 12.dp), color = colors.error)
        Button(
            {
                if (manual) submit(url.trim(), token.trim())
                else
                    scan.launch(
                        ScanOptions()
                            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                            .setOrientationLocked(false)
                            .setBeepEnabled(false)
                            .setPrompt(tr("Inquadra il codice QR", "Scan the QR code"))
                    )
            },
            Modifier.fillMaxWidth().height(62.dp),
            colors =
                if (manual) ButtonDefaults.buttonColors()
                else
                    ButtonDefaults.buttonColors(
                        containerColor = colors.surfaceContainerHigh,
                        contentColor = colors.onSurface,
                    ),
            enabled = !busy && (!manual || url.isNotBlank()),
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(24.dp), color = colors.onPrimary)
            else {
                Icon(if (manual) Icons.Rounded.Link else Icons.Rounded.QrCodeScanner, null)
                Spacer(Modifier.width(10.dp))
                Text(
                    if (manual) tr("Collega", "Connect")
                    else tr("Scansiona codice QR", "Scan QR code"),
                    style = type.titleMedium,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        FilledTonalButton(
            { manual = !manual },
            Modifier.fillMaxWidth().height(56.dp),
            colors =
                ButtonDefaults.filledTonalButtonColors(
                    containerColor = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer,
                ),
        ) {
            Icon(if (manual) Icons.AutoMirrored.Rounded.ArrowBack else Icons.Rounded.Link, null)
            Spacer(Modifier.width(10.dp))
            Text(
                if (manual) tr("Indietro", "Back") else tr("Inserisci link", "Enter pairing link"),
                style = type.titleMedium,
            )
        }
        Spacer(Modifier.weight(1f))
        Spacer(Modifier.height(24.dp))
        TextButton(notes) {
            Icon(Icons.Rounded.GraphicEq, null)
            Spacer(Modifier.width(8.dp))
            Text(
                if (LocalPrefs.current.androidVoice) tr("Detta una bozza", "Dictate a draft")
                else tr("Detta una bozza offline", "Dictate a draft offline")
            )
        }
        Text(
            tr("Client non ufficiale per T3 Code", "Unofficial client for T3 Code"),
            style = type.bodySmall,
            color = colors.onSurfaceVariant,
        )
    }
}
