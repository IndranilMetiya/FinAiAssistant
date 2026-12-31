package com.spenyo.app

import java.math.BigDecimal
import java.time.LocalDate

/** What a bank or card statement says. */
class Statement(
    val card: Boolean,
    /** The payments agree with the balances or totals the bank printed. */
    val verified: Boolean,
    val bank: String?,
    val last4: String?,
    val from: LocalDate,
    val to: LocalDate,
    val rows: List<Row>,
    /** Rows the running balance does not prove. They are shown, never added. */
    val unread: List<Unread>,
) {
    /** The same payment in another copy of the statement has the same key. */
    class Row(val key: String, val payment: ReadPayment)
    data class Unread(val day: LocalDate, val text: String)
}

/** Why a statement could not be read. */
enum class StatementProblem(val text: String) {
    PASSWORD_REQUIRED("This statement is locked. Enter its password."),
    PASSWORD_WRONG("That password did not open the statement. Check the bank's email for the format."),
    NO_TEXT("This PDF is a scanned image, which Spenyo cannot read."),
    TOO_LARGE("This statement is too long. Download a shorter period."),
    CARD_LAYOUT("The card statement opened, but Spenyo could not find its payments. This bank's layout is not supported yet."),
    NOT_RECOGNIZED("Spenyo could not find payments with a running balance in this PDF."),
    UNREADABLE("This file could not be read as a PDF."),
}

class StatementException(val problem: StatementProblem) : Exception(problem.name)

/**
 * Finds the payments in the text of a statement. This is the Kotlin copy of ai-service/statement_parser.py and card_statement_parser.py.
 * Change them together, then run finpilot-ios-local/make-examples.py: the tests compare the two.
 */
object StatementReader {
    private const val MAX_ROWS = 2000
    private val lineEnd = Regex("[\\n\\r\\u000B\\u000C\\u0085\\u2028\\u2029]")

    // Bank accounts

    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private const val DATE = """(\d{1,2})(?:[/-](\d{1,2})[/-]|[ -]?([A-Za-z]{3})[a-z]{0,6}[ ,-]*)(\d{4}|\d{2})(?!\d)"""
    private const val MONEY = """(?<![\w.,/-])(-?)(?:(?:Rs\.?|INR|₹)\s*)?(\d{1,3}(?:,\d{2,3})+\.\d{2}|\d+\.\d{2})(?![\d.,/%])(?:\s*\(?(CR|DR)\b\)?)?"""
    private val rowStart = Pattern("""^(?:\d{1,4}[ .)]+)?$DATE""", ignoreCase = false)
    private val leadingDate = Pattern("""^\s*$DATE(?:\s+\d{1,2}:\d{2}(?::\d{2})?)?""", ignoreCase = false)
    // A date broken over two or three lines: "12 Dec" and "2026", or "12-12-" and "26".
    private val splitName = Pattern("""(?m)^(\s*\d{1,2})\s+([A-Za-z]{3})\s+(\d{4})\b""", ignoreCase = false)
    private val splitNumber = Pattern("""(?m)^(\s*\d{1,2}[/-])\s*(\d{1,2}[/-])\s*(\d{4}|\d{2})\b""", ignoreCase = false)
    // Narrow date columns: "12 Dec  12 Dec  TO TRANSFER ..." with "2026  2026 ..." on the next line.
    private val splitYears = Pattern("""(?m)^([ \t]*\d{1,2} [A-Za-z]{3})([ \t]+\d{1,2} [A-Za-z]{3})(?![A-Za-z]|[ ,-]*\d{4}\b)([^\n]*)\n[ \t]*(\d{4})[ \t]+(\d{4})\b""", ignoreCase = false)
    private val moneyPattern = Pattern(MONEY)
    private val opening = Pattern("""(?:opening\s+balance|brought\s+forward|balance\s+b/?f|\bb/f\b|balance\s+as\s+on)[^\n]{0,80}?$MONEY""")
    // Text that ends the last row on a page.
    private val footer = Pattern(
        """^\s*(?:page\s+(?:no\.?\s*)?\d|statement\s+summary|closing\s+balance|opening\s+balance|brought\s+forward|""" +
            """carried\s+forward|grand\s+total|total\b|this\s+is\s+a\s+computer|\*\*|--|txn\s+date|transaction\s+date|date\s)""",
    )
    private val account = Pattern("""\b(?:a/?c|account)\s*(?:no|number|num)?\b[\s.:#-]*([\dX*]{2,16}\d{4})\b""")
    private val ifsc = Pattern("""\b([A-Z]{4})0[A-Z0-9]{6}\b""", ignoreCase = false)
    private val banks = mapOf(
        "SBIN" to "SBI", "HDFC" to "HDFC Bank", "ICIC" to "ICICI Bank", "UTIB" to "Axis Bank", "KKBK" to "Kotak Mahindra Bank", "PUNB" to "Punjab National Bank",
        "BARB" to "Bank of Baroda", "CNRB" to "Canara Bank", "UBIN" to "Union Bank", "IDIB" to "Indian Bank", "YESB" to "Yes Bank", "IDFB" to "IDFC First Bank",
        "INDB" to "IndusInd Bank", "BKID" to "Bank of India", "FDRL" to "Federal Bank", "IOBA" to "Indian Overseas Bank", "UCBA" to "UCO Bank",
    )
    private val bankNames = Pattern("state bank of india|" + banks.values.filter { it != "SBI" }.sorted().joinToString("|"))
    private val debitWords = Pattern("""/DR/|\bTO TRANSFER\b|\bWDL\b|\bWITHDRAWAL\b|\bPURCHASE\b|\bDEBIT\b""")
    private val creditWords = Pattern("""/CR/|\bBY TRANSFER\b|\bDEPOSIT\b|\bSALARY\b|\bCREDIT INTEREST\b|\bINTEREST CREDIT\b""")

