package dev.t3.mobile

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.t3.mobile.net.*
import kotlin.math.*
import kotlinx.coroutines.CancellationException

internal fun projectInitials(name: String): String {
    val parts = name.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    val first = parts.firstOrNull() ?: return "?"
    return when {
        first.length >= 2 && first[1].isDigit() -> first.take(2).uppercase()
        parts.size > 1 -> (first.take(1) + parts[1].take(1)).uppercase()
        first.length == 1 -> first.uppercase()
        else -> first.take(1).uppercase() + first.takeLast(1).lowercase()
    }
}

@Composable
internal fun ProjectMark(project: T3Project) {
    val palette =
        when (Math.floorMod(project.id.hashCode(), 3)) {
            0 -> colors.primaryContainer to colors.onPrimaryContainer
            1 -> colors.secondaryContainer to colors.onSecondaryContainer
            else -> colors.tertiaryContainer to colors.onTertiaryContainer
        }
    Box(
        Modifier.size(42.dp).background(palette.first, RoundedCornerShape(15.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            remember(project.title) { projectInitials(project.title) },
            style = type.titleSmall,
            fontWeight = FontWeight.Bold,
            color = palette.second,
            maxLines = 1,
        )
    }
}

@Composable
internal fun AgentMark(driver: String, name: String = driver) {
    val claude = driver.contains("claude", true)
    val codex = driver.contains("codex", true) || driver.contains("openai", true)
    val dark = colors.surface.luminance() < .5
    when {
        claude || codex ->
            Icon(
                painterResource(if (claude) R.drawable.claude else R.drawable.codex),
                name,
                Modifier.size(17.dp),
                tint =
                    if (claude) {
                        if (dark) Color(0xFFFFAB82) else Color(0xFFAB4110)
                    } else if (dark) Color(0xFF94E4CB) else Color(0xFF137361),
            )
        else ->
            Text(
                name.take(2).uppercase(),
                style = type.labelSmall,
                color = colors.primary,
                maxLines = 1,
            )
    }
}

@Composable
internal fun Beats() {
    val phase by
        rememberInfiniteTransition(label = "running")
            .animateFloat(
                0f,
                6.283185f,
                infiniteRepeatable(tween(1180, easing = LinearEasing)),
                label = "wave",
            )
    val ink = if (colors.surface.luminance() < 0.5) lime else Color(0xff486c00)
    val description = tr("In corso", "Running")
    Canvas(Modifier.size(18.dp).semantics { contentDescription = description }) {
        repeat(4) { i ->
            val h = size.height * (.27f + .17f * sin(phase + i * 1.72f))
            val x = size.width * (i + .5f) / 4
            drawLine(
                ink,
                androidx.compose.ui.geometry.Offset(x, center.y - h),
                androidx.compose.ui.geometry.Offset(x, center.y + h),
                2.5.dp.toPx(),
                StrokeCap.Round,
            )
        }
    }
}

@Composable
internal fun ProjectWave() {
    val ink = colors.primary
    Canvas(Modifier.size(106.dp, 46.dp)) {
        scaleToWave(ink)
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.scaleToWave(ink: Color) {
    val x = size.width / 128
    val y = size.height / 52
    repeat(13) { i ->
        val f = i.toFloat()
        val path =
            Path().apply {
                moveTo(2 * x, (30 + f * .48f) * y)
                cubicTo(
                    27 * x,
                    (39 - f * 2.7f) * y,
                    26 * x,
                    (-20 + f * 3.4f) * y,
                    56 * x,
                    (20 + f * 1.9f) * y,
                )
                cubicTo(
                    86 * x,
                    (60 + f * .4f) * y,
                    91 * x,
                    (53 - f * 4.3f) * y,
                    115 * x,
                    (13 + f * .55f) * y,
                )
            }
        drawPath(
            path,
            lerp(grape, ink, .2f + i * .064f),
            style = Stroke(1.25.dp.toPx(), cap = StrokeCap.Round),
        )
    }
    drawPath(
        Path().apply {
            moveTo(104 * x, 0f)
            quadraticTo(105 * x, 10 * y, 115 * x, 11 * y)
            quadraticTo(105 * x, 12 * y, 104 * x, 22 * y)
            quadraticTo(103 * x, 12 * y, 93 * x, 11 * y)
            quadraticTo(103 * x, 10 * y, 104 * x, 0f)
        },
        if (ink.luminance() > .5) lime else ink,
    )
}

@Composable
internal fun UsageScreen(client: T3ClientImpl, server: T3Server, close: () -> Unit) {
    BackHandler { close() }
    var retry by remember { mutableIntStateOf(0) }
    var usage by remember(server.id) { mutableStateOf<List<AgentUsage>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(server.id, retry) {
        loading = true
        error = null
        try {
            usage = client.agentUsage(server.id, refresh = retry > 0)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: tr("Utilizzo non disponibile", "Usage unavailable")
        } finally {
            loading = false
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(Icons.AutoMirrored.Rounded.ArrowBack, tr("Indietro", "Back"), close)
            Text(tr("Utilizzo agenti", "Agent usage"), Modifier.weight(1f), style = type.titleLarge)
            IconButton({ retry++ }, enabled = !loading) {
                Icon(Icons.Rounded.Refresh, tr("Aggiorna", "Refresh"))
            }
        }
        Text(
            server.label + " · " + tr("Tutti i progetti", "All projects"),
            Modifier.padding(vertical = 12.dp),
            color = colors.onSurfaceVariant,
        )
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = colors.error) }
        if (!loading && error == null && usage.isNullOrEmpty())
            Text(
                tr(
                    "Il computer non ha comunicato quote di utilizzo.",
                    "No limits reported by this computer.",
                )
            )
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 12.dp),
        ) {
            items(usage.orEmpty()) { account ->
                Surface(shape = RoundedCornerShape(26.dp), color = colors.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().padding(18.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            AgentMark(account.driver ?: account.name)
                            Text(
                                account.name,
                                style = type.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        val info = listOfNotNull(account.email, account.plan).joinToString(" · ")
                        if (info.isNotBlank())
                            Text(info, style = type.bodySmall, color = colors.onSurfaceVariant)
                        account.windows.forEach { window ->
                            Spacer(Modifier.height(16.dp))
                            Row {
                                Text(window.label, Modifier.weight(1f))
                                Text("${window.usedPercent.roundToInt()}%")
                            }
                            LinearProgressIndicator(
                                progress = {
                                    (window.usedPercent / 100).toFloat().coerceIn(0f, 1f)
                                },
                                modifier =
                                    Modifier.fillMaxWidth().padding(vertical = 7.dp).height(9.dp),
                            )
                            window.resetsAt?.let {
                                val reset = DateUtils.getRelativeTimeSpanString(it)
                                Text(
                                    tr("Ripristino", "Reset") + " · " + reset,
                                    style = type.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                        account.checkedAt?.let {
                            Text(
                                tr("Aggiornato", "Checked") +
                                    " · " +
                                    DateUtils.getRelativeTimeSpanString(it),
                                Modifier.padding(top = 14.dp),
                                style = type.labelSmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AppTabs(current: Int, select: (Int) -> Unit) {
    if (WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0) return
    val labels =
        listOf(tr("Progetti", "Projects"), "Chat", tr("Sessione", "Session"), tr("Voce", "Voice"))
    val icons =
        listOf(
            Icons.Rounded.Folder,
            Icons.Rounded.ChatBubbleOutline,
            Icons.Rounded.Tune,
            Icons.Rounded.GraphicEq,
        )
    NavigationBar(windowInsets = WindowInsets(0, 0, 0, 0)) {
        icons.forEachIndexed { i, icon ->
            NavigationBarItem(
                selected = current == i,
                onClick = { select(i) },
                icon = { Icon(icon, null) },
                label = { Text(labels[i], maxLines = 1, style = type.labelSmall) },
                colors =
                    NavigationBarItemDefaults.colors(
                        indicatorColor = colors.primaryContainer,
                        selectedIconColor = colors.onPrimaryContainer,
                    ),
            )
        }
    }
}
