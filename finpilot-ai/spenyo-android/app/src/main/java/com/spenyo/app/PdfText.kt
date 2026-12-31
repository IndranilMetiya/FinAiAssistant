package com.spenyo.app

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.StringWriter
import java.io.Writer

/** Gets the text out of a PDF on the phone. Neither the file nor its password is kept. */
object PdfText {
    const val MAX_BYTES = 5_000_000
    private const val MAX_PAGES = 100
    private const val MAX_TEXT = 2_000_000

    /** The text in the order of the file, which keeps table cells whole, and by position on the page. */
    fun read(context: Context, pdf: ByteArray, password: String): List<String> {
        PDFBoxResourceLoader.init(context.applicationContext)
        if (pdf.size > MAX_BYTES) throw StatementException(StatementProblem.TOO_LARGE)
        try {
            PDDocument.load(pdf, password).use { document ->
                if (document.numberOfPages > MAX_PAGES) throw StatementException(StatementProblem.TOO_LARGE)
                val texts = listOf(false, true).map { sorted -> Limited().also { Lines(sorted).writeText(document, it) }.toString() }
                if (texts.all { it.isBlank() }) throw StatementException(StatementProblem.NO_TEXT)
                return texts
            }
        } catch (known: StatementException) {
            throw known
        } catch (_: InvalidPasswordException) {
            throw StatementException(if (password.isEmpty()) StatementProblem.PASSWORD_REQUIRED else StatementProblem.PASSWORD_WRONG)
        } catch (_: Exception) {
            throw StatementException(StatementProblem.UNREADABLE)
        } catch (_: OutOfMemoryError) {
            throw StatementException(StatementProblem.TOO_LARGE)
        } catch (_: StackOverflowError) {
            // A damaged file can refer to itself.
            throw StatementException(StatementProblem.UNREADABLE)
        }
    }

    /** Stops a small file that unpacks into endless text. */
    private class Limited : Writer() {
        private val text = StringWriter()
        override fun write(chars: CharArray, from: Int, count: Int) {
            if (text.buffer.length + count > MAX_TEXT) throw StatementException(StatementProblem.TOO_LARGE)
            text.write(chars, from, count)
        }
        override fun flush() = Unit
        override fun close() = Unit
        override fun toString() = text.toString()
    }

    /** Puts two spaces between the columns of a table and one between words, which the rules rely on. */
    private class Lines(sorted: Boolean) : PDFTextStripper() {
        private var last: TextPosition? = null
        init { sortByPosition = sorted }

        override fun writeString(text: String, positions: List<TextPosition>) {
            val before = last
            if (before != null && positions.isNotEmpty() && positions[0].xDirAdj - before.xDirAdj - before.widthDirAdj > 2 * positions[0].widthOfSpace) output.write(" ")
            super.writeString(text, positions)
            last = positions.lastOrNull()
        }

        override fun writeLineSeparator() {
            last = null
            super.writeLineSeparator()
        }
    }
}