    private class Line(val day: LocalDate, val text: String, val money: List<Long>)
    private class Proven(val credit: Boolean, val amount: Long, val balance: Long)
    private class Checked(val line: Line, val proven: Proven?)

    /** Null for a date that does not exist or lies in the future. */
    private fun day(match: Pattern.Match): LocalDate? {
        val year = match[4]!!
        val month = match[2]?.toInt() ?: (months.indexOf(match[3]!!.lowercase()) + 1)
        return SmsReader.realDay(if (year.length == 2) year.toInt() + 2000 else year.toInt(), month, match[1]!!.toInt())?.takeIf { it.year >= 1990 && startOf(it) <= now() }
    }

    /** An overdrawn (DR) balance is negative. */
    private fun value(match: Pattern.Match): Long = number(match[2]!!).let { if (match[1] == "-" || match[3]?.uppercase() == "DR") -it else it }
    // Nobody has more than this, and sums of it still fit.
    private fun number(text: String): Long = BigDecimal(text.replace(",", "")).movePointRight(2).min(BigDecimal(1_000_000_000_000_000)).toLong()
    private fun size(value: Long) = if (value < 0) -value else value

    private fun split(text: String): List<Line> {
        val rows = mutableListOf<Line>()
        var day: LocalDate? = null
        var parts = mutableListOf<String>()
        fun close() {
            val found = parts.flatMap(moneyPattern::all)
            day?.let { if (found.size >= 2) rows += Line(it, SmsReader.joined(moneyPattern.replaced(parts.joinToString(" "), " ")), found.map(::value)) }
        }
        val whole = splitNumber.replaced(splitName.replaced(splitYears.replaced(text, "$1 $4$2 $5$3\n"), "$1 $2 $3"), "$1$2$3")
        for (raw in whole.split(lineEnd)) {
            val line = SmsReader.joined(raw)
            val start = rowStart.first(line)
            val found = start?.let(::day)
            if (found != null) {
                val rest = line.substring(start.end)
                // A date directly after the transaction date is the value date.
                if (day != null && moneyPattern.all(rest).size < 2 && parts.all { it.isEmpty() }) {
                    parts += rest
                    continue
                }
                close()
                day = found
                parts = mutableListOf(leadingDate.removed(rest).trim())
            } else if (day != null) {
                if (footer.found(line)) {
                    close()
                    day = null
                    parts = mutableListOf()
                } else if (line.isNotEmpty()) parts += line
            }
        }
        close()
        return rows
    }

