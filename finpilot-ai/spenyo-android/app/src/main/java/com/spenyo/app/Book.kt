package com.spenyo.app

import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** One payment. Rejected ones are kept so that the same message or statement row is not added again. */
@Serializable
data class Payment(
    val id: Int,
    val merchant: String,
    val amount: Long,
    val credit: Boolean,
    val at: Long,
    /** BANK_REPORTED, MESSAGE_RECEIVED, DATE_ONLY or USER_ENTERED. */
    val timeSource: String,
    val category: String,
    val method: String,
    val status: Status,
    val upiId: String? = null,
    val reference: String? = null,
    val last4: String? = null,
    /** Fingerprints of the messages and statement rows about this payment. The text itself is not kept. */
    val messages: List<String> = emptyList(),
    val references: List<String> = emptyList(),
    /** Another payment that may be the same one. */
    val duplicateOf: Int? = null,
    val automatic: Boolean = false,
    /** The user chose the category of this very payment. */
    val categoryConfirmed: Boolean = false,
) {
    enum class Status { WAITING, APPROVED, REJECTED }

    val dateOnly get() = timeSource == "DATE_ONLY"
    /** Read from a message or a statement, not added by hand. */
    val fromBank get() = messages.isNotEmpty()
    val onStatement get() = messages.any { it.startsWith(STATEMENT) }
    val fromSms get() = messages.any { !it.startsWith(STATEMENT) }
    val source get() = if (!fromBank) "Added by hand" else if (!onStatement) "SMS" else if (fromSms) "SMS and statement" else "Statement"
    val details get() = listOfNotNull(upiId?.let { "UPI $it" }, reference?.let { "Ref $it" }, last4?.let { "Account ending $it" }).joinToString(" · ")

    companion object { const val STATEMENT = "stmt-" }
}

data class PaymentEdit(val merchant: String, val amount: Long, val category: String, val at: Long, val credit: Boolean, val method: String)

/** Something the user can be told. */
class Problem(override val message: String) : Exception(message)

enum class Added { REVIEW, APPROVED, POSSIBLE_DUPLICATE, LINKED, ALREADY_ADDED }

data class Imported(val review: Int = 0, val approved: Int = 0, val possibleDuplicates: Int = 0, val known: Int = 0) {
    val waiting get() = review + possibleDuplicates
}

/** Everything Spenyo keeps. It never changes: [BookEditor] makes the next one. */
@Serializable
data class Book(
    val format: Int = FORMAT,
    val payments: List<Payment> = emptyList(),
    /** The category chosen for a store, a person or a UPI ID. */
    val stores: Map<String, String> = emptyMap(),
    val nextId: Int = 1,
    /** Approve payments to stores the user already reviewed, up to the limit in paise. */
    val approveKnownStores: Boolean = true,
    val approvalLimit: Long = 2000_00,
) {
    val waiting: List<Payment> get() = payments.filter { it.status == Payment.Status.WAITING }.sortedWith(NEWEST_FIRST)
    val approved: List<Payment> get() = payments.filter { it.status == Payment.Status.APPROVED }.sortedWith(NEWEST_FIRST)

    fun duplicate(row: Payment): Payment? = row.duplicateOf?.let { id -> payments.firstOrNull { it.id == id && it.status != Payment.Status.REJECTED } }

    /** Holds only what bank SMS brought and the user has not worked on, so a backup may take its place. The messages can be read again. */
    val untouched get() = stores.isEmpty() && payments.all { it.status == Payment.Status.WAITING && it.fromSms && !it.onStatement && !it.categoryConfirmed }

    fun encoded(): String = JSON.encodeToString(serializer(), this)

    companion object {
        const val FORMAT = 1
        const val NONE = "UNCATEGORIZED"
        val EXPENSES = setOf(
            "GROCERIES", "FOOD_AND_DINING", "SHOPPING", "FUEL", "TRANSPORT", "TRAVEL", "ENTERTAINMENT", "UTILITIES", "HEALTHCARE", "ELECTRONICS", "EDUCATION", "PERSONAL_CARE", "OTHER",
        )
        private val NEWEST_FIRST = compareByDescending<Payment> { it.at }.thenByDescending { it.id }
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        @Serializable
        private class Format(val format: Int)

        fun decode(text: String): Book {
            val format = try { JSON.decodeFromString(Format.serializer(), text).format } catch (_: IllegalArgumentException) { throw Problem("This is not a Spenyo backup.") }
            if (format > FORMAT) throw Problem("This was saved by a newer version of Spenyo. Update the app first.")
            val book = try { JSON.decodeFromString(serializer(), text) } catch (_: SerializationException) { null }
            if (book == null || book.payments.map { it.id }.toSet().size != book.payments.size || book.payments.any { it.amount <= 0 || it.id >= book.nextId }) throw Problem("This Spenyo file is damaged.")
            return book
        }

        /** The name of a store without signs, or null when it does not identify one. */
        fun key(merchant: String): String? {
            if ("@" in merchant || "**" in merchant) return null
            val plain = buildString {
                merchant.uppercase().codePoints().forEach { if (Character.isAlphabetic(it) || Character.getType(it).toByte() in KEPT) appendCodePoint(it) else append(' ') }
            }
            return SmsReader.joined(plain).takeUnless { it.length < 2 || it in NAMELESS || it.none(Char::isLetter) }
        }
        private val KEPT = setOf(Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER, Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK)
        private val NAMELESS = setOf("UNKNOWN", "UNKNOWN MERCHANT", "NA", "N A", "OTHER")

        // A UPI ID belongs to one payee. A name can be shared by unrelated shops.
        fun upiKey(id: String) = "UPI:" + id.lowercase()
        fun storeKey(row: Payment) = row.upiId?.let(::upiKey) ?: key(row.merchant)
    }
}

