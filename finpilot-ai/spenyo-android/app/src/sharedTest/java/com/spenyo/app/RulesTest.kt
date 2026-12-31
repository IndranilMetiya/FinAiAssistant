package com.spenyo.app

import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.YearMonth
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs on this computer and on a phone, because their regular expressions differ. */
class RulesTest {
    private val ref = "634512345678"
    private fun at(text: String) = OffsetDateTime.parse("$text+05:30").toEpochSecond()
    private fun upi(store: String, amount: String = "60.00", ref: String, day: String = "10-12-26") = "Sent Rs.$amount from Kotak Bank AC X1234 to $store on $day.UPI Ref $ref. Not you, visit example"
    private fun resource(name: String) = checkNotNull(javaClass.classLoader!!.getResourceAsStream(name)) { name }.reader().use { it.readText() }
    /** Changes the book like the app does. */
    private class Shelved(var book: Book = Book()) {
        fun <T> edit(change: BookEditor.() -> T): T = BookEditor(book).let { editor -> editor.change().also { book = editor.result() } }
    }

    @Serializable
    private class Expected(val amount: String, val credit: Boolean, val merchant: String, val date: Long, val timeSource: String, val method: String, val category: String,
                           val upiId: String?, val reference: String?, val last4: String?, val certain: Boolean)
    @Serializable
    private class Example(val body: String, val sender: String?, val received: Long?, val expected: Expected?)

    /** Every invented message in examples.json gives the same answer as the Python rules. */
    @Test fun readsLikeTheServer() {
        val examples = Json.decodeFromString<List<Example>>(resource("examples.json"))
        assertTrue(examples.count { it.expected != null } > 100)
        for (item in examples) {
            val read = try { SmsReader.read(item.body, item.sender, item.received) } catch (_: Rejected) { null }
            val wanted = item.expected?.let { ReadPayment(parseAmount(it.amount)!!, it.credit, it.merchant, it.date, it.timeSource, it.method, it.category, it.upiId, it.reference, it.last4, it.certain) }
            assertEquals(item.body, wanted, read)
        }
    }

    @Serializable
    private class Row(val amount: String, val credit: Boolean, val merchant: String, val day: String, val method: String, val category: String, val upiId: String?, val reference: String?, val last4: String?)
    @Serializable
    private class Unread(val day: String, val text: String)
    @Serializable
    private class Read(val card: Boolean, val verified: Boolean, val bank: String?, val last4: String?, val from: String, val to: String, val rows: List<Row>, val unread: List<Unread>)
    @Serializable
    private class StatementExample(val texts: List<String>, val status: String, val expected: Read?)

    /** Every invented statement in statements.json gives the same answer as the Python rules. */
    @Test fun readsStatementsLikeTheServer() {
        val examples = Json.decodeFromString<List<StatementExample>>(resource("statements.json"))
        assertTrue(examples.count { it.expected != null } > 50)
        for (item in examples) {
            val text = item.texts.joinToString("\n=====\n")
            val read = try { StatementReader.parse(item.texts) } catch (_: StatementException) { null }
            val wanted = item.expected
            if (read == null || wanted == null) { assertEquals(text, wanted == null, read == null); continue }
            assertEquals(text, listOf(wanted.card, wanted.verified, wanted.bank, wanted.last4, wanted.from, wanted.to), listOf(read.card, read.verified, read.bank, read.last4, "${read.from}", "${read.to}"))
            assertEquals(text, wanted.unread.map { it.day to it.text }, read.unread.map { "${it.day}" to it.text })
            assertEquals(text, wanted.rows.map {
                ReadPayment(parseAmount(it.amount)!!, it.credit, it.merchant, startOf(LocalDate.parse(it.day)), "DATE_ONLY", it.method, it.category, it.upiId, it.reference, it.last4, wanted.verified)
            }, read.rows.map { it.payment })
            assertEquals(text, read.rows.size, read.rows.map { it.key }.toSet().size)
        }
    }

    private val sbi = """
        State Bank of India
        Account Number : 00000031234561234
        Balance as on 1 Dec 2026 : 10,000.00
        Txn Date  Value Date  Description  Debit  Credit  Balance
        10 Dec 2026  10 Dec 2026  WDL TFR UPI/DR/634512345678/SHITALA/SBIN/s@okaxis/x  60.00  9,940.00
        10 Dec 2026  10 Dec 2026  WDL TFR UPI/DR/634512345679/CITY STORE/SBIN/c@okaxis/x  60.00  9,880.00
        12 Dec 2026  12 Dec 2026  DEP TFR NEFT*HDFC0000001*N123456789*ACME LTD  50,000.00  59,880.00
    """.trimIndent()

