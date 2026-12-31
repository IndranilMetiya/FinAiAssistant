package com.spenyo.app

import java.math.BigDecimal
import java.math.RoundingMode
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// Amounts are whole paise and times are seconds since 1970, so both are always exact.

val IST: ZoneId = ZoneId.of("Asia/Kolkata")

// The same lists as the website.
val CATEGORIES = listOf(
    "FOOD_AND_DINING", "GROCERIES", "SHOPPING", "FUEL", "TRANSPORT", "TRAVEL", "ENTERTAINMENT", "UTILITIES", "HEALTHCARE",
    "ELECTRONICS", "EDUCATION", "PERSONAL_CARE", "OTHER", "INVESTMENT_PURCHASE", "INVESTMENT_REDEMPTION", "CARD_BILL_PAYMENT",
    "TRANSFER", "SELF_TRANSFER", "UNCATEGORIZED",
)
val METHODS = listOf("UPI", "CREDIT_CARD", "DEBIT_CARD", "BANK_TRANSFER", "WALLET", "CASH", "OTHER", "CARD", "NET_BANKING", "UNKNOWN")

private fun size(paise: Long) = if (paise < 0) -paise else paise

/** 123456750 paise becomes ₹12,34,567.50. */
fun money(paise: Long): String {
    val whole = (size(paise) / 100).toString()
    val rest = size(paise) % 100
    val grouped = if (whole.length <= 3) whole else whole.dropLast(3).reversed().chunked(2).joinToString(",").reversed() + "," + whole.takeLast(3)
    return (if (paise < 0) "−₹" else "₹") + grouped + if (rest == 0L) "" else "." + rest.toString().padStart(2, '0')
}

/** ₹12,50,000 becomes ₹12.5L, as on the website. */
fun shortMoney(paise: Long): String {
    val rupees = BigDecimal.valueOf(size(paise), 2)
    val (unit, name) = when {
        rupees >= BigDecimal(10_000_000) -> 10_000_000 to "Cr"
        rupees >= BigDecimal(100_000) -> 100_000 to "L"
        rupees >= BigDecimal(1000) -> 1000 to "k"
        else -> 1 to ""
    }
    return (if (paise < 0) "−₹" else "₹") + rupees.divide(BigDecimal(unit), 1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + name
}

/** 25050 becomes 250.50, and 25000 becomes 250, for editing. */
fun plainAmount(paise: Long): String = "${paise / 100}" + if (paise % 100 == 0L) "" else "." + (paise % 100).toString().padStart(2, '0')

/** Returns null unless it is a positive amount. */
fun parseAmount(text: String): Long? =
    text.trim().takeIf { Regex("[0-9]{1,13}(\\.[0-9]{1,2})?").matches(it) }?.let { BigDecimal(it).movePointRight(2).toLong() }?.takeIf { it > 0 }

/** The first round number at or above the value, for the top of a chart. */
fun chartTop(value: Long): Long {
    if (value <= 0) return 1
    var power = 1L
    while (value / power >= 10) power *= 10
    return listOf(1, 2, 4, 6, 8, 10).map { power * it }.first { it >= value }
}

fun human(value: String): String =
    if (value == "UPI") value else value.lowercase().split('_').joinToString(" ") { word -> word.replaceFirstChar { it.uppercase() } }

fun now(): Long = Instant.now().epochSecond
fun dayOf(at: Long): LocalDate = Instant.ofEpochSecond(at).atZone(IST).toLocalDate()
fun monthOf(at: Long): YearMonth = YearMonth.from(dayOf(at))
/** Midnight in India. */
fun startOf(day: LocalDate): Long = day.atStartOfDay(IST).toEpochSecond()

/** Moves a payment to another day and keeps its time. */
fun onDay(at: Long, day: LocalDate): Long = startOf(day) + at - startOf(dayOf(at))

private fun format(pattern: String) = DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH)
private val DAY = format("d MMM yyyy")
private val DAY_AND_TIME = format("d MMM yyyy, h:mm a")
private val MONTH = format("MMMM yyyy")
private val SHORT_MONTH = format("MMM")

fun dateLabel(day: LocalDate): String = day.format(DAY)
fun dateLabel(at: Long, time: Boolean = false): String = Instant.ofEpochSecond(at).atZone(IST).format(if (time) DAY_AND_TIME else DAY)
fun monthLabel(month: YearMonth): String = month.format(MONTH)
fun shortMonth(month: YearMonth): String = month.format(SHORT_MONTH)

fun plural(count: Int, one: String, many: String = one + "s") = "$count ${if (count == 1) one else many}"

fun sha256(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