/** The server's rules for duplicates and known stores. A failed change leaves the original book as it was. */
class BookEditor(private val original: Book) {
    private val payments = original.payments.toMutableList()
    private val stores = original.stores.toMutableMap()
    private var nextId = original.nextId

    fun result() = original.copy(payments = payments.toList(), stores = stores.toMap(), nextId = nextId)

    // Messages and statements

    /** Received is null for pasted text, because its arrival time is unknown. */
    fun add(body: String, sender: String? = null, received: Long?, now: Long = now()): Added {
        val text = sha256(SmsReader.joined(body))
        val event = text + "|" + (received?.let { "${it / 60}" } ?: "")
        if (payments.any { row -> row.messages.any { if (received == null) it.startsWith(text) else it == event } }) return Added.ALREADY_ADDED
        // The user pasted this message before the app read it from the inbox. Now its time is known.
        val pasted = payments.indexOfFirst { "$text|" in it.messages }
        if (pasted >= 0) {
            payments[pasted] = payments[pasted].let { row -> row.copy(messages = row.messages.map { if (it == "$text|") event else it }) }
            return Added.ALREADY_ADDED
        }
        return place(SmsReader.read(body, sender, received, now), event, true)
    }

    /** Adds what came in by SMS. Messages that cannot be read with certainty are left out. */
    fun add(messages: List<Sms>): Imported = imported(messages.filter { it.fromBank }.mapNotNull {
        try { add(it.body, it.sender, it.at / 1000) } catch (_: Rejected) { null }
    })

    /** Adds the payments of a statement. Reading it again, or an overlapping one, adds nothing twice. */
    fun add(statement: Statement): Imported {
        val known = payments.flatMap { it.messages }.toSet()
        val results = statement.rows.map { row ->
            val event = Payment.STATEMENT + row.key
            if (event in known) Added.ALREADY_ADDED else place(row.payment, event, statement.verified)
        }
        return imported(results)
    }

    private fun imported(results: List<Added>): Imported {
        fun count(vararg kinds: Added) = results.count { it in kinds }
        return Imported(count(Added.REVIEW), count(Added.APPROVED), count(Added.POSSIBLE_DUPLICATE), count(Added.LINKED, Added.ALREADY_ADDED))
    }

    private fun place(read: ReadPayment, event: String, trusted: Boolean): Added {
        val (match, certain) = find(read, event.startsWith(Payment.STATEMENT))
        if (match != null && certain) {
            payments[match] = filled(payments[match].copy(messages = payments[match].messages + event), read.upiId, read.reference, read.last4)
            return Added.LINKED
        }
        val learned = learnedCategory(read)
        val category = learned ?: read.category.takeIf { it != Book.NONE || read.credit } ?: CommonStores.category(read.merchant) ?: read.category
        // A store the user already reviewed needs no second review for an ordinary amount.
        // Transfers, card bills and investments are remembered but still reviewed.
        val known = trusted && original.approveKnownStores && !read.credit && read.amount <= original.approvalLimit && read.amountCertain && learned != null && category in Book.EXPENSES &&
            stores[read.upiId?.let(Book::upiKey) ?: Book.key(read.merchant)] != null && match == null &&
            payments.none { !it.credit && it.amount == read.amount && Math.abs(it.at - read.at) <= 300 }
        payments += Payment(
            nextId++, read.merchant, read.amount, read.credit, read.at, read.timeSource, category, read.method, if (known) Payment.Status.APPROVED else Payment.Status.WAITING,
            read.upiId, read.reference, read.last4, listOf(event), listOfNotNull(read.reference), match?.let { payments[it].id }, known,
        )
        return if (known) Added.APPROVED else if (match != null) Added.POSSIBLE_DUPLICATE else Added.REVIEW
    }

