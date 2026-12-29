package com.finpilot.app

import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

val IST: ZoneId = ZoneId.of("Asia/Kolkata")

// The same lists as the website.
val CATEGORIES = listOf(
    "FOOD_AND_DINING", "GROCERIES", "SHOPPING", "FUEL", "TRANSPORT", "TRAVEL", "ENTERTAINMENT", "UTILITIES", "HEALTHCARE",
    "ELECTRONICS", "EDUCATION", "PERSONAL_CARE", "OTHER", "INVESTMENT_PURCHASE", "INVESTMENT_REDEMPTION", "CARD_BILL_PAYMENT",
    "TRANSFER", "SELF_TRANSFER", "UNCATEGORIZED",
)
val METHODS = listOf("UPI", "CREDIT_CARD", "DEBIT_CARD", "BANK_TRANSFER", "WALLET", "CASH", "OTHER", "CARD", "NET_BANKING", "UNKNOWN")

/** 1234567.5 becomes ₹12,34,567.50. */
fun money(value: BigDecimal): String {
    val plain = value.abs().setScale(2, java.math.RoundingMode.HALF_UP).toPlainString()
    val whole = plain.substringBefore('.')
    val paise = plain.substringAfter('.')
    val grouped = if (whole.length <= 3) whole
    else whole.dropLast(3).reversed().chunked(2).joinToString(",").reversed() + "," + whole.takeLast(3)
    return (if (value.signum() < 0) "−₹" else "₹") + grouped + if (paise == "00") "" else ".$paise"
}

/** 1250000 becomes ₹12.5L, as on the website. */
fun shortMoney(value: BigDecimal): String {
    val size = value.abs()
    val (unit, name) = when {
        size >= BigDecimal(10_000_000) -> BigDecimal(10_000_000) to "Cr"
        size >= BigDecimal(100_000) -> BigDecimal(100_000) to "L"
        size >= BigDecimal(1000) -> BigDecimal(1000) to "k"
        else -> BigDecimal.ONE to ""
    }
    val text = size.divide(unit, 1, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    return (if (value.signum() < 0) "−₹" else "₹") + text + name
}

/** The first round number at or above the value, for the top of a chart. */
fun chartTop(value: BigDecimal): BigDecimal {
    if (value.signum() <= 0) return BigDecimal.ONE
    val power = BigDecimal.ONE.scaleByPowerOfTen(value.precision() - value.scale() - 1)
    return listOf("1", "2", "4", "6", "8", "10").map { power * BigDecimal(it) }.first { it >= value }
}

fun human(value: String): String = if (value == "UPI") value else
    value.replace('_', ' ').lowercase().split(' ').joinToString(" ") { word -> word.replaceFirstChar { it.uppercase() } }

/** "GMAIL,SMS" becomes "Gmail + SMS". */
fun sourceNames(value: String?): String = value.orEmpty().split(',').filter { it.isNotBlank() }
    .joinToString(" + ") { if (it == "SMS") it else if (it == "PDF") "Statement" else human(it) }

private fun format(pattern: String) = DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH)

fun dateLabel(value: String?, time: Boolean = false): String {
    val date = runCatching { OffsetDateTime.parse(value).atZoneSameInstant(IST) }.getOrNull() ?: return "Unknown date"
    return date.format(format(if (time) "d MMM yyyy, h:mm a" else "d MMM yyyy"))
}

fun monthLabel(month: YearMonth): String = month.format(format("MMMM yyyy"))
fun monthLabel(month: String): String = monthLabel(YearMonth.parse(month))
fun shortMonth(month: String): String = YearMonth.parse(month).format(format("MMM"))

fun istDay(value: String): LocalDate = OffsetDateTime.parse(value).atZoneSameInstant(IST).toLocalDate()

/** Moves a payment to another day and keeps its time. */
fun onDay(value: String, day: LocalDate): String =
    if (istDay(value) == day) value
    else day.atTime(OffsetDateTime.parse(value).atZoneSameInstant(IST).toLocalTime())
        .atOffset(ZoneOffset.ofHoursMinutes(5, 30)).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

/** Returns null unless it is a positive amount the server accepts. */
fun parseAmount(text: String): BigDecimal? =
    text.trim().takeIf { Regex("\\d{1,13}(\\.\\d{1,2})?").matches(it) }?.toBigDecimal()?.takeIf { it.signum() > 0 }

fun syncMessage(status: String, review: Int, approved: Int, statement: Int): String = when (status) {
    "NOT_ENABLED" -> "Gmail is not connected. Connect it in Settings."
    "RECONNECT_REQUIRED" -> "Google needs you to connect Gmail again. Open Settings."
    "ALREADY_RUNNING" -> "A sync is already running."
    "CANCELLED" -> "The sync was cancelled."
    else -> {
        val found = listOfNotNull(
            review.takeIf { it > 0 }?.let { "$it to review" },
            approved.takeIf { it > 0 }?.let { "$it approved automatically" },
            statement.takeIf { it > 0 }?.let { "$it from statements" },
        ).joinToString(", ").ifEmpty { "nothing new" }
        (if (status == "PARTIAL" || status == "FAILED") "Sync did not finish. Try again. So far: " else "Synced: ") + found + "."
    }
}
