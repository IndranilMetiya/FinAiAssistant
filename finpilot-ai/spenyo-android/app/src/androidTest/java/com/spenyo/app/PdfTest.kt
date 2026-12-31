package com.spenyo.app

import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** Reads real PDF files, made here with invented payments. */
class PdfTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun prepare() = PDFBoxResourceLoader.init(context)

    /** Every cell is placed by itself, column by column when [columns] is set, as some banks do. */
    private fun pdf(rows: List<List<String>>, password: String? = null, keyLength: Int = 128, columns: Boolean = false): ByteArray = PDDocument().use { document ->
        val page = PDPage(PDRectangle(842f, 595f)).also(document::addPage)
        PDPageContentStream(document, page).use { stream ->
            val cells = rows.flatMapIndexed { line, row -> row.mapIndexed { column, text -> Triple(line, column, text) } }
            for ((line, column, text) in if (columns) cells.sortedBy { it.second } else cells) {
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 9f)
                stream.newLineAtOffset(floatArrayOf(20f, 90f, 160f, 560f, 640f, 720f)[column], 560f - line * 16)
                stream.showText(text)
                stream.endText()
            }
        }
        if (password != null) document.protect(StandardProtectionPolicy(password + "x", password, AccessPermission()).apply { encryptionKeyLength = keyLength; isPreferAES = keyLength > 40 })
        ByteArrayOutputStream().also(document::save).toByteArray()
    }

    private val sbi = listOf(
        listOf("State Bank of India"), listOf("Account Number : 00000031234561234"), listOf("Balance as on 1 Dec 2026 : 10,000.00"),
        listOf("Txn Date", "Value Date", "Description", "Debit", "Credit", "Balance"),
        listOf("10 Dec 2026", "10 Dec 2026", "WDL TFR UPI/DR/634512345678/SHITALA/SBIN/s@okaxis/x", "60.00", " ", "9,940.00"),
        listOf("10 Dec 2026", "10 Dec 2026", "WDL TFR UPI/DR/634512345679/CITY STORE/SBIN/c@okaxis/x", "60.00", " ", "9,880.00"),
        listOf("12 Dec 2026", "12 Dec 2026", "DEP TFR NEFT*HDFC0000001*N123456789*ACME LTD", " ", "50,000.00", "59,880.00"),
    )

    private fun read(pdf: ByteArray, password: String = "") = StatementReader.parse(PdfText.read(context, pdf, password))
    private fun problem(pdf: ByteArray, password: String = "") = try { read(pdf, password); null } catch (error: StatementException) { error.problem }

    private fun check(statement: Statement) {
        assertEquals(listOf("SBI", "1234"), listOf(statement.bank, statement.last4))
        assertEquals(listOf("SHITALA" to 60_00L, "CITY STORE" to 60_00L, "ACME LTD" to 50000_00L), statement.rows.map { it.payment.merchant to it.payment.amount })
        assertEquals(emptyList<Statement.Unread>(), statement.unread)
    }

    @Test fun plainAndColumnByColumn() {
        check(read(pdf(sbi)))
        check(read(pdf(sbi, columns = true)))
    }

    @Test fun everyKindOfLock() {
        for (length in listOf(40, 128, 256)) {
            val locked = pdf(sbi, "secret1", length)
            assertEquals(StatementProblem.PASSWORD_REQUIRED, problem(locked))
            assertEquals(StatementProblem.PASSWORD_WRONG, problem(locked, "nope"))
            check(read(locked, "secret1"))
        }
    }

    @Test fun filesThatAreNotStatements() {
        assertEquals(StatementProblem.UNREADABLE, problem("not a pdf".toByteArray()))
        assertEquals(StatementProblem.UNREADABLE, problem(ByteArray(0)))
        assertEquals(StatementProblem.NO_TEXT, problem(pdf(emptyList())))
        assertEquals(StatementProblem.NOT_RECOGNIZED, problem(pdf(listOf(listOf("Hello")))))
        assertEquals(StatementProblem.TOO_LARGE, problem(ByteArray(PdfText.MAX_BYTES + 1)))
        // Cut-off files are repaired or refused, and never crash.
        val whole = pdf(sbi)
        for (part in 1..9) problem(whole.copyOf(whole.size * part / 10))
        assertNull(problem(whole))
    }
}
