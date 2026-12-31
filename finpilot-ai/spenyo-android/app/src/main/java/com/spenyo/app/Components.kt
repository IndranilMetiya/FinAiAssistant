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

@Composable
fun Symbol(@DrawableRes id: Int, description: String? = null, size: Dp = 20.dp, tint: Color = LocalContentColor.current) =
    Icon(painterResource(id), description, Modifier.size(size), tint)

@Composable
fun Logo(text: Color = Ink, dot: Color = Green) = Row(verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(BrandGreen), contentAlignment = Alignment.Center) {
        // The mark fills only the middle of its picture, as launcher icons need.
        Icon(painterResource(R.drawable.ic_mark), null, Modifier.requiredSize(56.dp), Color.Unspecified)
    }
    Spacer(Modifier.width(9.dp))
    Text(
        buildAnnotatedString { append("spenyo"); withStyle(SpanStyle(dot)) { append(".") } },
        fontSize = 24.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1.2).sp, color = text,
    )
}

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Surface(modifier.fillMaxWidth(), color = Card, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, Line)) {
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
fun IconTile(@DrawableRes icon: Int, background: Color = Tile, tint: Color = OnTile, size: Dp = 32.dp) =
    Box(Modifier.size(size).clip(RoundedCornerShape(9.dp)).background(background), contentAlignment = Alignment.Center) {
        Symbol(icon, size = size * .56f, tint = tint)
    }

@Composable
fun Metric(label: String, value: String, detail: String, @DrawableRes icon: Int, modifier: Modifier, good: Boolean = false, bad: Boolean = false) =
    Panel(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), color = Muted, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            IconTile(icon, if (good) GoodTile else if (bad) RedTile else Tile, if (good) Good else if (bad) Red else OnTile)
        }
        Text(value, fontSize = if (value.length > 11) 18.sp else 22.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.6).sp, color = if (good) Good else if (bad) Red else Ink)
        Text(detail, color = Muted, fontSize = 11.sp, lineHeight = 15.sp)
    }

@Composable
fun Pill(text: String, background: Color = shade(0xFFF1F5F2, 0xFF26312D), color: Color = shade(0xFF55665B, 0xFFB4C3BB)) =
    Text(
        text, Modifier.clip(RoundedCornerShape(6.dp)).background(background).padding(horizontal = 8.dp, vertical = 3.dp),
        color = color, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )

@Composable
fun Avatar(name: String, size: Dp = 36.dp) =
    Box(Modifier.size(size).clip(CircleShape).background(shade(0xFFDFF0E9, 0xFF1D3A31)), contentAlignment = Alignment.Center) {
        Text(name.trim().take(1).uppercase().ifEmpty { "S" }, color = OnPaleGreen, fontWeight = FontWeight.Bold)
    }

@Composable
fun PaymentText(row: Payment) = Row(verticalAlignment = Alignment.CenterVertically) {
    IconTile(
        if (row.credit) R.drawable.ic_arrow_in else R.drawable.ic_arrow_out, if (row.credit) GoodTile else Tile,
        if (row.credit) Good else OnTile, 38.dp,
    )
    Spacer(Modifier.width(12.dp))
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(row.merchant, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(dateLabel(row.at, time = !row.dateOnly), color = Muted, style = MaterialTheme.typography.bodySmall)
        Pill(human(row.category))
    }
    Spacer(Modifier.width(8.dp))
    Text((if (row.credit) "+" else "−") + money(row.amount), fontWeight = FontWeight.Bold, color = if (row.credit) Good else Ink)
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
    Surface(color = shade(0xFFF0F8F4, 0xFF1A2C26), shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, shade(0xFFD4EADC, 0xFF2B4A3F))) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTile(icon, shade(0xFFDEEFE6, 0xFF234237), Green, 36.dp)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold)
                if (detail != null) Text(detail, color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            TextButton(run) { Text(action, fontWeight = FontWeight.Bold) }
        }
    }
