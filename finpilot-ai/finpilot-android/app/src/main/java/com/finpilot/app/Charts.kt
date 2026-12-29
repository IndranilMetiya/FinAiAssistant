package com.finpilot.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.math.BigDecimal
import kotlin.math.atan2
import kotlin.math.hypot

enum class View(val label: String) { ALL("Everything"), DEBITS("Debits"), CREDITS("Credits"), INVESTMENTS("Investments") }

fun View.shows(part: View) = this == View.ALL || this == part

private class Series(val name: String, val color: Color, val part: View, val value: (MonthTotal) -> BigDecimal)

private val SERIES = listOf(
    Series("Credits", Color(0xFF86C9B8), View.CREDITS) { it.credits },
    Series("Expenses", Green, View.DEBITS) { it.expenses },
    Series("Investments", Color(0xFFE1A64A), View.INVESTMENTS) { it.investments },
)

// Same order as the website. Everything after the seventh category shares one neutral slice.
private val SLICES = listOf(0xFF007B64, 0xFF67BFA8, 0xFFE1A64A, 0xFF627EE7, 0xFFA68BB5, 0xFF6C8192, 0xFFB4C5BB).map { Color(it) }
private val REST = Color(0xFFDDE3DF)

private fun share(part: BigDecimal, whole: BigDecimal): Float =
    if (whole.signum() <= 0) 0f else (part.toFloat() / whole.toFloat()).coerceIn(0f, 1f)

/** Tapping a month in the bar chart shows that month in the pie chart. [period] null means all time. */
@Composable
fun Charts(model: AppModel, trend: List<MonthTotal>, categories: List<CategoryTotal>, period: String?, view: View) {
    var selected by rememberSaveable(period) { mutableStateOf(period) }
    // Totals change after a refresh, so another month's categories are read again.
    val other by produceState<Result<List<CategoryTotal>?>?>(null, selected, categories) {
        value = null
        val month = selected
        if (month != null && month != period) value = Result.success(model.categories(month))
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Panel {
            Heading("Monthly activity", if (view.shows(View.DEBITS)) "Tap a month to see its spending below" else "Tap a month to see its amounts")
            Bars(trend, view, selected) { selected = it }
        }
        if (view.shows(View.DEBITS)) Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Heading("Spending breakdown", selected?.let { monthLabel(it) } ?: "All time") }
                if (selected != period) TextButton({ selected = period }) { Text(if (period == null) "All time" else "Back") }
            }
            val loaded = other
            when {
                selected == period -> Donut(categories)
                loaded == null -> Loading()
                else -> loaded.getOrNull()?.let { Donut(it) } ?: Text("Could not load this month. Tap it again to retry.", color = Red)
            }
        }
    }
}

