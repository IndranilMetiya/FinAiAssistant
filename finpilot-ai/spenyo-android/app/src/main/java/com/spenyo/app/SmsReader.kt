package com.spenyo.app

import java.math.BigDecimal
import java.time.DateTimeException
import java.time.LocalDate
import java.util.regex.Matcher
import java.util.regex.Pattern as JavaPattern

/** What one bank message or statement row says about a payment. */
data class ReadPayment(
    val amount: Long,
    val credit: Boolean,
    val merchant: String,
    val at: Long,
    /** BANK_REPORTED, MESSAGE_RECEIVED or DATE_ONLY. */
    val timeSource: String,
    val method: String,
    val category: String,
    val upiId: String?,
    val reference: String?,
    val last4: String?,
    /** The text leaves no doubt about which number is the amount. */
    val amountCertain: Boolean,
)

class Rejected(val reason: String) : Exception(reason)

/** A regular expression that behaves like Python's re module with IGNORECASE. */
class Pattern(pattern: String, ignoreCase: Boolean = true) {
    class Match(private val text: String, matcher: Matcher, names: List<String>) {
        private val groups = List(matcher.groupCount() + 1) { matcher.start(it) to matcher.end(it) }
        private val named = names.associateWith { matcher.start(it) to matcher.end(it) }
        val start get() = groups[0].first
        val end get() = groups[0].second
        /** Where the group starts, or -1. */
        fun at(name: String) = named[name]?.first ?: -1
        operator fun get(group: Int) = cut(groups[group])
        operator fun get(name: String) = named[name]?.let(::cut)
        private fun cut(range: Pair<Int, Int>) = if (range.first < 0) null else text.substring(range.first, range.second)
    }

    private val names = NAME.findAll(pattern).map { it.groupValues[1] }.toList()
    private val flags = UNICODE or if (ignoreCase) JavaPattern.CASE_INSENSITIVE or JavaPattern.UNICODE_CASE else 0
    private val expression = JavaPattern.compile(pattern, flags)
    private val complete = JavaPattern.compile("\\A(?:$pattern)\\z", flags)

    fun all(text: String): List<Match> = expression.matcher(text).let { found -> buildList { while (found.find()) add(Match(text, found, names)) } }
    fun first(text: String): Match? = expression.matcher(text).let { if (it.find()) Match(text, it, names) else null }
    fun found(text: String): Boolean = expression.matcher(text).find()
    /** The whole text, like Python's fullmatch. */
    fun whole(text: String): Match? = complete.matcher(text).let { if (it.find()) Match(text, it, names) else null }
    fun removed(text: String): String = replaced(text, "")
    /** $1 in the template is the first group. */
    fun replaced(text: String, template: String): String = expression.matcher(text).replaceAll(template)
    /** Like Python's re.split, for patterns without groups. */
    fun split(text: String): List<String> {
        var from = 0
        return all(text).map { match -> text.substring(from, match.start).also { from = match.end } } + text.substring(from)
    }

    private companion object {
        val NAME = Regex("""\(\?<([a-z]\w*)>""")
        // Android always reads \w, \b and \d as Unicode and refuses the flag. Tests on a computer need it.
        val UNICODE = if (System.getProperty("java.vm.name") == "Dalvik") 0 else JavaPattern.UNICODE_CHARACTER_CLASS
    }
}

/** Decides which messages Spenyo looks at. The rules of the FinPilot apps, and SBI's UPI messages. */
object BankMessage {
    // SBI writes "debited by 540.00" without a currency.
    private val money = Pattern("""(?:\bRs\.?|\bINR|₹)\s*\d|\b(?:debited|credited)\s+by\s+\d""")
    private val moved = Pattern("""\b(?:debited|credited|spent|paid|sent|received|withdrawn|deposited|purchase|transferred|txn|transaction|dr|cr)\b""")
    private val secret = Pattern("""\b(?:otp|one[\s-]?time\s+(?:password|pin)|verification\s+code|passcode|cvv)\b""")
    // Many payment alerts end with "Never share your OTP"; those are not OTP messages.
    private val warning = Pattern("""\b(?:do\s*n[o'’]?t|never|not)\s+(?:ever\s+)?(?:share|disclose|reveal)[^.!]*|\b(?:bank|we)\s+never\s+asks?[^.!]*""")

