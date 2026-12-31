package com.spenyo.app

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URLDecoder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Talks to a small imitation of Google Drive on this computer. */
class DriveTest {
    private var stored: String? = null
    private val seen = mutableListOf<String>()
    private var status = 200
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { call ->
            val method = call.requestHeaders.getFirst("X-HTTP-Method-Override") ?: call.requestMethod
            val body = call.requestBody.readBytes().decodeToString()
            val query = URLDecoder.decode(call.requestURI.rawQuery.orEmpty(), "UTF-8")
            fun copy() = """{"id":"a1","md5Checksum":"${md5(stored!!.toByteArray())}","modifiedTime":"2026-12-30T10:00:00.000Z","kind":"x"}"""
            seen += method
            val answer = when {
                call.requestHeaders.getFirst("Authorization") != "Bearer t" || status != 200 -> null
                call.requestURI.path == "/drive/v3/about" -> """{"user":{"displayName":"Asha Rao","emailAddress":"a@example.com"}}"""
                method == "GET" && "alt=media" in query -> stored
                method == "GET" -> { assertTrue(query, "spaces=appDataFolder" in query && "name = 'spenyo.json'" in query); """{"files":[${if (stored == null) "" else copy()}]}""" }
                method == "POST" -> { assertTrue("\"parents\":[\"appDataFolder\"]" in body); stored = body.split("\r\n\r\n")[2].substringBefore("\r\n--"); copy() }
                method == "PATCH" -> { assertEquals("/upload/drive/v3/files/a1", call.requestURI.path); stored = body; copy() }
                else -> null
            }
            val bytes = (answer ?: "{\"error\":\"x\"}").toByteArray()
            call.sendResponseHeaders(if (answer == null) if (status == 200) 401 else status else 200, bytes.size.toLong())
            call.responseBody.use { it.write(bytes) }
        }
        start()
    }
    private val api = DriveApi("t", "http://127.0.0.1:${server.address.port}")
    @After fun stop() = server.stop(0)

    private fun book(vararg stores: String) = stores.fold(Book()) { book, store ->
        BookEditor(book).apply { addByHand(PaymentEdit(store, 60_00, "GROCERIES", 1_796_841_000, false, "CASH")) }.result()
    }.encoded()
    private fun done(result: Synced) = (result as Synced.Done).md5

    @Test fun savesAndSavesOver() {
        val first = book("Café रमेश")
        val known = done(syncBook(api, first, null))
        assertEquals(first, stored)
        assertEquals(md5(first.toByteArray()), known)
        assertEquals("Asha Rao" to "a@example.com", api.user().let { it.displayName to it.emailAddress })
        seen.clear()
        assertEquals(known, done(syncBook(api, first, known)))
        assertEquals("nothing is sent when nothing changed", listOf("GET"), seen)
        val second = book("A", "B")
        val next = done(syncBook(api, second, known))
        assertEquals(second, stored)
        assertEquals(second, api.read(api.newest()!!))
        assertEquals(md5(second.toByteArray()), next)
        // The user removed it in Drive.
        stored = null
        syncBook(api, second, next)
        assertEquals(second, stored)
    }

    @Test fun neverReplacesTheBackupOfAnotherPhone() {
        val other = book("OLD PHONE")
        stored = other
        for (mine in listOf(null, Book().encoded(), book("NEW PHONE"))) {
            assertTrue(syncBook(api, mine, null) is Synced.Other)
            assertTrue(syncBook(api, mine, "an older one") is Synced.Other)
        }
        // An empty phone cannot replace it, even when asked, or when it knows the backup.
        assertTrue(syncBook(api, Book().encoded(), null, replace = true) is Synced.Other)
        syncBook(api, Book().encoded(), md5(other.toByteArray()))
        assertThrows(Problem::class.java) { syncBook(api, "damaged", md5(other.toByteArray())) }
        assertEquals(other, stored)
        syncBook(api, book("NEW PHONE"), null, replace = true)
        assertEquals(book("NEW PHONE"), stored)
    }

    @Test fun nothingToSaveYet() {
        assertNull(done(syncBook(api, null, null)))
        assertNull(stored)
    }

    @Test fun refusals() {
        status = 403
        assertEquals(403, assertThrows(DriveError::class.java) { api.newest() }.status)
        assertEquals("Your Google Drive is full. Free some space and try again.", DriveBackup.explain(DriveError(403, "\"reason\": \"storageQuotaExceeded\"")))
        assertEquals(DriveBackup.NOT_SET_UP, DriveBackup.explain(DriveError(403, "\"reason\": \"accessNotConfigured\"")))
    }
}