    /** Two of the numbers must explain the step from the previous balance. */
    private fun prove(previous: Long, money: List<Long>): Proven? {
        for ((index, amount) in money.withIndex()) if (amount != 0L) for (balance in money.drop(index + 1)) {
            if (previous + size(amount) == balance) return Proven(true, size(amount), balance)
            if (previous - size(amount) == balance) return Proven(false, size(amount), balance)
        }
        return null
    }

    /** A row counts only if the running balance proves its amount and its direction. */
    private fun check(rows: List<Line>, opening: Long?): List<Checked> {
        var previous = opening
        return rows.mapIndexed { position, row ->
            var proven = previous?.let { prove(it, row.money) }
            val values = row.money.filter { it != 0L }
            if (proven == null && position == 0) {
                // No earlier balance to compare with, so the bank's own wording must be clear.
                val debit = debitWords.found(row.text)
                val credit = creditWords.found(row.text)
                if (debit != credit && values.size >= 2) proven = Proven(credit, size(values[0]), values[1])
            }
            previous = proven?.balance ?: values.getOrNull(1) ?: row.money.last()
            Checked(row, proven)
        }
    }

    private fun provenCount(rows: List<Checked>) = rows.count { it.proven != null }

    private fun account(text: String): List<Checked> {
        val rows = split(text).take(MAX_ROWS + 1)
        val first = opening.first(text)?.let(::value)
        // Some banks print the newest payment first.
        return listOf(check(rows, first), check(rows.reversed(), first)).maxBy(::provenCount)
    }

    /** Takes the text in one or two versions. Whichever proves more payments is used. */
    fun parse(texts: List<String>): Statement {
        val (checked, text) = texts.map { account(it) to it }.maxBy { provenCount(it.first) }
        if (checked.size > MAX_ROWS) throw StatementException(StatementProblem.TOO_LARGE)
        val proven = provenCount(checked)
        if ((proven < 2 || proven * 2 < checked.size) && texts.any(cardStatement::found)) return card(texts)
        if (proven == 0) throw StatementException(StatementProblem.NOT_RECOGNIZED)

        val (last4, bank) = header(text)
        val rows = mutableListOf<Statement.Row>()
        val unread = mutableListOf<Statement.Unread>()
        val keys = Keys()
        for (item in checked) {
            val row = item.proven
            if (row == null) {
                unread += Statement.Unread(item.line.day, item.line.text.take(120))
                continue
            }
            // The balance makes this the same key when statements overlap or are read again.
            val key = keys.next("${item.line.day}|${if (row.credit) "CREDIT" else "DEBIT"}|${row.amount}|${row.balance}")
            val about = describe(item.line.text)
            rows += Statement.Row(
                key,
                ReadPayment(
                    row.amount, row.credit, about.merchant, startOf(item.line.day), "DATE_ONLY", about.method,
                    category(item.line.text, about.merchant, about.method, row.credit), about.upiId, about.reference, last4, true,
                ),
            )
        }
        val days = checked.map { it.line.day }
        return Statement(false, true, bank, last4, days.min(), days.max(), rows, unread)
    }

    /** Equal payments of one statement get different keys. */
    private class Keys {
        private val seen = HashMap<String, Int>()
        fun next(identity: String) = sha256("$identity|${seen.merge(identity, 1, Int::plus)}")
    }