    /** The payment this message or statement row is about, and whether that is certain. */
    private fun find(new: ReadPayment, onStatement: Boolean): Pair<Int?, Boolean> {
        fun sameSource(old: Payment) = if (onStatement) old.onStatement else old.fromSms
        // Two rows of a statement are never the same payment.
        val near = payments.indices.filter {
            val old = payments[it]
            old.amount == new.amount && old.credit == new.credit && Math.abs(old.at - new.at) <= 3 * 86400 && !(onStatement && old.onStatement)
        }
        fun closest(rows: List<Int>) = rows.minWithOrNull(compareBy<Int> { sameSource(payments[it]) }.thenBy { Math.abs(payments[it].at - new.at) })
        if (new.reference != null) {
            val same = near.filter { new.reference in payments[it].references }
            (same.firstOrNull { payments[it].status != Payment.Status.REJECTED } ?: same.firstOrNull())?.let { return it to true }
        }
        val open = near.filter { payments[it].status != Payment.Status.REJECTED && !differentReferences(payments[it], new) }
        // A statement lists every payment of its account once, so a message for that account with the same day and amount is one of its rows.
        val listed = open.filter {
            val old = payments[it]
            !sameSource(old) && (onStatement || old.onStatement) && sameAccount(old, new) == true && dayOf(old.at) == dayOf(new.at)
        }
        closest(listed)?.let { return it to true }
        return closest(open.filter { mayBeSame(payments[it], new, onStatement, sameSource(payments[it])) }) to false
    }

    /** Two different 12-digit UPI or IMPS references are two different payments. */
    private fun differentReferences(old: Payment, new: ReadPayment): Boolean {
        fun bank(value: String) = value.length == 12 && value.all(Char::isDigit)
        val reference = new.reference?.takeIf(::bank) ?: return false
        return reference !in old.references && old.references.any(::bank)
    }

    /** Null when one of them does not name an account. Some messages print only the last three digits. */
    private fun sameAccount(old: Payment, new: ReadPayment): Boolean? {
        val a = old.last4 ?: return null
        val b = new.last4 ?: return null
        return a.endsWith(b) || b.endsWith(a)
    }

    private fun mayBeSame(old: Payment, new: ReadPayment, onStatement: Boolean, sameSource: Boolean): Boolean {
        val account = sameAccount(old, new)
        if (account == false) return false
        // A bank rarely repeats a message, so ask only when nearly everything agrees.
        if (sameSource) return Book.key(new.merchant)?.let { it == Book.key(old.merchant) } == true && Math.abs(old.at - new.at) <= 600
        val days = Math.abs(ChronoUnit.DAYS.between(dayOf(old.at), dayOf(new.at)))
        // A card statement can show the day after the message, so ask instead of adding it twice.
        return days == 0L || (days == 1L && new.method == "CREDIT_CARD" && account == true && (onStatement || old.onStatement))
    }

    private fun filled(row: Payment, upiId: String?, reference: String?, last4: String?) = row.copy(
        upiId = row.upiId ?: upiId, reference = row.reference ?: reference, last4 = row.last4 ?: last4,
        references = if (reference == null || reference in row.references) row.references else row.references + reference,
    )

    // Review

    private fun index(id: Int, status: Payment.Status): Int =
        payments.indexOfFirst { it.id == id && it.status == status }.also { if (it < 0) throw Problem("This payment has changed. Look at it again.") }

    private fun waiting(id: Int) = index(id, Payment.Status.WAITING)
    private fun duplicate(row: Payment) = row.duplicateOf?.let { id -> payments.firstOrNull { it.id == id && it.status != Payment.Status.REJECTED } }