    /** Banks send from names such as VM-HDFCBK. People send from phone numbers. The sender of pasted text is unknown. */
    fun accepts(body: String, sender: String? = null): Boolean {
        if (!sender.isNullOrEmpty() && (sender.none { it.isLetter() } || sender.length > 64)) return false
        return body.length <= 2000 && money.found(body) && moved.found(body) && !secret.found(warning.removed(body))
    }
}

/**
 * Reads bank messages on the phone. This is the Kotlin copy of ai-service/sms_parser.py and the files it uses.
 * Change them together, then run finpilot-ios-local/make-examples.py: the tests compare the two.
 * Messages that are unknown or can be read in two ways are refused, never guessed.
 */
object SmsReader {
    const val UNKNOWN = "UNKNOWN MERCHANT"

    fun read(body: String, sender: String? = null, received: Long?, now: Long = now()): ReadPayment {
        val text = joined(body)
        if (!sender.isNullOrEmpty() && phoneNumber.whole(sender.filter { !it.isWhitespace() && it != '-' }) != null) throw Rejected("PERSONAL_SENDER")
        if (notATransaction.found(text) || badBody.found(text)) throw Rejected("NOT_A_TRANSACTION")
        val ids = identifiers(text)
        val payment = fromTemplate(text, received, ids) ?: run {
            // Without a masked account or card it may be an advertisement.
            if (ids.last4 == null) throw Rejected("NO_ACCOUNT")
            generic(text, received, ids)
        }
        if (payment.at > now + 86400) throw Rejected("FUTURE_DATE")
        return payment.copy(category = Categorizer.category(payment.merchant, body, payment.method, payment.credit))
    }

    fun joined(text: String): String = text.split { it.isWhitespace() || it == '\u0085' }.joinToString(" ")

    private inline fun String.split(separator: (Char) -> Boolean): List<String> {
        val words = mutableListOf<String>()
        var from = -1
        forEachIndexed { index, char ->
            if (separator(char)) { if (from >= 0) words += substring(from, index); from = -1 } else if (from < 0) from = index
        }
        if (from >= 0) words += substring(from)
        return words
    }

    // Known layouts

    private val phoneNumber = Pattern("""\+?\d{10,13}""")
    private val notATransaction = Pattern(
        """\b(?:otp|one[\s-]time password|verification code)\s*(?:is|:|for|to)\b|""" +
            """\bis\s+(?:your|the)\s+(?:\w+\s+){0,3}(?:otp|one[\s-]time password|code)\b|""" +
            """\b(?:has\s+)?request(?:ed|ing)\s+(?:money|payment|rs|inr|₹)|\bcollect request\b|""" +
            """\b(?:failed|declined|unsuccessful)\b|""" +
            """\b(?:payment|amount|bill|emi|minimum|total)\s+(?:amount\s+)?(?:is\s+)?due\b|\bdue (?:on|date|by)\b|""" +
            """\bpre-?approved\b|\bapply now\b|\bcongratulations\b""",
    )

    private const val RS = """(?:INR|Rs\.?|₹)\s*"""
    private const val AMT = """(?<amount>\d[\d,]*(?:\.\d{1,2})?)(?![\d,]*\d)"""
    private const val MASK = """(?:no\.?\s*)?(?:ending\s+)?[x*]*\s?\d{3,6}"""
    private const val ACCT = """(?:a/c|ac|acct|account)\.?\s*$MASK"""
    private const val WHEN = """(?<date>\d{4}-\d{2}-\d{2}|\d{1,2}[-/]\d{1,2}[-/]\d{2,4}|\d{1,2}[- ]?[A-Za-z]{3}[- ]?\d{2,4})""" +
        """(?:[\s,:]+(?:at\s+)?(?<time>\d{1,2}:\d{2}(?::\d{2})?(?:\s?[AP]M)?))?(?:\s*IST)?"""
    private const val WHO = """(?<merchant>.{1,120}?)"""
    private const val STOP = """(?=\s*(?:\.\s|\.?$|\(|;|,|\bref|\bUPI\b|\bavl|\bavail|\bnot you|\bif not|\bcall\b|\bsms\b|-SBI))"""

