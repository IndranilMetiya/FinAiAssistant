package com.spenyo.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Coin = Color(0xFFFFC45C)
private val Soft = Color(0xFFCFE2DA)

/** A made-up payment of the welcome page. */
private class Sample(val text: String, val label: String, val amount: Long, val color: Color, val left: Boolean, val y: Float)

private val SAMPLES = listOf(
    Sample("Rs.1880 debited\nGREEN GROCERS", "Groceries", 1880_00, Color(0xFF3FC79E), true, -92f),
    Sample("INR 840 spent\nCORNER CAFE", "Food", 840_00, Coin, false, -8f),
    Sample("Rs.450 paid\nCITY METRO", "Transport", 450_00, Color(0xFF7DB9E8), true, 78f),
)
private const val LENGTH = 4200
private const val EACH = 1000

/** How far a part of the animation is, from 0 to 1. */
private fun part(time: Float, from: Int, length: Int) = FastOutSlowInEasing.transform(((time - from) / length).coerceIn(0f, 1f))

/** The first page a user sees: bank messages turn into a picture of the month. */
@Composable
fun Intro(start: () -> Unit) {
    BarIcons(onDark = true)
    var seen by rememberSaveable { mutableStateOf(false) }
    val clock = remember { Animatable(if (seen) LENGTH.toFloat() else 0f) }
    // Jumps to the end when the user has turned animations off on the phone.
    LaunchedEffect(Unit) { clock.animateTo(LENGTH.toFloat(), tween(((LENGTH - clock.value).toInt()), 250, LinearEasing)); seen = true }
    Column(Modifier.fillMaxSize().background(DeepGreen).safeDrawingPadding().padding(horizontal = 24.dp)) {
        Box(Modifier.padding(top = 16.dp)) { Logo(Color.White, Coin) }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), Arrangement.Center, Alignment.CenterHorizontally) {
            Scene { clock.value }
            Spacer(Modifier.height(20.dp))
            Text("Spend smart.\nSave more.", color = Color.White, fontSize = 38.sp, lineHeight = 41.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-1.4).sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            Text("Your bank SMS and statements become a clear picture of your money.", color = Soft, fontSize = 17.sp, lineHeight = 24.sp, textAlign = TextAlign.Center)
        }
        Button(
            start, Modifier.fillMaxWidth().padding(vertical = 16.dp).height(54.dp), shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(Coin, DeepGreen),
        ) { Text("Get started", fontSize = 17.sp, fontWeight = FontWeight.Bold) }
    }
}

@Composable
private fun Scene(time: () -> Float) = Column(Modifier.fillMaxWidth().clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
    val total = SAMPLES.sumOf { it.amount }
    fun filled(index: Int) = part(time(), index * EACH + 850, 600)
    Box(Modifier.fillMaxWidth().height(250.dp), Alignment.Center) {
        Canvas(Modifier.size(206.dp)) {
            val width = 24.dp.toPx()
            val inner = Size(size.width - width, size.height - width)
            val corner = Offset(width / 2, width / 2)
            drawArc(Color(0xFF1B5446), 0f, 360f, false, corner, inner, style = Stroke(width))
            var from = -90f
            SAMPLES.forEachIndexed { index, sample ->
                val whole = 360f * sample.amount / total
                val sweep = (whole - 18f) * filled(index)
                if (sweep > 0.5f) drawArc(sample.color, from + 9f, sweep, false, corner, inner, style = Stroke(width, cap = StrokeCap.Round))
                from += whole
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("This month", color = Soft, fontSize = 13.sp)
            // Whole rupees, so the number does not flicker while it grows.
            Text(money(SAMPLES.indices.sumOf { (SAMPLES[it].amount * filled(it)).toLong() } / 100 * 100), color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.8).sp)
            Text("Example", color = Soft, fontSize = 12.sp)
        }
        SAMPLES.forEachIndexed { index, sample ->
            Text(
                sample.text, color = Color(0xFF202B27), fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.graphicsLayer {
                    val enter = part(time(), index * EACH, 450)
                    val leave = part(time(), index * EACH + 700, 400)
                    val side = if (sample.left) -1 else 1
                    // From outside the screen to the edge of the ring, and then into it.
                    translationX = side * ((92 + 260 * (1 - enter)) * (1 - leave)).dp.toPx()
                    translationY = (sample.y * (1 - leave)).dp.toPx()
                    scaleX = 1 - .75f * leave
                    scaleY = scaleX
                    alpha = minOf(enter * 2, 1f) * (1 - leave)
                }.background(Color.White, RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 9.dp),
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        SAMPLES.forEachIndexed { index, sample ->
            Row(Modifier.graphicsLayer { alpha = filled(index); translationY = (10 * (1 - filled(index))).dp.toPx() }, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(9.dp).background(sample.color, CircleShape))
                Spacer(Modifier.width(6.dp))
                Text(sample.label, color = Color.White, fontSize = 13.sp)
            }
        }
    }
}
