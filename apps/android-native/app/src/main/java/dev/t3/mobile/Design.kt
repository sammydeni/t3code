@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.t3.mobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.util.Locale

fun tr(it: String, en: String) = if (Locale.getDefault().language == "it") it else en

val colors
    @Composable get() = MaterialTheme.colorScheme
val type
    @Composable get() = MaterialTheme.typography
val grape = Color(0xff5635CD)
val lime = Color(0xffD3FA83)
val pill = RoundedCornerShape(50)

@Composable
fun CadenzaTheme(dark: Boolean, dynamic: Boolean, content: @Composable () -> Unit) {
    val scheme =
        if (dynamic && android.os.Build.VERSION.SDK_INT >= 31) {
            val context = androidx.compose.ui.platform.LocalContext.current
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else if (dark)
            darkColorScheme(
                primary = Color(0xffc7baff),
                onPrimary = Color(0xff27047b),
                primaryContainer = Color(0xff42269e),
                onPrimaryContainer = Color(0xffeee8ff),
                secondaryContainer = Color(0xff3f5024),
                onSecondaryContainer = lime,
                surface = Color(0xff15131c),
                surfaceContainer = Color(0xff211f2a),
                surfaceContainerHigh = Color(0xff302d3a),
                surfaceContainerLowest = Color(0xff0f0d15),
            )
        else
            lightColorScheme(
                primary = grape,
                onPrimary = Color.White,
                primaryContainer = Color(0xffe6dfff),
                onPrimaryContainer = Color(0xff351992),
                secondaryContainer = lime,
                onSecondaryContainer = Color(0xff223300),
                surface = Color(0xfff7f5fc),
                onSurface = Color(0xff1d192b),
                surfaceContainer = Color(0xffedeaf6),
                surfaceContainerHigh = Color(0xffe8e4f2),
                surfaceContainerLowest = Color.White,
            )
    MaterialExpressiveTheme(colorScheme = scheme) {
        Surface(Modifier.fillMaxSize(), color = colors.surface, content = content)
    }
}

@Composable
fun Glyph(icon: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick) { Icon(icon, label) }
}

@Composable
fun Mark(size: Dp) {
    Box(
        Modifier.size(size).background(grape, RoundedCornerShape(32)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            androidx.compose.ui.res.painterResource(R.drawable.cadenza),
            null,
            Modifier.fillMaxSize(.75f),
            tint = Color.Unspecified,
        )
    }
}

@Composable
fun Hero() {
    Box(
        Modifier.fillMaxWidth()
            .height(170.dp)
            .clip(RoundedCornerShape(36.dp))
            .background(colors.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.matchParentSize()) {
            val ink = Color(0xff977cef).copy(alpha = .35f)
            for (i in -3..3) {
                val y = size.height / 2 + i * 18.dp.toPx()
                drawPath(
                    Path().apply {
                        moveTo(0f, y)
                        cubicTo(
                            size.width * .32f,
                            y - 180f,
                            size.width * .7f,
                            y + 180f,
                            size.width,
                            y,
                        )
                    },
                    ink,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()),
                )
            }
        }
        Box(Modifier.offset((-65).dp, 21.dp).rotate(-15f)) { Mark(83.dp) }
        Box(
            Modifier.offset(49.dp, (-6).dp).rotate(12f).size(78.dp).background(lime, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(12, 26, 41, 20, 30, 12).forEach {
                    Spacer(Modifier.size(5.dp, it.dp).background(Color(0xff243609), pill))
                }
            }
        }
        Icon(
            Icons.Rounded.AutoAwesome,
            null,
            Modifier.offset(92.dp, 49.dp).size(28.dp),
            tint = colors.onPrimaryContainer,
        )
        Icon(
            Icons.Rounded.Add,
            null,
            Modifier.offset((-107).dp, (-53).dp),
            tint = colors.onPrimaryContainer,
        )
    }
}

@Composable
fun Heading(title: String, modifier: Modifier = Modifier) {
    Text(
        title,
        modifier,
        style = type.displaySmall,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-1.2).sp,
    )
}