    @Test fun statementAndMessagesAreOnePayment() {
        val statement = StatementReader.parse(listOf(sbi))
        val shelf = Shelved()
        shelf.edit { add(upi("SHITALA", ref = ref), received = at("2026-12-10T12:31:00")) }
        // The message knew the first payment. The second has the same day and amount but another reference.
        assertEquals(Imported(review = 2, known = 1), shelf.edit { add(statement) })
        assertEquals(listOf("SMS and statement", "Statement", "Statement"), shelf.book.payments.map { it.source })
        assertEquals("the time of the message stays", "MESSAGE_RECEIVED", shelf.book.payments[0].timeSource)
        assertEquals("reading it again adds nothing", Imported(known = 3), shelf.edit { add(statement) })
        // A message that comes after the statement, without a reference.
        assertEquals(Added.LINKED, shelf.edit { add("Your A/c XX1234 is credited with Rs.50,000 on 12-12-26 from ACME LTD.", received = at("2026-12-12T10:00:00")) })
        // A rejected or deleted payment does not come back.
        val id = shelf.book.waiting.first { it.merchant == "CITY STORE" }.id
        shelf.edit { approve(id) }
        shelf.edit { delete(id) }
        assertEquals(Imported(known = 3), shelf.edit { add(statement) })
        assertEquals(shelf.book, Book.decode(shelf.book.encoded()))
        // Added by hand has no account, so the user decides.
        val other = Shelved()
        other.edit { addByHand(PaymentEdit("Salary", 50000_00, "OTHER", at("2026-12-12T09:00:00"), true, "BANK_TRANSFER")) }
        assertEquals(Imported(review = 2, possibleDuplicates = 1), other.edit { add(statement) })
    }

    @Test fun onlyCheckedStatementsSkipReview() {
        val known = Shelved().apply { edit { addByHand(PaymentEdit("SWIGGY BANGALORE", 5_00, "FOOD_AND_DINING", at("2026-10-01T00:00:00"), false, "CARD")) } }.book
        fun card(total: String) = StatementReader.parse(listOf("ICICI Bank Credit Card\n4315XXXXXXXX1002\nTotal Amount Due $total\n12/11/2026  SWIGGY BANGALORE IN  450.00\n16/11/2026  PAYMENT RECEIVED  900.00 CR\nPayments 900.00\n"))
        val shelf = Shelved(known)
        assertEquals(Imported(review = 1, approved = 1), shelf.edit { add(card("450.00")) })
        assertEquals(listOf("CARD_BILL_PAYMENT"), shelf.book.waiting.map { it.category })
        assertEquals("the totals do not agree", Imported(review = 2), Shelved(known).edit { add(card("451.00")) })
    }

    @Test fun longStatementIsQuick() {
        var balance = 1_000_000
        val text = StringBuilder("State Bank of India\nAccount Number : 00000031234561234\nOpening Balance 10,000.00\n")
        for (index in 0 until 1900) {
            val amount = 100 + index % 97
            balance -= amount
            text.append("%02d/%02d/2025  WDL TFR UPI/DR/%012d/SHOP %d/SBIN/s@okaxis/x  %d.%02d  %d.%02d\n".format(
                java.util.Locale.ENGLISH, 1 + index % 1900 / 150, 1 + index / 160, 634500000000 + index, index % 40, amount / 100, amount % 100, balance / 100, balance % 100))
        }
        val start = System.nanoTime()
        val shelf = Shelved()
        assertEquals(1900, shelf.edit { add(StatementReader.parse(listOf(text.toString()))) }.review)
        val took = (System.nanoTime() - start) / 1_000_000
        println("LONG STATEMENT $took ms")
        assertTrue("$took ms", took < 20_000)
    }

    @Test fun otpsAndPersonalMessagesAreIgnored() {
        assertTrue(BankMessage.accepts("Rs 90 paid to METRO. Don’t share your OTP with anyone.", "VM-HDFCBK"))
        assertFalse(BankMessage.accepts("123456 is your OTP for a transaction of Rs.500 at AMAZON"))
        assertFalse(BankMessage.accepts("I paid Rs 500 to the plumber", "+919876543210"))
        assertFalse(BankMessage.accepts("Your parcel arrives today", "AD-AMAZON"))
    }

