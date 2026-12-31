package com.spenyo.app

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// The colours of the FinPilot website.
val Green = Color(0xFF087C65)
val DeepGreen = Color(0xFF0D3D32)
val PaleGreen = Color(0xFFE7F3EE)
val Ink = Color(0xFF202B27)
val Muted = Color(0xFF5F6E66)
val Line = Color(0xFFE4EAE6)
val Red = Color(0xFFA84534)

@Composable
fun SpenyoTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = lightColorScheme(
        primary = Green, onPrimary = Color.White, primaryContainer = PaleGreen, onPrimaryContainer = Color(0xFF08634F),
        secondaryContainer = PaleGreen, onSecondaryContainer = Color(0xFF08634F),
        background = Color(0xFFF5F7F6), onBackground = Ink, surface = Color(0xFFF5F7F6), onSurface = Ink,
        onSurfaceVariant = Muted, surfaceContainer = Color.White, surfaceContainerLow = Color.White, surfaceContainerHigh = Color.White,
        outlineVariant = Line, error = Red,
    ),
    content = content,
)

@Composable
fun Symbol(@DrawableRes id: Int, description: String? = null, size: Dp = 20.dp, tint: Color = LocalContentColor.current) =
    Icon(painterResource(id), description, Modifier.size(size), tint)

@Composable
fun Logo() = Row(verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(Green), contentAlignment = Alignment.Center) {
        // The mark fills only the middle of its picture, as launcher icons need.
        Icon(painterResource(R.drawable.ic_mark), null, Modifier.requiredSize(56.dp), Color.Unspecified)
    }
    Spacer(Modifier.width(9.dp))
    Text(
        buildAnnotatedString { append("spenyo"); withStyle(SpanStyle(Green)) { append(".") } },
        fontSize = 24.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1.2).sp, color = Color(0xFF22332B),
    )
}

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Surface(modifier.fillMaxWidth(), color = Color.White, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, Line)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
    }

@Composable
fun Heading(text: String, detail: String? = null) = Column {
    Text(text, fontSize = 17.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.3).sp)
    if (detail != null) Text(detail, color = Muted, style = MaterialTheme.typography.bodySmall)
}

@Composable
fun PageTitle(over: String, title: String, detail: String) = Column(Modifier.padding(vertical = 4.dp)) {
    Text(over.uppercase(), color = Green, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
    Text(title, fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.8).sp)
    Text(detail, color = Muted, style = MaterialTheme.typography.bodyMedium)
}

@Composable
fun IconTile(@DrawableRes icon: Int, background: Color = Color(0xFFEDF2EF), tint: Color = Color(0xFF547264), size: Dp = 32.dp) =
    Box(Modifier.size(size).clip(RoundedCornerShape(9.dp)).background(background), contentAlignment = Alignment.Center) {
        Symbol(icon, size = size * .56f, tint = tint)
    }

@Composable
fun Metric(label: String, value: String, detail: String, @DrawableRes icon: Int, modifier: Modifier, good: Boolean = false, bad: Boolean = false) =
    Panel(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), color = Muted, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            IconTile(icon, if (good) Color(0xFFE4F4EC) else if (bad) Color(0xFFFBECE8) else Color(0xFFEDF2EF), if (good) Color(0xFF087953) else if (bad) Red else Color(0xFF547264))
        }
        Text(value, fontSize = if (value.length > 11) 18.sp else 22.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.6).sp, color = if (good) Color(0xFF087953) else if (bad) Red else Ink)
        Text(detail, color = Muted, fontSize = 11.sp, lineHeight = 15.sp)
    }

@Composable
fun Pill(text: String, background: Color = Color(0xFFF1F5F2), color: Color = Color(0xFF55665B)) =
    Text(
        text, Modifier.clip(RoundedCornerShape(6.dp)).background(background).padding(horizontal = 8.dp, vertical = 3.dp),
        color = color, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )

@Composable
fun Avatar(name: String, size: Dp = 36.dp) =
    Box(Modifier.size(size).clip(CircleShape).background(Color(0xFFDFF0E9)), contentAlignment = Alignment.Center) {
        Text(name.trim().take(1).uppercase().ifEmpty { "S" }, color = Color(0xFF09644F), fontWeight = FontWeight.Bold)
    }

@Composable
fun PaymentText(row: Payment) = Row(verticalAlignment = Alignment.CenterVertically) {
    IconTile(
        if (row.credit) R.drawable.ic_arrow_in else R.drawable.ic_arrow_out, if (row.credit) Color(0xFFE6F4EB) else Color(0xFFEEF1EF),
        if (row.credit) Color(0xFF18805B) else Color(0xFF62776C), 38.dp,
    )
    Spacer(Modifier.width(12.dp))
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(row.merchant, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(dateLabel(row.at, time = !row.dateOnly), color = Muted, style = MaterialTheme.typography.bodySmall)
        Pill(human(row.category))
    }
    Spacer(Modifier.width(8.dp))
    Text((if (row.credit) "+" else "−") + money(row.amount), fontWeight = FontWeight.Bold, color = if (row.credit) Color(0xFF087953) else Ink)
}

@Composable
fun Empty(@DrawableRes icon: Int, title: String, text: String) =
    Column(Modifier.fillMaxWidth().padding(vertical = 26.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        IconTile(icon, PaleGreen, Green, 52.dp)
        Spacer(Modifier.height(12.dp))
        Text(title, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Text(text, color = Muted, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
    }

@Composable
fun Loading() = Box(Modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp) }

@Composable
fun Notice(title: String, detail: String?, action: String, @DrawableRes icon: Int, run: () -> Unit) =
    Surface(color = Color(0xFFF0F8F4), shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, Color(0xFFD4EADC))) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTile(icon, Color(0xFFDEEFE6), Green, 36.dp)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold)
                if (detail != null) Text(detail, color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            TextButton(run) { Text(action, fontWeight = FontWeight.Bold) }
        }
    }