    private fun header(text: String): Pair<String?, String?> {
        // Other people's bank codes appear in the rows, so look only above them.
        val header = text.take(6000).split(lineEnd)
            .takeWhile { line -> !(rowStart.found(line.trim()) && (moneyPattern.found(line) || '/' in line.drop(12))) }.joinToString("\n")
        val accounts = account.all(header).map { it[1]!!.takeLast(4) }.toSet()
        return accounts.singleOrNull() to (ifsc.all(header).firstNotNullOfOrNull { banks[it[1]!!] } ?: bankName(header))
    }

    private fun bankName(text: String): String? {
        val found = bankNames.first(text)?.get(0)?.lowercase() ?: return null
        return if (found == "state bank of india") "SBI" else banks.values.firstOrNull { it.lowercase() == found }
    }

    // Descriptions

    private val bill = Pattern("""\bCREDIT CARD\b|\bSBI ?CARDS?\b|\bCC ?(?:BILL|PAYMENT)\b|\bCRED ?CLUB\b|\bCRED\b(?!IT)""")
    private val fundPurchase = Pattern("""\bMUTUAL FUND\b|\bINDIAN CLEARING CORP|\bICCL\b|\bNSE CLEARING\b|\bNSCCL\b|\bBSE STAR\b""")
    private val noise = setOf(
        "UPI", "DR", "CR", "P2M", "P2A", "P2P", "IMPS", "NEFT", "RTGS", "MMT", "INB", "MOB", "TO", "BY", "TRANSFER", "PAYMENT", "PAY", "NA",
        "TO TRANSFER", "BY TRANSFER", "WDL TFR", "DEP TFR", "COLLECT", "MB", "NB",
    ) + banks.keys
    private val prefix = Pattern("""^(?:(?:TO TRANSFER|BY TRANSFER|WDL TFR|DEP TFR|DEBIT|CREDIT(?! CARD)|ACH|NACH|ECS|DR|CR|INB|NEFT|RTGS|IMPS|POS|PURCHASE)\b[\s\-.]*)+""")
    private val upi = Pattern("""\bUPI\b""")
    private val bankTransfer = Pattern("""\b(?:IMPS|NEFT|RTGS|MMT)\b""")
    private val twelveDigits = Pattern("""(?<!\d)\d{12}(?!\d)""")
    private val debitCard = Pattern("""\b(?:POS|ATM|ECOM|DEBIT CARD|OTHPOS|PURCH)\b""")
    private val transfer = Pattern("""\b(?:NEFT|IMPS|RTGS|ACH|NACH|ECS|TRANSFER|TFR|INB|SIP)\b""")
    private val cash = Pattern("""\bATM\b.*\b(?:WDL|WITHDRAWAL|CASH)\b|\b(?:NWD|ATW)\b""")
    private val separator = Pattern("""/|(?<=\w)-(?=\w)|\s-\s?|-$""")
    private val twoLetters = Pattern("[A-Za-z]{2}")
    private val fiveDigits = Pattern("""\d{5,}""")
    private val codes = Pattern("""[*/:]+|\b[A-Z]*\d{6,}[A-Z\d]*\b""", ignoreCase = false)

    private class About(val merchant: String, val method: String, val upiId: String?, val reference: String?)