    private class Template(val credit: Boolean, val method: String, pattern: String) { val pattern = Pattern(pattern) }

    private val templates = listOf(
        Template(false, "UPI", """\bsent\s+$RS$AMT\s+from\s+.{2,40}?$ACCT\s+to\s+$WHO\s+on\s+$WHEN"""),
        Template(false, "CARD", """$RS$AMT\s+spent\s+(?:on|using|via|from)\s+.{0,40}?card\s*$MASK\s+at\s+$WHO\s+on\s+$WHEN"""),
        Template(false, "CARD", """$RS$AMT\s+spent\s+(?:on|using|via|from)\s+.{0,40}?card\s*$MASK\s+on\s+$WHEN\s+(?:at|on)\s+$WHO$STOP"""),
        Template(false, "CARD", """\bspent\s+$RS$AMT\s+.{0,30}?card\s*$MASK\s+$WHEN\s+$WHO$STOP"""),
        Template(false, "UPI", """\b$ACCT\s+(?:is\s+)?debited\s+(?:for|with)\s+$RS$AMT\s+on\s+$WHEN\s*[;,&]\s*(?:and\s+)?$WHO\s+credited\b"""),
        Template(false, "UPI", """\b$ACCT[\s-]*debited\s+by\s+(?:$RS)?$AMT\s+on\s+(?:date\s+)?$WHEN\s+(?:trf|transfer(?:red)?)\s+to\s+$WHO$STOP"""),
        Template(true, "UPI", """\b$ACCT[\s-]*credited\s+by\s+(?:$RS)?$AMT\s+on\s+(?:date\s+)?$WHEN\s+(?:trf|transfer(?:red)?)\s+from\s+$WHO$STOP"""),
        Template(false, "UPI", """$RS$AMT\s+debited\s+(?:from\s+)?$ACCT\s+$WHEN\s+UPI/P2[AM]/\d+/$WHO$STOP"""),
        Template(true, "UPI", """$RS$AMT\s+credited\s+(?:to\s+)?$ACCT\s+$WHEN\s+UPI/P2[AM]/\d+/$WHO$STOP"""),
        Template(true, "UPI", """$RS$AMT\s+credited\s+to\s+.{0,40}?$ACCT\s+on\s+$WHEN\s+(?:from|by)\s+(?:VPA\s+)?$WHO$STOP"""),
        Template(true, "UPI", """\b$ACCT\s+is\s+credited\s+with\s+$RS$AMT\s+on\s+$WHEN\s+from\s+$WHO$STOP"""),
    )

    private fun fromTemplate(text: String, received: Long?, ids: Identifiers): ReadPayment? {
        // Two layouts that found the same number agree.
        val found = LinkedHashMap<Int, Pair<Template, Pattern.Match>>()
        for (template in templates) for (match in template.pattern.all(text)) found.putIfAbsent(match.at("amount"), template to match)
        val (template, match) = found.values.firstOrNull() ?: return null
        if (found.size > 1) throw Rejected("AMBIGUOUS")
        val day = day(match["date"]!!) ?: throw Rejected("DATE_INVALID")
        val (at, source) = match["time"]?.let { startOf(day) + (clock(it) ?: throw Rejected("TIME_INVALID")) to "BANK_REPORTED" } ?: timeFor(day, received)
        return ReadPayment(
            amount(match["amount"]!!), template.credit, cleanName(match["merchant"]!!) ?: UNKNOWN, at, source,
            templateMethod(template.method, text), "", ids.upiId, ids.reference, ids.last4, true,
        )
    }

