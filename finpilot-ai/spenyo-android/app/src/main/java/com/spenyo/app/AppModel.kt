package com.spenyo.app

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.YearMonth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The file on this phone. Android encrypts it and keeps other apps out. */
class Shelf(val file: File) {
    /** A file that exists but cannot be read is an error, never an empty book: saving would erase it. */
    fun load(): Book {
        if (!file.exists()) return Book()
        val text = try { file.readText() } catch (_: IOException) { throw Problem("Your payments cannot be read yet. Restart your phone and try again.") }
        return Book.decode(text)
    }

    /** The old file stays until the new one is complete. */
    fun save(book: Book) {
        val next = File(file.path + ".new")
        try {
            FileOutputStream(next).use { it.write(book.encoded().toByteArray()); it.fd.sync() }
            if (!next.renameTo(file)) throw IOException()
        } catch (_: IOException) {
            next.delete()
            throw Problem("Could not save. Check that your phone has free space.")
        }
    }
}

/** The one copy of the payments that the screens and the background work share. */
object Payments {
    /** Null until the file has been read. */
    var book by mutableStateOf<Book?>(null)
        private set
    private val oneAtATime = Mutex()

    private fun shelf(context: Context) = Shelf(DriveBackup.bookFile(context))

    suspend fun load(context: Context) = oneAtATime.withLock { if (book == null) book = withContext(Dispatchers.IO) { shelf(context).load() } }

    /** Saves the whole change or nothing. */
    suspend fun <T> change(context: Context, edit: (Book) -> Pair<Book, T>): T = oneAtATime.withLock {
        val (next, result) = withContext(Dispatchers.IO) {
            val current = book ?: shelf(context).load()
            edit(current).also { if (it.first != current) { shelf(context).save(it.first); DriveBackup.changed(context) } }
        }
        book = next
        result
    }

    /** Removes everything from this phone, but only what Google Drive already has. */
    suspend fun clear(context: Context) = oneAtATime.withLock {
        withContext(Dispatchers.IO) {
            if (!DriveBackup.saved(context)) throw Problem("Not everything is saved in Google Drive yet.")
            shelf(context).save(Book())
        }
        book = Book()
    }

    suspend fun replace(context: Context, other: Book) = oneAtATime.withLock {
        withContext(Dispatchers.IO) { shelf(context).save(other) }
        book = other
    }
}

/** What one month's dashboard shows. */
class Overview(book: Book, month: YearMonth) {
    val all = book.approved
    val rows = all.filter { monthOf(it.at) == month }
    val sum = Totals(rows)
    val trend = Totals.trend(all, month.minusMonths(5), month)
}

/** Every confirmed payment so far. */
class AllTime(val rows: List<Payment>) {
    val first = monthOf(rows.minOf { it.at })
    val last = monthOf(rows.maxOf { it.at })
    val sum = Totals(rows)
    val trend = Totals.trend(rows, first, last)
}

class Outcome(val text: String, val good: Boolean)
class StatementResult(val statement: Statement, val added: Imported)
class ChosenFile(val name: String, val uri: Uri)

class AppModel(app: Application) : AndroidViewModel(app) {
    val book get() = Payments.book
    /** Why nothing can be shown or saved, if the file could not be read. */
    var problem by mutableStateOf<String?>(null)
        private set
    var saving by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
    /** The user tapped the notification. */
    var reviewWanted by mutableStateOf(false)
    var month by mutableStateOf(YearMonth.now(IST))
        private set
    var pasted by mutableStateOf<Outcome?>(null)
    var file by mutableStateOf<ChosenFile?>(null)
        private set
    var reading by mutableStateOf(false)
        private set
    var fileProblem by mutableStateOf<String?>(null)
        private set
    var statement by mutableStateOf<StatementResult?>(null)
        private set
    /** A backup that waits for the user's yes. */
    var backup by mutableStateOf<Book?>(null)
    /** Its fingerprint when it came from Google Drive. */
    private var backupFromDrive: String? = null
    /** Google's own screen, which the app has to open. */
    var driveScreen by mutableStateOf<PendingIntent?>(null)