    fun approve(id: Int) {
        val index = waiting(id)
        if (duplicate(payments[index]) != null) throw Problem("Choose Same payment or Different payment first.")
        payments[index] = payments[index].copy(status = Payment.Status.APPROVED, automatic = false, duplicateOf = null)
        learnApproved(payments[index])
    }

    /** Leaves possible duplicates for the user. Nobody looked at each store, so this does not teach Spenyo to approve them by itself. */
    fun approveAll(ids: Set<Int>) = payments.replaceAll {
        if (it.id !in ids || it.status != Payment.Status.WAITING || duplicate(it) != null) it else it.copy(status = Payment.Status.APPROVED, automatic = false, duplicateOf = null)
    }

    fun reject(id: Int) = waiting(id).let { payments[it] = payments[it].copy(status = Payment.Status.REJECTED) }

    /** Both entries are about one payment. The earlier entry stays. */
    fun merge(id: Int) {
        val index = waiting(id)
        val row = payments[index]
        val kept = duplicate(row) ?: throw Problem("The other payment is gone. Approve this one instead.")
        val target = payments.indexOfFirst { it.id == kept.id }
        payments[target] = filled(kept.copy(messages = kept.messages + row.messages), row.upiId, row.reference, row.last4)
        payments.replaceAll { if (it.duplicateOf != id) it else it.copy(duplicateOf = if (it.id == kept.id) null else kept.id) }
        payments.removeAt(index)
    }

    fun keepSeparate(id: Int) = waiting(id).let { payments[it] = payments[it].copy(duplicateOf = null) }

    fun editWaiting(id: Int, edit: PaymentEdit) {
        val index = waiting(id)
        val previous = payments[index].category
        payments[index] = changed(payments[index], edit).copy(categoryConfirmed = edit.category != Book.NONE)
        // Saving without a new category still confirms it for this store.
        if (previous != edit.category) learnEdited(payments[index]) else learnApproved(payments[index])
    }

    // Confirmed payments

    fun editApproved(id: Int, edit: PaymentEdit) {
        val index = index(id, Payment.Status.APPROVED)
        val previous = payments[index].category
        payments[index] = changed(payments[index], edit)
        if (previous != edit.category) learnEdited(payments[index])
    }

    /** Cash, or anything the bank sent no message about. */
    fun addByHand(edit: PaymentEdit) {
        payments += Payment(nextId++, edit.merchant, edit.amount, edit.credit, startOf(dayOf(edit.at)), "DATE_ONLY", edit.category, edit.method, Payment.Status.APPROVED, categoryConfirmed = true)
        learnEdited(payments.last())
    }

    fun delete(id: Int) {
        val index = index(id, Payment.Status.APPROVED)
        if (payments[index].fromBank) payments[index] = payments[index].copy(status = Payment.Status.REJECTED) else payments.removeAt(index)
    }

    fun returnToReview(id: Int) {
        val index = index(id, Payment.Status.APPROVED)
        val row = payments[index]
        if (!row.fromBank) throw Problem("This payment was added by hand. Edit or delete it instead.")
        payments[index] = row.copy(status = Payment.Status.WAITING, automatic = false, categoryConfirmed = row.category != Book.NONE)
    }

    private fun changed(row: Payment, edit: PaymentEdit) = row.copy(
        merchant = edit.merchant, amount = edit.amount, category = edit.category, credit = edit.credit, method = edit.method, at = edit.at,
        timeSource = if (row.at != edit.at && !row.dateOnly) "USER_ENTERED" else row.timeSource,
    )

    // Known stores

    private fun learnedCategory(read: ReadPayment): String? {
        val known = read.upiId?.let { stores[Book.upiKey(it)] } ?: Book.key(read.merchant)?.let { stores[it] }
        // On received money only a transfer carries over: a spending category there would mean a refund.
        if (read.credit) return known?.takeIf { read.category == Book.NONE && it in TRANSFERS }
        return if (read.category in BANK_WORDING) null else known
    }

    private fun learn(store: String, row: Payment, replace: Boolean) {
        val previous = stores[store]
        stores[store] = row.category
        // One person can appear with a UPI ID in one message and only a name in another.
        if (row.category in TRANSFERS) Book.key(row.merchant)?.let { if (replace) stores[it] = row.category else stores.putIfAbsent(it, row.category) }
        applyToWaiting(row, store, previous)
    }

    /** The user picked a category. It replaces what was known. */
    private fun learnEdited(row: Payment) { if (teaches(row)) Book.storeKey(row)?.let { learn(it, row, true) } }