    @Test fun oneMessageIsAddedOnce() {
        val shelf = Shelved()
        val now = at("2026-12-10T12:31:00")
        val text = upi("SHITALA", ref = ref)
        assertEquals(Added.REVIEW, shelf.edit { add(text, received = now) })
        assertEquals(Added.ALREADY_ADDED, shelf.edit { add(text, received = now) })
        assertEquals(Added.ALREADY_ADDED, shelf.edit { add("$text ", received = null) })
        // Another message with the same bank reference.
        assertEquals(Added.LINKED, shelf.edit { add("Rs.60.00 debited from A/c XX1234 on 10-12-26 to SHITALA STORE. UPI Ref $ref", received = now) })
        assertEquals(1, shelf.book.waiting.size)
        // A rejected or deleted payment does not come back.
        shelf.edit { reject(shelf.book.waiting[0].id) }
        assertEquals(Added.ALREADY_ADDED, shelf.edit { add(text, received = null) })
        assertEquals(0, shelf.book.waiting.size)
    }

    @Test fun inboxIsReadOnce() {
        val day = LocalDate.now(IST).minusDays(1)
        val at = startOf(day) * 1000 + 10 * 3600_000L
        val date = "%02d-%02d-%04d".format(day.dayOfMonth, day.monthValue, day.year)
        fun text(amount: Int, store: String) = "INR $amount.00 spent on ICICI Bank Card XX1234 on $date at $store."
        val messages = listOf(
            Sms("VM-ICICIB", text(450, "SWIGGY"), at), Sms("+919876543210", text(300, "FAKE SHOP"), at + 1), Sms(null, text(301, "FAKE SHOP"), at + 2),
            Sms("VM-ICICIB", "Your OTP is 123456 for Rs 500 transaction", at + 3), Sms("VM-ICICIB", "Rs 500 credited offer! Shop now", at + 4),
        )
        // Pasting the message first and then reading the inbox must not add it twice.
        val pasted = BookEditor(Book()).let { it.add(text(450, "SWIGGY"), received = null); it.result() }
        for (start in listOf(Book(), pasted)) {
            val first = BookEditor(start)
            val added = first.add(messages)
            assertEquals(if (start == pasted) Imported(known = 1) else Imported(review = 1), added)
            assertEquals(1, first.result().payments.size)
            val again = BookEditor(first.result())
            assertEquals(Imported(known = 1), again.add(messages))
            assertEquals(first.result(), again.result())
        }
    }

    @Test fun backupMayTakeThePlaceOfUntouchedPayments() {
        assertTrue(Book().untouched)
        val fresh = BookEditor(Book()).let { it.add(upi("METRO", ref = ref), received = null); it.result() }
        assertEquals(1, fresh.waiting.size)
        assertTrue(fresh.untouched)
        fun after(change: BookEditor.() -> Unit) = BookEditor(fresh).let { it.change(); it.result() }.untouched
        val id = fresh.waiting[0].id
        assertFalse(after { approve(id) })
        assertFalse(after { reject(id) })
        assertFalse(after { editWaiting(id, PaymentEdit("METRO", 60_00, "TRAVEL", fresh.waiting[0].at, false, "UPI")) })
        assertFalse(after { addByHand(PaymentEdit("Shop", 60_00, "GROCERIES", 1_796_841_000, false, "CASH")) })
    }

    @Test fun sbiWritesNoCurrency() {
        val at = startOf(LocalDate.of(2026, 12, 30)) * 1000 + 10 * 3600_000L
        val editor = BookEditor(Book())
        val added = editor.add(listOf(
            Sms("VM-SBIUPI", "Dear UPI user A/C X4321 debited by 540.00 on date 30Dec26 trf to IRCTC Refno 412345678901. -SBI", at),
            Sms("VM-SBIUPI", "Your SBI Life premium goes down by 540", at + 1),
        ))
        assertEquals(Imported(review = 1), added)
        val row = editor.result().payments.single()
        assertEquals(listOf<Any?>("IRCTC", 540_00L, false, "4321", "412345678901"), listOf(row.merchant, row.amount, row.credit, row.last4, row.reference))
    }

    @Test fun possibleDuplicate() {
        val shelf = Shelved()
        shelf.edit { addByHand(PaymentEdit("Shitala", 60_00, "GROCERIES", at("2026-12-10T09:00:00"), false, "UPI")) }
        assertEquals(Added.POSSIBLE_DUPLICATE, shelf.edit { add(upi("SHITALA", ref = ref), received = null) })
        val other = Shelved(shelf.book)
        val id = shelf.book.waiting[0].id
        assertThrows(Problem::class.java) { shelf.edit { approve(id) } }
        shelf.edit { merge(id) }
        assertEquals(1, shelf.book.payments.size)
        assertEquals(ref, shelf.book.payments[0].reference)
        assertEquals(Added.ALREADY_ADDED, shelf.edit { add(upi("SHITALA", ref = ref), received = null) })
        other.edit { keepSeparate(id) }
        other.edit { approve(id) }
        assertEquals(120_00, Totals(other.book.approved).expenses)
        // The one added by hand has no reference, so it may still be this one.
        assertEquals(Added.POSSIBLE_DUPLICATE, other.edit { add(upi("SHITALA", ref = "634512345679"), received = null) })
    }