    private val settings = app.getSharedPreferences("app", Context.MODE_PRIVATE)
    /** Whether the user has seen the welcome page. */
    var introduced by mutableStateOf(settings.getBoolean("introduced", false))
        private set
    /** Whether the user has answered about bank SMS and the backup. */
    var welcomed by mutableStateOf(settings.getBoolean("welcomed", false))
        private set

    val waiting by derivedStateOf { book?.waiting.orEmpty() }
    val overview by derivedStateOf { book?.let { Overview(it, month) } }
    val allTime by derivedStateOf { book?.approved?.takeIf { it.isNotEmpty() }?.let(::AllTime) }

    init {
        load()
        SmsReading.refresh(app)
        DriveBackup.start(app)
        run { if (withContext(Dispatchers.IO) { !DriveBackup.saved(app) }) DriveBackup.changed(app) }
    }

    fun introduce() {
        settings.edit(commit = true) { putBoolean("introduced", true) }
        introduced = true
    }

    fun welcome() {
        settings.edit(commit = true) { putBoolean("welcomed", true) }
        welcomed = true
    }

    fun load() { run { reload() } }

    private suspend fun reload() {
        try {
            Payments.load(getApplication())
            problem = null
        } catch (error: Problem) {
            problem = error.message
        }
    }

    fun show(other: YearMonth) { if (other <= YearMonth.now(IST)) month = other }

    private fun run(work: suspend () -> Unit) = viewModelScope.launch {
        try { work() } catch (error: CancellationException) { throw error } catch (error: Exception) { message = explain(error) }
    }

    private fun explain(error: Exception) = (error as? Problem)?.message ?: "Something went wrong. Please try again."

    private suspend fun <T> change(edit: (Book) -> Pair<Book, T>): T {
        saving = true
        return try { Payments.change(getApplication(), edit).also { problem = null } } finally { saving = false }
    }

    private fun edit(success: String?, done: () -> Unit = {}, work: BookEditor.() -> Unit) = run {
        change { old -> BookEditor(old).let { it.work(); it.result() to Unit } }
        if (success != null) message = success
        done()
    }

    fun approve(row: Payment) = edit("Approved.") { approve(row.id) }
    fun approveAll(rows: List<Payment>) = edit("Approved ${plural(rows.size, "payment")}.") { approveAll(rows.map { it.id }.toSet()) }
    fun reject(row: Payment) = edit("Rejected.") { reject(row.id) }
    fun same(row: Payment) = edit("Combined into one payment.") { merge(row.id) }
    fun different(row: Payment) = edit("Kept as two payments. You can approve both.") { keepSeparate(row.id) }
    fun editWaiting(row: Payment, change: PaymentEdit, done: () -> Unit) = edit("Saved. Check it and approve.", done) { editWaiting(row.id, change) }
    fun editApproved(row: Payment, change: PaymentEdit, done: () -> Unit) = edit("Saved.", done) { editApproved(row.id, change) }
    fun addByHand(payment: PaymentEdit, done: () -> Unit) = edit("Added.", done) { addByHand(payment) }
    fun delete(row: Payment, done: () -> Unit) = edit("Deleted.", done) { delete(row.id) }
    fun returnToReview(row: Payment, done: () -> Unit) = edit("Moved back to Review.", done) { returnToReview(row.id) }
    fun setKnownStores(on: Boolean) = run { change { it.copy(approveKnownStores = on) to Unit } }
    fun setLimit(limit: Long) = run { change { it.copy(approvalLimit = limit) to Unit } }

    /** Its arrival time is unknown, so only the date in the text counts. Pasting it again adds nothing. */
    fun paste(text: String, done: () -> Unit) = run {
        pasted = null
        pasted = if (!BankMessage.accepts(text)) Outcome("This does not look like a bank message about a payment.", false) else try {
            when (change { old -> BookEditor(old).let { editor -> editor.add(text, received = null).let { editor.result() to it } } }) {
                Added.REVIEW -> Outcome("Added to Review.", true)
                Added.APPROVED -> Outcome("Added and approved, because you know this store.", true)
                Added.POSSIBLE_DUPLICATE -> Outcome("Added to Review. You may already have this payment.", true)
                Added.LINKED -> Outcome("You already have this payment, so nothing was added.", true)
                Added.ALREADY_ADDED -> Outcome("This message was already added.", true)
            }
        } catch (refused: Rejected) {
            Outcome(if (refused.reason == "NO_DATE") "This message has no date. Add the payment by hand below." else "Spenyo could not read this message, so nothing was added. You can add the payment by hand below.", false)
        } catch (error: Problem) { Outcome(error.message, false) }
        if (pasted?.good == true) done()
    }

