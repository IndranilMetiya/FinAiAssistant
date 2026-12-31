package com.spenyo.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Telephony
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.time.YearMonth
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One message of the inbox. The time is in milliseconds, as Android stores it. */
class Sms(val sender: String?, val body: String, val at: Long)

data class SmsState(val on: Boolean = false, val reading: Boolean = false, val checkedAt: Long = 0, val offered: Boolean = false)

/** Adds bank messages by themselves. They are read on the phone only, and their text is not kept. */
object SmsReading {
    val PERMISSIONS = arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS)
    private const val WORK = "bank-messages"
    private const val OVERLAP = 10 * 60_000L
    var state by mutableStateOf(SmsState())
        private set
    private val oneAtATime = Mutex()

    private fun settings(context: Context) = context.getSharedPreferences("sms", Context.MODE_PRIVATE)
    fun possible(context: Context) = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
    fun permitted(context: Context) = PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    /** The user can take the permission back in the phone's settings at any time. */
    private fun on(context: Context) = settings(context).getBoolean("on", false) && permitted(context)

    fun refresh(context: Context) {
        val saved = settings(context)
        state = state.copy(on = on(context), checkedAt = saved.getLong("checked", 0), offered = saved.getBoolean("offered", false))
    }

    fun turn(context: Context, on: Boolean) {
        settings(context).edit(commit = true) { putBoolean("on", on); putBoolean("offered", true) }
        if (!on) WorkManager.getInstance(context).cancelUniqueWork(WORK)
        refresh(context)
    }

    /** Overview stops suggesting it. */
    fun offered(context: Context) { settings(context).edit(commit = true) { putBoolean("offered", true) }; refresh(context) }

    /** The next check goes back this far, because a restored backup may lack what came after it. In seconds. */
    fun rewind(context: Context, to: Long) = settings(context).let { saved -> if (to * 1000 < saved.getLong("upTo", 0)) saved.edit(commit = true) { putLong("upTo", to * 1000) } }

    /** Turns it off for a user who signs out, unless [first] fails. Nothing is read meanwhile. */
    suspend fun forget(context: Context, first: suspend () -> Unit) = oneAtATime.withLock {
        first()
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
        val saved = settings(context)
        saved.edit(commit = true) { if (saved.getBoolean("on", false)) putBoolean("resume", true); listOf("on", "upTo", "checked").forEach(::remove) }
        refresh(context)
    }

    /** Signing in again turns it on again. */
    fun resume(context: Context) {
        if (!settings(context).getBoolean("resume", false)) return
        settings(context).edit(commit = true) { putBoolean("on", true); remove("resume") }
        refresh(context)
    }

    fun later(context: Context) {
        if (!on(context)) return
        // Android puts the message in the inbox a moment after telling the app.
        val work = OneTimeWorkRequestBuilder<SmsWorker>().setInitialDelay(5, TimeUnit.SECONDS).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES).build()
        // Replacing is safe: every check continues where the last complete one ended.
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, work)
    }

    /** Reads what is new, or everything since a time in seconds. The first check starts at the beginning of this month. Null when it is off. */
    suspend fun read(context: Context, since: Long? = null): Imported? = oneAtATime.withLock {
        if (!on(context)) return@withLock null
        state = state.copy(reading = true)
        try {
            val saved = settings(context)
            val start = System.currentTimeMillis()
            val from = since?.times(1000) ?: saved.getLong("upTo", startOf(YearMonth.now(IST).atDay(1)) * 1000)
            // Messages can reach the inbox slightly out of order. Reading one again adds nothing.
            val messages = withContext(Dispatchers.IO) { inbox(context, from - if (since == null) OVERLAP else 0) }
            val added = if (messages.isEmpty()) Imported() else Payments.change(context) { old -> BookEditor(old).let { editor -> editor.add(messages).let { editor.result() to it } } }
            saved.edit(commit = true) { putLong("upTo", start); putLong("checked", start / 1000) }
            state = state.copy(checkedAt = start / 1000)
            added
        } finally { state = state.copy(reading = false) }
    }

    /** Only messages that look like bank messages leave this function. */
    private fun inbox(context: Context, from: Long): List<Sms> {
        val columns = arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE)
        return context.contentResolver.query(Telephony.Sms.Inbox.CONTENT_URI, columns, "${Telephony.Sms.DATE} >= ?", arrayOf("$from"), "${Telephony.Sms.DATE} ASC")?.use { rows ->
            buildList { while (rows.moveToNext()) Sms(rows.getString(0), rows.getString(1).orEmpty(), rows.getLong(2)).let { if (it.fromBank) add(it) } }
        } ?: throw Problem("Could not read your messages. Try again.")
    }
}

val Sms.fromBank get() = !sender.isNullOrEmpty() && BankMessage.accepts(body, sender)

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Telephony.Sms.Intents.SMS_RECEIVED_ACTION) SmsReading.later(context)
    }
}

class SmsWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = try {
        val added = SmsReading.read(applicationContext)
        if (added != null && added.waiting > 0) ReviewAlert.show(applicationContext, Payments.book?.waiting.orEmpty().size)
        Result.success()
    } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
    } catch (_: Exception) {
        // Nothing was marked as read, so opening the app catches up too.
        if (runAttemptCount < 5) Result.retry() else Result.failure()
    }
}