    private val upiHint = Pattern("""\bupi\b|@""")
    private val transfer = Pattern("""\b(?:NEFT|IMPS|RTGS)\b""")
    private val debitCard = Pattern("""\bdebit\s+card\b""")
    // Only credit cards report a remaining limit.
    private val creditCard = Pattern("""\bcredit\s+card\b|\b(?:avl|available|avail)\.?\s*(?:cr(?:edit)?\s*)?(?:limit|lmt)\b""")

    private fun templateMethod(method: String, text: String) = when {
        method == "UPI" && !upiHint.found(text) && transfer.found(text) -> "BANK_TRANSFER"
        method != "CARD" -> method
        debitCard.found(text) -> "DEBIT_CARD"
        creditCard.found(text) -> "CREDIT_CARD"
        else -> "CARD"
    }

    // Any other bank

    private const val GENERIC_AMOUNT = """(?:INR\b|Rs\.?\s*|₹)\s*(?<amount>\d[\d,]*(?:\.\d{1,2})?)(?![\d,]|\.\d)"""
    private const val ACTION = """(?<action>debited|credited|spent|paid|received|withdrawn|transferred)"""
    private val events = listOf(
        Pattern("""$GENERIC_AMOUNT\s+(?:(?:has been|was|is)\s+)?$ACTION\b"""),
        Pattern("""$ACTION\s+(?:(?:by|with|for|of|amount of)\s+)?$GENERIC_AMOUNT"""),
    )
    private val badBody = Pattern(
        """\b(?:transaction|payment|transfer)\s+(?:(?:has|was|is)\s+)?(?:been\s+)?(?:failed|declined|unsuccessful|pending)\b|""" +
            """\b(?:will be|to be)\s+(?:debited|credited)\b|\byour (?:otp|one.time password)\s+is\b""",
    )
    private val instrument = Pattern("""\b(?:UPI|NEFT|IMPS|RTGS|bank account|account|a/c|credit card|debit card|card ending|card no|ATM)\b""")
    private val you = Pattern("""\byou\s+(?:have\s+)?$""")
    private val intoAccount = Pattern("""^\s+(?:in|into|to)\s+your\s+(?:bank\s+)?account\b""")
    private val intoCard = Pattern("""^\s+(?:on|to|towards|for|against)\s+your\s+(?:\w+\s+){0,3}credit\s+card\b""")
    private val fromAccount = Pattern("""^\s+from\s+your\s+(?:bank\s+)?account\b""")

    private fun generic(text: String, received: Long?, ids: Identifiers): ReadPayment {
        val matches = events.flatMap { it.all(text) }
        val match = matches.firstOrNull() ?: throw Rejected("NO_AMOUNT")
        if (matches.size > 1) throw Rejected("AMBIGUOUS")
        fun piece(from: Int, to: Int) = text.substring(maxOf(0, from), minOf(to, text.length))
        val context = piece(match.start - 100, match.end + 240)
        if (!instrument.found(context)) throw Rejected("NO_PAYMENT_CONTEXT")

        val action = match["action"]!!.lowercase()
        val credit = if (action !in setOf("paid", "received", "transferred")) action == "credited" else {
            val after = piece(match.end, match.end + 80)
            val byYou = you.found(piece(match.start - 30, match.start))
            when {
                // The second one is a bill payment that the card issuer has received.
                intoAccount.found(after) || (action == "received" && !byYou && intoCard.found(after)) ->
                    if (byYou && action != "received") throw Rejected("AMBIGUOUS_DIRECTION") else true
                fromAccount.found(after) -> if (action == "received") throw Rejected("AMBIGUOUS_DIRECTION") else false
                byYou -> action == "received"
                else -> throw Rejected("AMBIGUOUS_DIRECTION")
            }
        }
        val rest = piece(match.end, match.end + 240)
        val (at, source) = transactionTime(rest, received) ?: received?.let { it to "MESSAGE_RECEIVED" } ?: throw Rejected("NO_DATE")
        val value = amount(match["amount"]!!)
        return ReadPayment(value, credit, counterparty(rest, credit), at, source, genericMethod(context), "", ids.upiId, ids.reference, ids.last4, certain(text, value))
    }