    // Bank messages

    /** Also catches up on what came while the phone kept the app from running. */
    fun resumed() {
        SmsReading.refresh(getApplication())
        ReviewAlert.refresh(getApplication())
        ReviewAlert.clear(getApplication())
        run { try { SmsReading.read(getApplication()) } catch (_: Problem) { } }
    }

    fun turnSms(on: Boolean) {
        SmsReading.turn(getApplication(), on)
        if (on) readSms(null)
    }

    fun smsRefused() {
        SmsReading.offered(getApplication())
        message = "Spenyo cannot read bank SMS without the permission."
    }

    /** Null reads what is new. */
    fun readSms(months: Long?) = run {
        val added = SmsReading.read(getApplication(), months?.let { startOf(YearMonth.now(IST).minusMonths(it).atDay(1)) }) ?: return@run
        val fresh = added.waiting + added.approved
        message = if (fresh == 0) "No new payments in your bank SMS." else "Found ${plural(fresh, "new payment")}." + if (added.waiting > 0) " ${added.waiting} to review." else ""
    }

    // Statements

    fun choose(uri: Uri?) = run {
        if (uri == null) return@run
        fileProblem = null
        statement = null
        val name = withContext(Dispatchers.IO) {
            runCatching {
                getApplication<Application>().contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()
        }
        file = ChosenFile(name ?: "Statement.pdf", uri)
    }

    /** Adds the payments of a statement, all or none. */
    fun readStatement(password: String) = run {
        val chosen = file ?: return@run
        if (reading) return@run
        reading = true
        fileProblem = null
        try {
            val read = withContext(Dispatchers.IO) { bytes(chosen.uri, PdfText.MAX_BYTES, "The statement must be smaller than 5 MB.") }
                .let { pdf -> withContext(Dispatchers.Default) { StatementReader.parse(PdfText.read(getApplication(), pdf, password)) } }
            statement = StatementResult(read, change { old -> BookEditor(old).let { editor -> editor.add(read).let { editor.result() to it } } })
            file = null
        } catch (error: StatementException) {
            fileProblem = error.problem.text
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            fileProblem = explain(error)
        } finally { reading = false }
    }

    private fun bytes(uri: Uri, limit: Int, tooLarge: String): ByteArray {
        try {
            val result = ByteArrayOutputStream()
            (getApplication<Application>().contentResolver.openInputStream(uri) ?: throw IOException()).use { input ->
                val part = ByteArray(65536)
                while (true) {
                    val count = input.read(part)
                    if (count < 0) break
                    if (result.size() + count > limit) throw Problem(tooLarge)
                    result.write(part, 0, count)
                }
            }
            return result.toByteArray()
        } catch (_: IOException) { throw Problem("Could not open the file. Choose it again.") } catch (_: SecurityException) { throw Problem("Could not open the file. Choose it again.") }
    }

    // Backup file

    fun saveBackup(uri: Uri?) = run {
        val current = book
        if (uri == null || current == null) return@run
        withContext(Dispatchers.IO) {
            try { (getApplication<Application>().contentResolver.openOutputStream(uri, "wt") ?: throw IOException()).use { it.write(current.encoded().toByteArray()) } }
            catch (_: IOException) { throw Problem("Could not save the backup.") }
        }
        message = "Backup saved."
    }

    fun openBackup(uri: Uri?) = run {
        backupFromDrive = null
        if (uri != null) backup = withContext(Dispatchers.IO) { Book.decode(String(bytes(uri, 50_000_000, "This is not a Spenyo backup."))) }
    }

    /** Also works when the file on the phone is damaged. */
    fun restore() = run {
        val restored = backup ?: return@run
        backup = null
        use(restored, backupFromDrive)
    }

    private suspend fun use(restored: Book, fromDrive: String?) {
        val app = getApplication<Application>()
        Payments.replace(app, restored)
        problem = null
        // Otherwise a new month looks as if nothing came back.
        month = restored.approved.firstOrNull()?.let { monthOf(it.at) }?.coerceAtMost(YearMonth.now(IST)) ?: YearMonth.now(IST)
        SmsReading.rewind(app, (restored.payments.maxOfOrNull { it.at } ?: startOf(YearMonth.now(IST).atDay(1))) - 3 * 86400)
        if (fromDrive != null) DriveBackup.restored(app, fromDrive) else DriveBackup.changed(app)
        message = "Restored ${plural(restored.payments.count { it.status != Payment.Status.REJECTED }, "payment")}."
        try { SmsReading.read(app) } catch (_: Problem) { }
    }

    // Google Drive

    private fun drive(work: suspend () -> Unit) = run {
        try { work() } catch (ask: AskUser) { driveScreen = ask.screen } catch (error: CancellationException) { throw error } catch (error: Exception) { message = DriveBackup.explain(error) }
    }

    /** From Google's answer until the backup is on this phone. */
    var signingIn by mutableStateOf(false)
        private set
    var signingOut by mutableStateOf(false)
        private set
    /** Why the payments could not be saved before signing out. */
    var signOutProblem by mutableStateOf<String?>(null)

    fun connectDrive() = drive { connected(null) }

    /** Google's screen has closed. */
    fun driveAnswered(answer: Intent?) = drive { if (answer == null) message = "Google Drive was not connected." else connected(answer) }

    /** Signing in brings the payments back by itself. It asks first only when the user already worked on payments here. */
    private suspend fun connected(answer: Intent?) {
        val app = getApplication<Application>()
        signingIn = true
        try {
            DriveBackup.connect(app, answer)
            SmsReading.resume(app)
            reload()
            DriveBackup.save(app)
            if (DriveBackup.state.otherFrom == null) {
                message = if (book?.payments.isNullOrEmpty()) "Signed in. This Google account has no Spenyo backup yet." else "Signed in and saved in your Google Drive."
                try { SmsReading.read(app) } catch (_: Problem) { }
                return
            }
            val (text, md5) = DriveBackup.read(app)
            val found = withContext(Dispatchers.Default) { Book.decode(text) }
            if (book?.untouched == true) use(found, md5) else { backupFromDrive = md5; backup = found }
        } finally { signingIn = false }
    }

    private suspend fun saveNow(replace: Boolean) {
        DriveBackup.save(getApplication(), replace)
        if (DriveBackup.state.otherFrom == null) message = if (book?.payments.isNullOrEmpty()) "Google Drive is connected." else "Saved in your Google Drive."
    }

    fun saveToDrive(replace: Boolean = false) = drive { saveNow(replace) }

    /** Saves everything to Drive, removes it from this phone and shows the sign-in page. Nothing is removed unless Drive has all of it. */
    fun signOut() = run {
        val app = getApplication<Application>()
        signingOut = true
        try {
            SmsReading.forget(app) {
                DriveBackup.save(app)
                if (DriveBackup.state.otherFrom != null) throw Problem("Your Google Drive has another backup. Choose in Settings which one to keep.")
                Payments.clear(app)
            }
            left()
        } catch (error: CancellationException) { throw error } catch (error: Exception) { signOutProblem = DriveBackup.explain(error) } finally { signingOut = false }
    }

    /** For a user whose Drive cannot be reached. */
    fun signOutKeeping() { signOutProblem = null; left() }

    private fun left() {
        DriveBackup.disconnect(getApplication())
        ReviewAlert.clear(getApplication())
        statement = null
        file = null
        fileProblem = null
        pasted = null
        month = YearMonth.now(IST)
        settings.edit(commit = true) { remove("welcomed") }
        welcomed = false
        message = "Signed out."
    }

    fun openDriveBackup() = drive {
        val (text, md5) = DriveBackup.read(getApplication())
        backup = withContext(Dispatchers.Default) { Book.decode(text) }
        backupFromDrive = md5
    }
}
