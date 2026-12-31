package com.spenyo.app

import android.content.Context
import android.content.ContextWrapper
import androidx.core.content.edit
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Signing out may remove payments only when Google Drive has every one of them. */
class SignOutTest {
    /** Its own files, so a test never touches the payments of this phone. */
    private val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
        val folder = File(baseContext.cacheDir, "sign-out-test")
        override fun getFilesDir() = folder
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int) = baseContext.getSharedPreferences("test-$name", mode)
    }
    private val payment = PaymentEdit("Metro", 90_00, "TRANSPORT", 1_790_000_000, false, "UPI")
    private val file get() = DriveBackup.bookFile(context)

    @Before @After fun empty() {
        context.folder.deleteRecursively()
        context.folder.mkdirs()
        listOf("drive", "sms").forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit(commit = true) { clear() } }
    }

    @Test fun removesOnlyWhatDriveHas() = runBlocking {
        Payments.replace(context, BookEditor(Book()).let { it.addByHand(payment); it.result() })
        val before = file.readText()
        context.getSharedPreferences("sms", Context.MODE_PRIVATE).edit(commit = true) { putBoolean("on", true); putBoolean("notify", false); putLong("upTo", 5) }

        assertThrows(Problem::class.java) { runBlocking { SmsReading.forget(context) { Payments.clear(context) } } }
        assertEquals(before, file.readText())
        assertEquals(1, Payments.book?.payments?.size)
        assertEquals(5, context.getSharedPreferences("sms", Context.MODE_PRIVATE).getLong("upTo", 0))

        context.getSharedPreferences("drive", Context.MODE_PRIVATE).edit(commit = true) { putString("md5", md5(before.toByteArray())) }
        SmsReading.forget(context) { Payments.clear(context) }
        assertTrue(Payments.book!!.payments.isEmpty())
        assertTrue(Book.decode(file.readText()).payments.isEmpty())
        // Off while nobody is signed in. Signing in turns it on again, and the notification stays as the user chose.
        val sms = context.getSharedPreferences("sms", Context.MODE_PRIVATE)
        assertEquals(mapOf("resume" to true, "notify" to false), sms.all)
        SmsReading.resume(context)
        assertEquals(mapOf("on" to true, "notify" to false), sms.all)
    }
}