    private fun describe(text: String): About {
        val upper = text.uppercase()
        val isUpi = upi.found(upper)
        val reference = if (!isUpi && !bankTransfer.found(upper)) null
        else twelveDigits.all(text.filterNot { it.isWhitespace() }).map { it[0]!! }.toSet().singleOrNull()
        // Next to a space it may be cut off by a narrow column, and half an ID could belong to someone else.
        fun space(index: Int) = text.getOrNull(index)?.isWhitespace() == true
        val upiId = SmsReader.upiPattern.all(text).filter { !space(it.start - 1) && !space(it.end) }.map { it[1]!!.lowercase() }.toSet().singleOrNull()
        val method = if (isUpi) "UPI" else if (debitCard.found(upper)) "DEBIT_CARD" else if (transfer.found(upper)) "BANK_TRANSFER" else "OTHER"
        if (cash.found(upper)) return About("ATM WITHDRAWAL", method, null, reference)

        var name: String? = null
        if (isUpi || '/' in text) {
            name = separator.split(text.substring(if (isUpi) text.indexOf("UPI", ignoreCase = true) else 0)).asSequence().map { SmsReader.joined(it.trim { c -> c in " -*:." }) }
                .firstOrNull { it.uppercase() !in noise && '@' !in it && twoLetters.found(it) && !fiveDigits.found(it) && ifsc.whole(it) == null }
        }
        if (name == null) {
            val plain = SmsReader.joined(codes.replaced(text, " ")).trim { it in " -." }
            name = prefix.removed(plain).trim { it in " -." }.ifEmpty { plain }
        }
        return About(name.take(100).ifEmpty { SmsReader.UNKNOWN }, method, upiId, reference)
    }

    private fun category(text: String, merchant: String, method: String, credit: Boolean): String = when {
        !credit && bill.found(text) -> "CARD_BILL_PAYMENT"
        !credit && fundPurchase.found(text) -> "INVESTMENT_PURCHASE"
        else -> Categorizer.category(merchant, text, method, credit)
    }

    // Credit cards. There is no running balance, so the rows must add up to the printed totals together.

    private val cardStatement = Pattern("""\b(?:minimum|total)\s*(?:amount|payment)\s*due\b|\btotal\s*dues\b""")
    private const val PLAIN_NUMBER = """(?:\d{1,3}(?:,\d{2,3})+\.\d{2}|\d+\.\d{2})"""
    private val printedAmount = Pattern("""(?<![\d.,/])($PLAIN_NUMBER)(?![\d.,/%])""")
    private val lastAmount = Pattern("""(?<![\w.,/])(\+\s?|-)?(?:(?:₹|`|Rs\.?|INR|C)\s*)?($PLAIN_NUMBER)\s*(CR|DR|C|D)?\.?\s*[l●•]?\s*$""")
    private val cardNumber = Pattern("""(?<![\w*])(?=[\dX* -]*[X*])(?:[\dX*]{4}[ -]?){3}(\d{4})(?!\w)""")
    // Some layouts print a summary column to the left of the payments.
    private val cardStart = Pattern("""(?:^|\s{2,})(?:\d{1,4}[ .)]+)?$DATE""", ignoreCase = false)
    private val cardLeading = Pattern("""^[\s|]*(?:$DATE)?[\s|]*(?:\d{1,2}:\d{2}(?::\d{2})?(?:\s*[AP]M)?)?[\s|]*""")
    private val datePattern = Pattern(DATE, ignoreCase = false)
    private val rewardPoints = Pattern("""reward\s*point""")
    private val serial = Pattern("""^\d{8,}\s+""", ignoreCase = false)
    private val foreignAmount = Pattern("""\s+(?:[A-Z]{3}\s*)?$PLAIN_NUMBER(?:\s*[A-Z]{3})?$""", ignoreCase = false)
    private val points = Pattern("""\s+[+-]?\s?\d{1,6}$""", ignoreCase = false)
    private val country = Pattern("""\s+(?:IN|IND)$""", ignoreCase = false)
    private val cardPayment = Pattern("""\bPAYMENT\b|\bAUTO ?(?:DEBIT|PAY)\b|\bBBPS\b|\b(?:NEFT|IMPS|RTGS|NACH)\b""")
    private val notCardPayment = Pattern("""\b(?:REFUND|REVERSAL|REVERSED|CASHBACK|REWARD)""")

    private data class CardRow(val day: LocalDate, val credit: Boolean, val amount: Long, val text: String, val card: String?)

