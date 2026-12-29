package com.finpilot.app

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.YearMonth

private const val MAX_PDF = 5_000_000

class FinPilotApp : Application() {
    val session by lazy { Session(this) }
    val api by lazy { Api(session) }
}

class AppModel(application: Application) : AndroidViewModel(application) {
    private val app = application as FinPilotApp
    private val api = app.api
    val session = app.session
    val sms = SmsReading(app)

    var signedIn by mutableStateOf(session.token != null); private set
    var signingIn by mutableStateOf(false); private set
    var user by mutableStateOf<User?>(null); private set
    var month by mutableStateOf(YearMonth.now(IST)); private set
    var overview by mutableStateOf<Overview?>(null); private set
    var allTime by mutableStateOf<AllTime?>(null); private set
    var waiting by mutableStateOf<List<Payment>?>(null); private set
    var alerts by mutableStateOf<List<StatementAlert>>(emptyList()); private set
    var loading by mutableStateOf(false); private set
    var syncing by mutableStateOf(false); private set
    /** True while a change is being saved. Only one runs at a time. */
    var saving by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var message by mutableStateOf<String?>(null)
    /** Stays visible in the bell until it is closed. */
    var statementResult by mutableStateOf<String?>(null)
    /** The last statement chosen on this phone. */
    var uploaded by mutableStateOf<Uploaded?>(null)
    var smsOn by mutableStateOf(sms.on); private set
    var smsSent by mutableStateOf(sms.sent); private set

    private var loadJob: Job? = null

    /** Called whenever the app comes to the front. */
    fun resume() {
        smsOn = sms.on
        smsSent = sms.sent
        sms.readNow()
        if (signedIn) refresh()
    }

    fun refresh() {
        loadJob?.cancel()
        loading = true
        val wanted = month
        loadJob = viewModelScope.launch {
            try {
                coroutineScope {
                    val account = async { api.me() }
                    val page = async { api.overview(wanted.toString()) }
                    val history = async { api.allTime() }
                    val rows = async { api.waiting() }
                    val statements = async { api.statementAlerts() }
                    user = account.await()
                    overview = page.await()
                    allTime = history.await()
                    waiting = rows.await()
                    alerts = statements.await()
                }
                smsSent = sms.sent
                error = null
            } catch (problem: ApiException) {
                if (problem is SignedOutException) signedOut() else error = problem.message
            }
            loading = false
        }
    }

    /** Spending of one month for the pie chart, or null when it could not be loaded. */
    suspend fun categories(month: String): List<CategoryTotal>? = try {
        api.categories(month)
    } catch (problem: ApiException) {
        if (problem is SignedOutException) signedOut()
        null
    }

    fun show(other: YearMonth) {
        if (other > YearMonth.now(IST) || other == month) return
        month = other
        overview = null
        refresh()
    }

    fun finishSignIn(link: Uri) {
        viewModelScope.launch {
            signingIn = true
            try {
                if (session.finishSignIn(link)) {
                    signedIn = true
                    user = null
                    message = null
                    refresh()
                }
            } catch (problem: ApiException) {
                message = problem.message
            }
            signingIn = false
        }
    }

    fun signOut() {
        val token = session.token
        signedOut()
        message = "Signed out."
        if (token != null) viewModelScope.launch { try { api.signOut(token) } catch (_: ApiException) { } }
    }

    private fun signedOut() {
        loadJob?.cancel()
        session.clear()
        sms.forget()
        signedIn = false; smsOn = false; smsSent = 0; loading = false
        user = null; overview = null; allTime = null; waiting = null; alerts = emptyList(); uploaded = null; error = null
        month = YearMonth.now(IST)
        message = "Please sign in again."
    }

    fun sync() {
        if (syncing) return
        syncing = true
        viewModelScope.launch {
            try {
                message = api.syncGmail()
                refresh()
            } catch (problem: ApiException) {
                failed(problem)
            }
            syncing = false
        }
    }

    fun turnSms(on: Boolean) {
        if (on) sms.turnOn() else sms.turnOff()
        smsOn = sms.on
    }

    fun approve(row: Payment) = save("Approved.") { api.approve(row) }
    fun reject(row: Payment) = save("Rejected.") { api.reject(row) }
    fun same(row: Payment) = save("Combined into one payment.") { api.merge(row) }
    fun different(row: Payment) = save("Kept as two payments. You can approve both.") { api.keepSeparate(row) }
    fun editWaiting(row: Payment, edit: PaymentEdit, done: () -> Unit) = save("Saved. Check it and approve.", done) { api.editWaiting(row.id, edit) }
    fun editConfirmed(row: Payment, edit: PaymentEdit, done: () -> Unit) = save("Saved.", done) { api.editConfirmed(row.id, edit) }
    fun delete(row: Payment, done: () -> Unit) = save("Deleted.", done) { api.delete(row) }
    fun returnToReview(row: Payment, done: () -> Unit) = save("Moved back to Review.", done) { api.returnToReview(row) }
    fun dismiss(alert: StatementAlert) = save("Dismissed.") { api.dismissStatement(alert.id) }

    fun retry(alert: StatementAlert, password: String?, remember: Boolean) {
        statementResult = null
        save(null, onError = { statementResult = it }) {
            statementResult = api.retryStatement(alert.id, password, remember).message
        }
    }

    fun upload(file: Uri, password: String, remember: Boolean, done: () -> Unit) {
        uploaded = null
        save(null) {
            val pdf = withContext(Dispatchers.IO) {
                try {
                    // One byte more than allowed is enough to see that it is too large.
                    app.contentResolver.openInputStream(file)?.use { input ->
                        val bytes = ByteArrayOutputStream()
                        val buffer = ByteArray(64 * 1024)
                        while (bytes.size() <= MAX_PDF) { val read = input.read(buffer); if (read < 0) break; bytes.write(buffer, 0, read) }
                        bytes.toByteArray()
                    }
                } catch (_: IOException) { null } catch (_: SecurityException) { null }
            } ?: throw ApiException("Could not open the file. Choose it again.")
            if (pdf.size > MAX_PDF) throw ApiException("The statement must be smaller than 5 MB.")
            val result = api.uploadStatement(pdf, password, remember)
            uploaded = result
            if (result.read) done()
        }
    }

    private fun save(success: String?, done: () -> Unit = {}, onError: (String?) -> Unit = {}, change: suspend () -> Unit) {
        if (saving) return
        saving = true
        viewModelScope.launch {
            try {
                change()
                if (success != null) message = success
                done()
                refresh()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: ApiException) {
                onError(problem.message)
                failed(problem)
                // Someone changed it on the website, or it was already saved.
                if (problem.status == 409 || problem.status == 404) refresh()
            } finally {
                saving = false
            }
        }
    }

    private fun failed(problem: ApiException) {
        if (problem is SignedOutException) signedOut() else message = problem.message
    }
}