@Composable
private fun Bars(trend: List<MonthTotal>, view: View, selected: String?, pick: (String) -> Unit) {
    val series = SERIES.filter { view.shows(it.part) }
    val highest = trend.maxOfOrNull { row -> series.maxOf { it.value(row) } } ?: BigDecimal.ZERO
    if (highest.signum() <= 0) {
        Empty(R.drawable.ic_chart, "Nothing to show yet", "Reviewed transactions will appear here.")
        return
    }
    val top = chartTop(highest)
    val years = trend.map { it.month.take(4) }.distinct().size > 1
    val scroll = rememberScrollState()
    LaunchedEffect(trend.size, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    Row(Modifier.padding(top = 10.dp)) {
        Column(Modifier.height(PLOT).width(44.dp), verticalArrangement = Arrangement.SpaceBetween) {
            listOf(top, top.divide(BigDecimal(2)), BigDecimal.ZERO).forEach { Text(shortMoney(it), color = Muted, fontSize = 10.sp, lineHeight = 12.sp) }
        }
        BoxWithConstraints(Modifier.weight(1f)) {
            val width = maxOf(maxWidth / trend.size, 48.dp)
            Row(
                Modifier.drawBehind {
                    listOf(6.dp.toPx(), PLOT.toPx() / 2, PLOT.toPx() - 6.dp.toPx()).forEach {
                        drawLine(Line, Offset(0f, it), Offset(size.width, it), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
                    }
                }.horizontalScroll(scroll),
            ) {
                trend.forEach { row ->
                    val chosen = selected == row.month
                    val spoken = monthLabel(row.month) + ": " + series.joinToString { "${it.name} ${money(it.value(row))}" }
                    Column(
                        Modifier.width(width).clip(RoundedCornerShape(8.dp)).clickable { pick(row.month) }
                            .semantics(mergeDescendants = true) { contentDescription = spoken },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Row(
                            Modifier.height(PLOT).padding(vertical = 6.dp).alpha(if (selected == null || chosen) 1f else .4f),
                            verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            series.forEach { item ->
                                val amount = item.value(row)
                                Box(
                                    Modifier.width(if (series.size == 1) 22.dp else 10.dp).fillMaxHeight(if (amount.signum() > 0) share(amount, top).coerceAtLeast(.015f) else 0f)
                                        .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)).background(item.color),
                                )
                            }
                        }
                        Text(
                            shortMonth(row.month) + if (years) " " + row.month.substring(2, 4) else "", maxLines = 1, fontSize = 11.sp,
                            color = if (chosen) Green else Muted, fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal,
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                }
            }
        }
    }
    // The legend also shows the exact amounts of the chosen month.
    val shown = trend.firstOrNull { it.month == selected }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        series.forEach { item ->
            Row(Modifier.weight(1f)) {
                Box(Modifier.padding(top = 5.dp).size(8.dp).clip(CircleShape).background(item.color))
                Spacer(Modifier.width(6.dp))
                Column {
                    Text(item.name, fontSize = 12.sp, color = Muted)
                    if (shown != null) Text(money(item.value(shown)), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

private val PLOT = 170.dp

private class Slice(val name: String, val amount: BigDecimal, val color: Color)

@Composable
private fun Donut(categories: List<CategoryTotal>) {
    val rows = remember(categories) { categories.filter { it.amount.signum() > 0 } }
    if (rows.isEmpty()) {
        Empty(R.drawable.ic_wallet, "No expenses in this period", "Only approved transactions are counted. Check whether some are still waiting for review.")
        return
    }
    val total = rows.sumOf { it.amount }
    val slices = remember(rows) {
        val named = if (rows.size <= SLICES.size) rows else rows.take(SLICES.size - 1)
        val rest = rows.drop(named.size)
        named.mapIndexed { index, row -> Slice(human(row.category), row.amount, SLICES[index]) } +
            if (rest.isEmpty()) emptyList() else listOf(Slice("${rest.size} smaller ones", rest.sumOf { it.amount }, REST))
    }
    var chosen by remember(rows) { mutableStateOf<Int?>(null) }
    fun toggle(index: Int) { chosen = if (chosen == index) null else index }
    fun percent(amount: BigDecimal) = (share(amount, total) * 100).let { if (it > 0 && it < 1) "<1%" else "%.0f%%".format(java.util.Locale.ENGLISH, it) }

    Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
        Canvas(
            Modifier.size(210.dp).semantics { contentDescription = "Spending by category. The list below has every amount." }.pointerInput(slices) {
                detectTapGestures { tap ->
                    val x = tap.x - size.width / 2f
                    val y = tap.y - size.height / 2f
                    if (hypot(x, y) < size.width * .28f) { chosen = null; return@detectTapGestures }
                    val angle = (Math.toDegrees(atan2(y, x).toDouble()).toFloat() + 450f) % 360f
                    var end = 0f
                    val hit = slices.indexOfFirst { end += share(it.amount, total) * 360f; angle <= end }
                    if (hit >= 0) toggle(hit)
                }
            },
        ) {
            val thick = 30.dp.toPx()
            val large = 5.dp.toPx()
            val gap = if (slices.size > 1) 2f else 0f
            var start = -90f
            slices.forEachIndexed { index, slice ->
                val sweep = share(slice.amount, total) * 360f
                val stroke = if (chosen == index) thick + large else thick
                val inset = thick / 2 + large
                drawArc(
                    slice.color, start + gap / 2, (sweep - gap).coerceAtLeast(.6f), false, Offset(inset, inset),
                    Size(size.width - inset * 2, size.height - inset * 2), alpha = if (chosen == null || chosen == index) 1f else .35f, style = Stroke(stroke),
                )
                start += sweep
            }
        }
        val focus = chosen?.let { slices[it] }
        Column(Modifier.width(120.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(focus?.name ?: "Total spend", color = Muted, fontSize = 12.sp, lineHeight = 15.sp, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(shortMoney(focus?.amount ?: total), fontSize = 24.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.7).sp)
            if (focus != null) Text(percent(focus.amount), color = Muted, fontSize = 12.sp)
        }
    }
    rows.forEachIndexed { index, row ->
        val slice = minOf(index, slices.lastIndex)
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (chosen == slice) PaleGreen else Color.Transparent)
                .clickable { toggle(slice) }.padding(horizontal = 6.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(slices[slice].color))
            Spacer(Modifier.width(10.dp))
            Text(human(row.category), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(money(row.amount), fontWeight = FontWeight.SemiBold)
            Text(percent(row.amount), Modifier.width(44.dp), color = Muted, textAlign = TextAlign.End, fontSize = 12.sp)
        }
    }
}