    @Test fun knownStoresSkipReview() {
        val shelf = Shelved()
        fun add(amount: String, ref: String, day: String = "10-12-26") = shelf.edit { add(upi("CITY STORE", amount, ref, day), received = null) }
        assertEquals(Added.REVIEW, add("60.00", "634512345601"))
        assertEquals(Added.REVIEW, add("70.00", "634512345602"))
        val first = shelf.book.waiting.last()
        shelf.edit { editWaiting(first.id, PaymentEdit(first.merchant, first.amount, "GROCERIES", first.at, false, first.method)) }
        assertEquals("the other waiting payment takes the category", setOf("GROCERIES"), shelf.book.waiting.map { it.category }.toSet())
        assertEquals(Added.APPROVED, add("80.00", "634512345603", "11-12-26"))
        assertEquals("over the limit", Added.REVIEW, add("2,000.50", "634512345604", "11-12-26"))
        shelf.book = shelf.book.copy(approveKnownStores = false)
        assertEquals(Added.REVIEW, add("90.00", "634512345605", "12-12-26"))
        // Moving it back keeps it out of the totals.
        val automatic = shelf.book.approved.single()
        assertTrue(automatic.automatic)
        shelf.edit { returnToReview(automatic.id) }
        assertTrue(shelf.book.approved.isEmpty())
    }

    @Test fun approveAllLeavesPossibleDuplicates() {
        val shelf = Shelved()
        shelf.edit { addByHand(PaymentEdit("Shitala", 60_00, "GROCERIES", at("2026-12-10T09:00:00"), false, "UPI")) }
        shelf.edit { add(upi("SHITALA", ref = ref), received = null) }
        shelf.edit { add(upi("Swiggy", "75.00", "634512345601"), received = null) }
        shelf.edit { add(upi("CITY STORE", "80.00", "634512345602"), received = null) }
        val shown = shelf.book.waiting.map { it.id }.toSet()
        shelf.edit { add(upi("LATE STORE", "85.00", "634512345603"), received = null) }
        shelf.edit { approveAll(shown) }
        assertEquals("only what the user saw", listOf("LATE STORE", "SHITALA"), shelf.book.waiting.map { it.merchant })
        assertEquals(215_00, Totals(shelf.book.approved).expenses)
        // Nobody chose Swiggy's category, so its next payment is still reviewed.
        assertEquals(Added.REVIEW, shelf.edit { add(upi("Swiggy", "95.00", "634512345604", "12-12-26"), received = null) })
    }

    @Test fun commonStoresOnlySuggestACategory() {
        val shelf = Shelved()
        fun add(store: String, ref: String) = shelf.edit { add(upi(store, "85.00", ref), received = null) } to shelf.book.payments.last().category
        assertEquals(Added.REVIEW to "FOOD_AND_DINING", add("Domino's Pizza", "634512345601"))
        assertEquals("AMAZON PRIME is not AMAZON", "ENTERTAINMENT", CommonStores.category("Amazon Prime"))
        assertEquals("SHOPPING", CommonStores.category("AMAZON RETAIL"))
        assertNull(CommonStores.category("JIOVANNI ROSSI"))
        // What the user chooses always wins.
        val row = shelf.book.waiting[0]
        shelf.edit { editWaiting(row.id, PaymentEdit(row.merchant, row.amount, "ENTERTAINMENT", row.at, false, row.method)) }
        assertEquals(Added.APPROVED to "ENTERTAINMENT", shelf.edit { add(upi("Domino's Pizza", "95.00", "634512345602", "12-12-26"), received = null) } to shelf.book.payments.last().category)
        // Money from a company with a store's name is not a refund by itself.
        shelf.edit { add("Your A/c XX1234 is credited with Rs.50,000 on 11-12-26 from CROMA. UPI Ref 634512345603", received = null) }
        assertEquals(Book.NONE, shelf.book.payments.last().category)
    }