    private fun cardRows(text: String): List<CardRow> {
        val hasPoints = rewardPoints.found(text)
        val rows = mutableListOf<CardRow>()
        var day: LocalDate? = null
        var parts = mutableListOf<String>()
        var card: String? = null
        for (line in text.split(lineEnd)) {
            cardNumber.first(line)?.let { card = it[1] }
            val match = cardStart.first(line)
            val found = match?.let(::day)
            if (found != null) {
                day = found
                parts = mutableListOf(cardLeading.removed(line.substring(match.end)))
            } else if (day != null && line.isNotBlank()) parts += line
            val current = day ?: continue
            val joined = SmsReader.joined(parts.joinToString(" "))
            val amount = lastAmount.first(joined)
            if (amount != null) {
                val description = cardText(joined.substring(0, amount.start), hasPoints)
                val value = number(amount[2]!!)
                // A second date means a loan or offer table, not a payment.
                if (twoLetters.found(description) && !datePattern.found(description) && value != 0L) {
                    rows += CardRow(current, amount[3]?.uppercase()?.startsWith("C") == true || amount[1] != null, value, description, card)
                }
            }
            if (amount != null || parts.size >= 4) {
                day = null
                parts = mutableListOf()
            }
        }
        val only = cardNumber.all(text).map { it[1]!! }.toSet().singleOrNull() ?: return rows
        return rows.map { it.copy(card = only) }
    }

    private fun cardText(text: String, hasPoints: Boolean): String {
        // Foreign amount, then reward points, sit between the description and the amount.
        val plain = foreignAmount.removed(serial.removed(text.trim { it in " |" }))
        return country.removed(if (hasPoints) points.removed(plain) else plain).trim { it in " |-+" }
    }

    private fun addsUp(rows: List<CardRow>, text: String): Boolean {
        if (rows.isEmpty()) return false
        val counts = HashMap<Long, Int>()
        for (match in printedAmount.all(text)) counts.merge(number(match[1]!!), 1, Int::plus)
        for (row in rows) counts.merge(row.amount, -1, Int::plus)
        val printed = counts.filterValues { it > 0 }.keys
        val debits = rows.filter { !it.credit }.sumOf { it.amount }
        val credits = rows.filter { it.credit }.sumOf { it.amount }
        if ((debits == 0L || debits in printed) && (credits == 0L || credits in printed)) return true
        // Previous balance + spending - payments = total due.
        return printed.any { it + debits - credits in printed }
    }

    private fun card(texts: List<String>): Statement {
        class Version(val rows: List<CardRow>, val verified: Boolean, val text: String)
        val best = texts.map { text -> cardRows(text).let { Version(it, addsUp(it, text), text) } }.maxWith(compareBy<Version> { it.verified }.thenBy { it.rows.size })
        val rows = best.rows
        if (rows.isEmpty()) throw StatementException(StatementProblem.CARD_LAYOUT)
        if (rows.size > MAX_ROWS) throw StatementException(StatementProblem.TOO_LARGE)
        val keys = Keys()
        val read = rows.map { row ->
            val name = row.text.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }
            val key = keys.next("card|${row.card.orEmpty()}|${row.day}|${if (row.credit) "CREDIT" else "DEBIT"}|${row.amount}|$name")
            val category = if (row.credit && cardPayment.found(row.text) && !notCardPayment.found(row.text)) "CARD_BILL_PAYMENT"
            // A fee that mentions the card is spending, not a bill payment.
            else Categorizer.category(row.text, "", "CREDIT_CARD", row.credit).takeIf { it != "CARD_BILL_PAYMENT" } ?: Book.NONE
            Statement.Row(key, ReadPayment(row.amount, row.credit, row.text.take(100), startOf(row.day), "DATE_ONLY", "CREDIT_CARD", category, null, null, row.card, best.verified))
        }
        val days = rows.map { it.day }
        return Statement(true, best.verified, bankName(best.text), rows.map { it.card }.toSet().singleOrNull(), days.min(), days.max(), read, emptyList())
    }
}