    private val methods = listOf(
        Pattern("""\b(?:UPI|VPA)\b""") to "UPI", Pattern("""\b(?:NEFT|IMPS|RTGS|bank transfer)\b""") to "BANK_TRANSFER",
        Pattern("""\bcredit\s+card\b""") to "CREDIT_CARD", Pattern("""\b(?:debit\s+card|ATM)\b""") to "DEBIT_CARD",
    )
    private fun genericMethod(text: String) = methods.firstOrNull { it.first.found(text) }?.second ?: "OTHER"

    // Amounts

    private val validAmount = Pattern("""(?:\d+|\d{1,3}(?:,\d{3})+|\d{1,2}(?:,\d{2})*,\d{3})(?:\.\d{1,2})?""")

    private fun amount(text: String): Long {
        if (validAmount.whole(text) == null || text.any { it.code > 127 }) throw Rejected("AMOUNT_INVALID")
        val value = BigDecimal(text.replace(",", ""))
        if (value.signum() <= 0 || value >= BigDecimal(10_000_000_000_000)) throw Rejected("AMOUNT_INVALID")
        return value.movePointRight(2).toLong()
    }

    private val evidence = run {
        val currency = """(?:INR\b|Rs\.?|₹)"""
        val amount = """(?<amount>\d[\d,]*(?:\.\d{1,2})?)(?![\d,]|\.\d)"""
        val action = "(?:debited|credited|spent|paid|received|withdrawn|transferred)"
        listOf(
            Pattern("""$currency\s*$amount\s+(?:(?:has been|was|is)\s+)?$action\b"""),
            Pattern("""\b$action\s+(?:(?:by|with|for|of|amount of)\s+)?$currency\s*$amount"""),
            Pattern("""\bhas been used for a transaction of\s+$currency\s*$amount"""),
        )
    }

    private fun certain(text: String, value: Long): Boolean {
        val found = evidence.flatMap { it.all(text) }
        if (found.map { it.at("amount") }.toSet().size != 1) return false
        return try { amount(found[0]["amount"]!!) == value } catch (_: Rejected) { false }
    }

    // Dates and times

    private val datePattern = Pattern(
        """\b(?:on\s+|(?:transaction\s+)?date\s*:\s*)(?<date>(?:\d{4}-\d{1,2}-\d{1,2}|\d{1,2}[-/]\d{1,2}[-/](?:\d{4}|\d{2})|""" +
            """[A-Za-z]{3,9}\s+\d{1,2},?\s+\d{4}|\d{1,2}\s+[A-Za-z]{3,9}\s+\d{4}|\d{1,2}[- ]?[A-Za-z]{3}[- ]?(?:\d{4}|\d{2})))(?![\w/-])""" +
            """(?:\s+(?:(?:at\s+)|(?:time\s*:\s*))?(?<time>\d{1,2}:\d{2}(?::\d{2})?(?:\s*[AP]M)?)(?:\s*(?<zone>IST|UTC|GMT|Z|[+-]\d{2}:?\d{2}))?)?""",
    )

    private fun transactionTime(text: String, received: Long?): Pair<Long, String>? {
        val match = datePattern.first(text) ?: return null
        val day = day(match["date"]!!) ?: return null
        val clock = clock(match["time"] ?: return timeFor(day, received)) ?: return null
        val zone = (match["zone"] ?: "IST").uppercase()
        val offset = when (zone) {
            "IST" -> 19800
            "UTC", "GMT", "Z" -> 0
            else -> {
                val digits = zone.filter { it.isDigit() }
                val hours = digits.take(2).toInt()
                val minutes = digits.takeLast(2).toInt()
                if (hours > 23 || minutes > 59) return null
                (hours * 3600 + minutes * 60) * if (zone.startsWith("-")) -1 else 1
            }
        }
        return startOf(day) + clock + 19800 - offset to "BANK_REPORTED"
    }