    @Test fun transfersAreRememberedBothWays() {
        val shelf = Shelved()
        shelf.edit { add(upi("KUNAL P", ref = "634512345601"), received = null) }
        val row = shelf.book.waiting[0]
        shelf.edit { editWaiting(row.id, PaymentEdit(row.merchant, row.amount, "TRANSFER", row.at, false, row.method)) }
        shelf.edit { approve(row.id) }
        assertEquals(Added.REVIEW, shelf.edit { add("Your A/c XX1234 is credited with Rs.500 on 11-12-26 from KUNAL P. UPI Ref 634512345602", received = null) })
        assertEquals("TRANSFER", shelf.book.waiting[0].category)
        assertEquals("transfers are always reviewed", Added.REVIEW, shelf.edit { add(upi("KUNAL P", "75.00", "634512345603", "12-12-26"), received = null) })
    }

    @Test fun totalsFollowTheWebsite() {
        var id = 0
        fun row(rupees: Int, category: String, credit: Boolean = false, store: String = "A", date: String = "2026-12-10T10:00:00") =
            Payment(++id, store, rupees * 100L, credit, at(date), "BANK_REPORTED", category, "UPI", Payment.Status.APPROVED)
        val rows = listOf(
            row(1000, "GROCERIES"), row(200, "GROCERIES", true, "a"), row(50, "UNCATEGORIZED", store = "B"), row(5000, "UNCATEGORIZED", true), row(30, "OTHER", true),
            row(300, "TRANSFER"), row(100, "TRANSFER", true), row(2000, "INVESTMENT_PURCHASE"), row(700, "CARD_BILL_PAYMENT"), row(700, "CARD_BILL_PAYMENT", true),
        )
        val sum = Totals(rows)
        assertEquals(listOf(5130_00L, 850_00L, 200_00L, 2000_00L, 100_00L, 300_00L, 700_00L), listOf(sum.credits, sum.expenses, sum.refunds, sum.investments, sum.transfersIn, sum.transfersOut, sum.cardBills))
        assertEquals((5130 - 3150) * 100L, sum.net)
        assertEquals(listOf(CategoryTotal("GROCERIES", 800_00), CategoryTotal("UNCATEGORIZED", 50_00)), sum.categories)
        assertEquals(listOf(MerchantTotal("A", 800_00, 2), MerchantTotal("B", 50_00, 1)), sum.merchants)
        // Midnight in India decides the month.
        val trend = Totals.trend(listOf(row(10, "FUEL", date = "2026-10-31T23:59:59"), row(20, "FUEL", date = "2026-12-01T00:00:00")), YearMonth.of(2026, 10), YearMonth.of(2026, 12))
        assertEquals(listOf(10_00L, 0L, 20_00L), trend.map { it.expenses })
    }

    @Test fun amountsAreShownLikeTheWebsite() {
        assertEquals(listOf("₹12,34,567.50", "₹500", "−₹1,000.05", "₹0"), listOf(123456750L, 50000L, -100005L, 0L).map(::money))
        assertEquals(listOf("₹12.5L", "₹1k", "₹999", "₹1.2Cr"), listOf(125000000L, 100000L, 99900L, 1200000000L).map(::shortMoney))
        assertEquals(listOf(25050L, 25000L, null, null, null), listOf("250.50", " 250 ", "0", "1,000", "2.505").map(::parseAmount))
        assertEquals(listOf("250.50", "250"), listOf(25050L, 25000L).map(::plainAmount))
        assertEquals(listOf(200000L, 100L, 1L), listOf(123456L, 99L, 0L).map(::chartTop))
        assertEquals(at("2026-12-01T09:30:00"), onDay(at("2026-12-10T09:30:00"), LocalDate.of(2026, 12, 1)))
    }

    @Test fun nothingIsLostWhenTheFileCannotBeRead() {
        val folder = java.io.File.createTempFile("spenyo", "").apply { delete(); mkdir() }
        try {
            val shelf = Shelf(java.io.File(folder, "spenyo.json"))
            assertEquals(Book(), shelf.load())
            val book = Shelved().apply { edit { add(upi("CITY STORE", "1,234.10", ref), received = null) }; edit { approve(book.waiting[0].id) } }.book
            shelf.save(book)
            assertEquals(book, shelf.load())
            assertEquals(1234_10L, shelf.load().approved[0].amount)
            assertFalse("the message text is not kept", shelf.file.readText().contains("Kotak"))
            for (bad in listOf("not a backup", "", """{"format":99}""", """{"format":1,"payments":[{"id":1}]}""", shelf.file.readText().dropLast(20))) {
                shelf.file.writeText(bad)
                assertNotNull(assertThrows(Problem::class.java) { shelf.load() }.message)
                assertEquals(bad, shelf.file.readText())
            }
            assertEquals("no half-written file stays behind", listOf("spenyo.json"), folder.list()!!.toList())
        } finally { folder.deleteRecursively() }
    }
}