    /** Approving adds what was unknown and never replaces a choice. */
    private fun learnApproved(row: Payment) { if (teaches(row)) Book.storeKey(row)?.takeIf { it !in stores }?.let { learn(it, row, false) } }

    private fun teaches(row: Payment) = row.category != Book.NONE && (!row.credit || row.category in TRANSFERS)

    /** Other payments of the same store that still wait take the category, unless the user chose one for them. */
    private fun applyToWaiting(source: Payment, store: String, previous: String?) {
        val transfer = source.category in TRANSFERS
        val name = Book.key(source.merchant)
        payments.replaceAll { row ->
            if (row.status != Payment.Status.WAITING || row.categoryConfirmed || row.category == source.category || (row.credit && !(transfer && row.category == Book.NONE))) return@replaceAll row
            val own = Book.storeKey(row)
            val sameName = transfer && name != null && name == Book.key(row.merchant) && (row.upiId == null || stores[own] == null)
            if ((own == store || sameName) && (row.category !in BANK_WORDING || row.category == previous)) row.copy(category = source.category) else row
        }
    }

    private companion object {
        // Money moves both ways between people, so these also describe what they send back.
        val TRANSFERS = setOf("TRANSFER", "SELF_TRANSFER")
        // Recognised from the bank's own wording. A choice for the same name must not hide them.
        val BANK_WORDING = setOf("SELF_TRANSFER", "CARD_BILL_PAYMENT", "INVESTMENT_PURCHASE", "INVESTMENT_REDEMPTION")
    }
}

data class CategoryTotal(val category: String, val amount: Long)
data class MerchantTotal(val merchant: String, val amount: Long, val count: Int)
data class MonthTotal(val month: YearMonth, val credits: Long, val expenses: Long, val investments: Long)

/** The same rules as the website's dashboard, for any set of confirmed payments. */
class Totals(rows: List<Payment>) {
    val credits: Long
    val expenses: Long
    val investments: Long
    val refunds: Long
    val transfersIn: Long
    val transfersOut: Long
    /** The bank account and the card can both report one bill payment. */
    val cardBills: Long
    val categories: List<CategoryTotal>
    val merchants: List<MerchantTotal>
    val net get() = credits - expenses - transfersOut - investments

    init {
        // Buying with the card was the expense. Paying its bill is not a second one.
        val (bills, others) = rows.partition { it.category == "CARD_BILL_PAYMENT" }
        val (received, paid) = others.partition { it.credit }
        // OTHER is also used for ordinary income, so it does not mean a refund.
        val (refunded, income) = received.partition { it.category in Book.EXPENSES && it.category != "OTHER" }
        val (moved, bought) = paid.partition { it.category == "TRANSFER" || it.category == "SELF_TRANSFER" }
        val (invested, spent) = bought.partition { it.category.startsWith("INVESTMENT_") }
        fun sum(list: List<Payment>) = list.sumOf { it.amount }
        credits = sum(income)
        transfersIn = sum(income.filter { it.category == "TRANSFER" || it.category == "SELF_TRANSFER" })
        refunds = sum(refunded)
        transfersOut = sum(moved)
        investments = sum(invested)
        expenses = sum(spent) - refunds
        cardBills = maxOf(sum(bills.filter { it.credit }), sum(bills.filter { !it.credit }))
        fun net(list: List<Payment>) = list.sumOf { if (it.credit) -it.amount else it.amount }
        val counted = spent + refunded
        categories = counted.groupBy { it.category }.map { CategoryTotal(it.key, net(it.value)) }.sortedWith(compareByDescending<CategoryTotal> { it.amount }.thenBy { it.category })
        merchants = counted.groupBy { it.merchant.trim().uppercase() }.map { (_, group) -> MerchantTotal(group.minOf { it.merchant.trim() }, net(group), group.size) }
            .filter { it.amount > 0 }.sortedWith(compareByDescending<MerchantTotal> { it.amount }.thenBy { it.merchant }).take(10)
    }

    companion object {
        /** One total for every month from first to last, also for months without payments. */
        fun trend(rows: List<Payment>, first: YearMonth, last: YearMonth): List<MonthTotal> {
            val groups = rows.groupBy { monthOf(it.at) }
            return generateSequence(first) { it.plusMonths(1) }.takeWhile { it <= last }
                .map { month -> Totals(groups[month].orEmpty()).let { MonthTotal(month, it.credits, it.expenses, it.investments) } }.toList()
        }
    }
}