    /** The message has a date but no time. Its arrival time counts only if it arrived on that day. */
    private fun timeFor(day: LocalDate, received: Long?): Pair<Long, String> =
        if (received != null && dayOf(received) == day) received to "MESSAGE_RECEIVED" else startOf(day) to "DATE_ONLY"

    private val months = listOf("january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december")
    private val dayForms = listOf(
        """(?<y>\d{4})-(?<m>\d{1,2})-(?<d>\d{1,2})""",
        """(?<d>\d{1,2})(?<s>[-/])(?<m>\d{1,2})\k<s>(?<y>\d{4}|\d{2})""",
        """(?<n>[a-z]{3,9})\s+(?<d>\d{1,2}),?\s+(?<y>\d{4})""",
        """(?<d>\d{1,2})\s+(?<n>[a-z]{3,9})\s+(?<y>\d{4})""",
        """(?<d>\d{1,2})(?<s>[- ]?)(?<n>[a-z]{3})\k<s>(?<y>\d{4}|\d{2})""",
    ).map { Pattern(it) }

    /** Null when the date does not exist. */
    private fun day(text: String): LocalDate? {
        val match = dayForms.firstNotNullOfOrNull { it.whole(text) } ?: return null
        val name = match["n"]?.lowercase()
        val month = if (name != null) months.indexOfFirst { it == name || it.take(3) == name } + 1 else match["m"]!!.toInt()
        val year = match["y"]!!
        val number = year.toInt().let { if (year.length > 2) it else if (it < 69) it + 2000 else it + 1900 }
        return if (number > 0) realDay(number, month, match["d"]!!.toInt()) else null
    }

    fun realDay(year: Int, month: Int, day: Int): LocalDate? = try { LocalDate.of(year, month, day) } catch (_: DateTimeException) { null }

    private val clockForm = Pattern("""(?<h>\d{1,2}):(?<m>\d{2})(?::(?<s>\d{2}))?\s*(?<half>[AP]M)?""")

    /** Seconds since midnight. */
    private fun clock(text: String): Long? {
        val match = clockForm.whole(text) ?: return null
        var hour = match["h"]!!.toInt()
        val minute = match["m"]!!.toInt()
        val second = match["s"]?.toInt() ?: 0
        if (minute > 59 || second > 59) return null
        match["half"]?.let {
            if (hour !in 1..12) return null
            hour = hour % 12 + if (it.uppercase() == "PM") 12 else 0
        }
        return if (hour < 24) hour * 3600L + minute * 60 + second else null
    }

    // Names

    private const val NAME_END = """(?=\s+(?:on|at|via|using|through|ref(?:erence)?|txn|utr|date|time|available balance|balance|UPI (?:ID|transaction)|VPA|""" +
        """merchant\s*(?:name|:)|payee\s*(?:name|:)|beneficiary\s*(?:name|:)|recipient\s*(?:name|:)|remitter\s*(?:name|:)|sender\s*(?:name|:)|""" +
        """important note|if you)\b|[;|]|\.(?:\s|$)|$)"""
    private val idInBrackets = Pattern("""\s*\([^()]*@[^()]*\)\s*$""")
    private val masked = Pattern("""\*{2,}|\bX{3,}\w*\b""")
    private val letter = Pattern("[A-Za-z]")
    private val notAName = Pattern("""^(?:your\b|a/c\b|account\b|card\b|bank account\b|VPA\b|UPI\b|XX+\d|\d{1,2}:\d{2})""")
    private val idFirst = Pattern("""^(?:VPA\s+)?\S+@\S+\s+""")

