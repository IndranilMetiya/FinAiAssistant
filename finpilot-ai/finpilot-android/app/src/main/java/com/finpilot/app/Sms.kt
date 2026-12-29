package com.finpilot.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Telephony
import androidx.core.content.edit
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.time.Instant
import java.time.YearMonth
import java.util.concurrent.TimeUnit

/** Decides on the phone which messages may leave it. Personal messages and OTPs never do. */
object BankMessage {
    private val money = Regex("(?:\\bRs\\.?|\\bINR|₹)\\s*\\d", RegexOption.IGNORE_CASE)
    private val moved = Regex(
        "\\b(?:debited|credited|spent|paid|sent|received|withdrawn|deposited|purchase|transferred|txn|transaction|dr|cr)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val secret = Regex("\\b(?:otp|one[\\s-]?time\\s+(?:password|pin)|verification\\s+code|passcode|cvv)\\b", RegexOption.IGNORE_CASE)
    // Many payment alerts end with "Never share your OTP"; those are not OTP messages.
    private val warning = Regex(
        "\\b(?:do\\s*n[o']?t|never|not)\\s+(?:ever\\s+)?(?:share|disclose|reveal)[^.!]*|\\b(?:bank|we)\\s+never\\s+asks?[^.!]*",
        RegexOption.IGNORE_CASE,
    )

    /** Banks send from names such as VM-HDFCBK. People send from phone numbers. */
    fun accepts(sender: String?, body: String): Boolean =
        sender != null && sender.any { it.isLetter() } && sender.length <= 64 && body.length <= 2000 &&
            money.containsMatchIn(body) && moved.containsMatchIn(body) && !secret.containsMatchIn(body.replace(warning, ""))
}

/** Whether the user turned bank messages on, and how far the inbox has been read. No message is stored. */
class SmsReading(private val context: Context) {
    private val store = context.getSharedPreferences("sms", Context.MODE_PRIVATE)

    val permitted get() = PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    val on get() = permitted && store.getBoolean("on", false)
    val sent get() = store.getInt("sent", 0)

    /** Like Sync now, the first read starts at the beginning of this month. */
    var readUpTo: Long
        get() = store.getLong("readUpTo", YearMonth.now(IST).atDay(1).atStartOfDay(IST).toInstant().toEpochMilli())
        set(value) = store.edit { putLong("readUpTo", value) }

    fun turnOn() {
        store.edit { putBoolean("on", true) }
        readNow()
    }

    fun turnOff() {
        store.edit { putBoolean("on", false) }
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
    }

    fun forget() {
        turnOff()
        store.edit { clear() }
    }

    fun countSent() = store.edit { putInt("sent", sent + 1) }

    fun readNow(delaySeconds: Long = 0) {
        if (!on) return
        val work = OneTimeWorkRequestBuilder<SmsWorker>()
            .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        // Replacing is safe: every run continues from readUpTo, and the server ignores repeats.
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, work)
    }

    companion object {
        val PERMISSIONS = arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS)
        private const val WORK = "bank-messages"
    }
}

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Android saves the message to the inbox a moment after this.
        if (intent.action == Telephony.Sms.Intents.SMS_RECEIVED_ACTION) SmsReading(context).readNow(delaySeconds = 5)
    }
}

/** Sends new bank messages to Review. Runs again later when FinPilot cannot be reached. */
class SmsWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    private class Message(val sender: String?, val body: String, val at: Long)

    override suspend fun doWork(): Result {
        val app = applicationContext as FinPilotApp
        val reading = SmsReading(app)
        if (!reading.on || app.session.token == null) return Result.success()
        for (message in inbox(reading.readUpTo)) {
            if (isStopped) return Result.success()
            if (BankMessage.accepts(message.sender, message.body)) {
                try {
                    // The same message always gets the same id, so it is never added twice.
                    val id = "android-" + sha256("${message.at}|${message.sender}|${message.body}")
                    val status = app.api.sendSms(message.sender!!, message.body, Instant.ofEpochMilli(message.at).toString(), id)
                    if (status != "UNSUPPORTED" && status != "ALREADY_IMPORTED") reading.countSent()
                } catch (_: SignedOutException) {
                    return Result.failure()
                } catch (error: ApiException) {
                    // One message the server cannot handle must not block the ones after it.
                    val broken = error.status in 400..499 || (error.status == 500 && runAttemptCount >= 4)
                    if (!broken) return Result.retry()
                }
            }
            reading.readUpTo = message.at
        }
        return Result.success()
    }

    private fun inbox(from: Long): List<Message> {
        val columns = arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE)
        return applicationContext.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI, columns, "${Telephony.Sms.DATE} >= ?", arrayOf(from.toString()), "${Telephony.Sms.DATE} ASC",
        )?.use { rows ->
            buildList { while (rows.moveToNext()) add(Message(rows.getString(0), rows.getString(1).orEmpty(), rows.getLong(2))) }
        }.orEmpty()
    }
}