    private fun cleanName(value: String): String? {
        val name = idInBrackets.removed(value.trim { it in " .,:;-" }).trim()
        return name.takeUnless {
            it.isEmpty() || it.codePointCount(0, it.length) > 255 || '@' in it || masked.found(it) || !letter.found(it) || notAName.found(it) ||
                it.uppercase() in setOf("UNKNOWN", UNKNOWN, "NA", "N/A")
        }
    }

    private class Names(labels: List<String>, link: String) {
        val labels = labels.map { Pattern("""\b$it\s*(.+?)$NAME_END""") }
        val link = Pattern("""\b$link\s+(.+?)$NAME_END""")
    }
    private val senders = Names(listOf("""(?:remitter|sender|payer)(?:\s+name)?\s*:""", """(?:received\s+from|credited\s+from)"""), "from")
    private val payees = Names(listOf("""(?:merchant|payee|beneficiary|recipient)(?:\s+name)?\s*:""", """(?:info\s*:|paid\s+to)"""), "(?:to|at)")

    private fun counterparty(text: String, credit: Boolean): String {
        val names = if (credit) senders else payees
        for (label in names.labels) {
            val matches = label.all(text)
            if (matches.isNotEmpty()) return matches.mapNotNull { cleanName(it[1]!!) }.toSet().singleOrNull() ?: UNKNOWN
        }
        for (match in names.link.all(text)) {
            val candidate = match[1]!!
            // "to VPA shop@bank SHOP NAME": the name follows the UPI ID.
            cleanName(idFirst.removed(candidate))?.let { return it }
            if ('@' in candidate || '*' in candidate) return UNKNOWN
        }
        return UNKNOWN
    }

    // UPI ID, reference and account digits. Each counts only when the text has exactly one.

    private class Identifiers(val upiId: String?, val reference: String?, val last4: String?)

    val upiPattern = Pattern("""(?<![\w.@-])([A-Za-z0-9][\w.\-]{1,190}@[A-Za-z][A-Za-z0-9]{1,60})(?![\w@-]|\.[A-Za-z0-9])""")
    private val referencePattern = Pattern(
        """\b(?:refno|ref(?:erence)?|rrn|utr|upi|imps|neft|rtgs)\b[\s.:#/-]*""" +
            """(?:(?:no|number|id|ref|refno|reference|transaction|txn|is|p2[am])\b[\s.:#/-]*){0,4}([A-Z]{0,6}\d[A-Z0-9]{7,21})\b""",
    )
    private val accountPattern = Pattern(
        """\b(?:a/c|ac|acct|account|card)\b\.?\s*(?:(?:no|number|ending|with|in|is)\b\.?\s*){0,3}""" +
            """(?:[x*]+[\s-]*\d{0,14}?(\d{3,4})|(\d{4}))(?!\d|[.,]\d)\b""",
    )

    private fun identifiers(text: String) = Identifiers(
        upiPattern.all(text).map { it[1]!!.lowercase() }.toSet().singleOrNull(),
        referencePattern.all(text).map { it[1]!!.uppercase() }.toSet().singleOrNull(),
        accountPattern.all(text).map { (it[1] ?: it[2])!! }.toSet().singleOrNull(),
    )
}

/** The Kotlin copy of ai-service/transaction_categorizer.py. */
object Categorizer {
    private val rules = listOf(
        "GROCERIES" to listOf("AMAZON PAY IN GROCERY", "AMAZON FRESH", "INSTAMART", "BLINKIT", "ZEPTO", "BIGBASKET", "DMART"),
        "FOOD_AND_DINING" to listOf("SWIGGY", "ZOMATO", "KFC", "DOMINOS", "MCDONALDS"),
        "SHOPPING" to listOf("AMAZON PAY IN E COMMERCE", "FLIPKART", "MYNTRA", "AJIO"),
        "FUEL" to listOf("INDIAN OIL", "HPCL", "BPCL", "NAYARA"),
        "TRANSPORT" to listOf("UBER", "OLA", "RAPIDO"),
        "TRAVEL" to listOf("IRCTC", "MAKEMYTRIP", "EASEMYTRIP"),
        "ENTERTAINMENT" to listOf("NETFLIX", "SPOTIFY", "BOOKMYSHOW"),
        "UTILITIES" to listOf("CESC", "WBSEDCL"),
        "HEALTHCARE" to listOf("APOLLO PHARMACY", "MEDPLUS"),
    )
    private val selfTransfer = Pattern("""\bself[\s-]+transfer\b|\btransfer(?:red)?\s+to\s+(?:your|my)\s+own\s+(?:bank\s+)?account\b|\btransfer\s+between\s+(?:your|my)\s+own\s+accounts\b""")
    private val transfer = Pattern("""\bp2p\s+(?:transfer|payment)\b|\bperson[\s-]+to[\s-]+person\s+(?:transfer|payment)\b|\bpersonal\s+transfer\b""")
    private val fund = Pattern("""\b(?:MUTUAL FUND|MIRAE ASSET|MOTILAL OSWAL|NIPPON INDIA|QUANT MF|SBI MF)\b""", ignoreCase = false)
    private val purchase = Pattern("""\b(?:SIP|SYSTEMATIC INVESTMENT PLAN|MUTUAL FUND PURCHASE|MF PURCHASE)\b""")
    private val redemption = Pattern("""\b(?:REDEMPTION|REDEEMED)\b""")
    private val billMerchant = Pattern("""^CRED(?: CLUB)?$|\bCREDIT CARD\b|\bCC (?:BILL|PAYMENT)\b""", ignoreCase = false)
    private val billDebit = Pattern("""(?:INR|Rs\.?|₹)\s*\d[\d,.]*.{0,140}?(?:\b(?:towards|for)\s+(?:your\s+|the\s+)?(?:\w+\s+)?(?:bank\s+)?credit\s+card\b|\bcredit\s+card\s+(?:bill|dues|outstanding)\b)""")
    private val billCredit = Pattern("""\bpayment\b.{0,100}?\b(?:received|credited)\b|\b(?:received|credited)\b.{0,60}?\bpayment\b""")
    private val cardPurchase = Pattern("""\bspent\b|\bused for a transaction\b|\bpurchase\b""")
    private val notABill = Pattern("""\b(?:refund(?:ed)?|revers(?:al|ed)|cashback|reward)\b""")
    private val notPlain = Regex("[^A-Z0-9]+")

    /** Capital letters and digits with one space between words, and around the whole name. */
    fun words(merchant: String): String = " " + merchant.uppercase().replace(notPlain, " ").trim() + " "

    fun category(merchant: String, body: String, method: String, credit: Boolean): String {
        val words = words(merchant)
        val name = words.trim()
        // A payment to a credit card moves money you already spent; it is not a new expense.
        if (isCardBill(name, SmsReader.joined(body), method, credit)) return "CARD_BILL_PAYMENT"
        val bankTransfer = method == "UPI" || method == "BANK_TRANSFER"
        if (bankTransfer) {
            if (selfTransfer.found(body)) return "SELF_TRANSFER"
            // Only an identified fund together with explicit words.
            if (fund.found(name)) {
                if (!credit && purchase.found(body)) return "INVESTMENT_PURCHASE"
                if (credit && redemption.found(body)) return "INVESTMENT_REDEMPTION"
            }
        }
        rules.firstOrNull { (_, stores) -> stores.any { " $it " in words } }?.let { return it.first }
        return if (bankTransfer && transfer.found(body)) "TRANSFER" else "UNCATEGORIZED"
    }

    private fun isCardBill(name: String, body: String, method: String, credit: Boolean): Boolean {
        if (notABill.found(body)) return false
        if (credit) return method == "CREDIT_CARD" && billCredit.found(body)
        return !cardPurchase.found(body) && (billMerchant.found(name) || billDebit.found(body))
    }
}
