package com.finpilot.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.math.BigDecimal
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

open class ApiException(message: String, val status: Int = 0) : Exception(message)
class SignedOutException : ApiException("Please sign in again.", 401)
class OfflineException : ApiException("Could not reach FinPilot. Check that it is running and your phone is connected.")

/** gmail: an administrator allowed this account to connect Gmail. */
data class User(val name: String, val email: String, val gmail: Boolean)
data class Summary(
    val credits: BigDecimal, val expenses: BigDecimal, val investments: BigDecimal,
    val net: BigDecimal, val transactions: Int, val waiting: Int,
    val refunds: BigDecimal, val awaitingDebit: BigDecimal,
    val transfersIn: BigDecimal, val transfersOut: BigDecimal, val cardBills: BigDecimal,
)
data class CategoryTotal(val category: String, val amount: BigDecimal, val count: Int)
data class MonthTotal(val month: String, val credits: BigDecimal, val expenses: BigDecimal, val investments: BigDecimal)
data class AllTime(
    val firstMonth: String?, val lastMonth: String?, val transactions: Int,
    val credits: BigDecimal, val expenses: BigDecimal, val investments: BigDecimal,
    val categories: List<CategoryTotal>, val trend: List<MonthTotal>, val merchants: List<CategoryTotal>,
)
data class SyncStatus(val connected: Boolean, val last: String, val lastAt: String?)

/** A confirmed transaction, or one waiting for review. */
data class Payment(
    val id: Long, val version: Long, val merchant: String, val amount: BigDecimal, val category: String,
    val method: String, val credit: Boolean, val date: String, val source: String,
    val dateOnly: Boolean = false, val automatic: Boolean = false, val reviewable: Boolean = false,
    val details: String = "", val duplicate: String? = null,
)
data class PaymentEdit(
    val version: Long, val merchant: String, val amount: BigDecimal, val category: String,
    val date: String, val credit: Boolean, val method: String,
)
data class StatementAlert(val id: Long, val sender: String, val receivedAt: String?, val message: String, val hint: String?, val needsPassword: Boolean)
data class Outcome(val status: String, val message: String)
data class Uploaded(
    val read: Boolean, val message: String, val name: String,
    val toReview: Int, val approved: Int, val known: Int, val unread: Int,
)
data class Overview(
    val summary: Summary, val categories: List<CategoryTotal>, val trend: List<MonthTotal>,
    val payments: List<Payment>, val sync: SyncStatus,
)

/** Calls the same FinPilot server as the website. */
class Api(private val session: Session) {

    suspend fun exchange(code: String, verifier: String, device: String): String =
        call("POST", "/app/session", JSONObject().put("code", code).put("verifier", verifier).put("device", device), token = null)
            .getJSONObject("data").getString("token")

    suspend fun signOut(token: String) {
        call("DELETE", "/app/session", token = token)
    }

    suspend fun me(): User = call("GET", "/auth/me").getJSONObject("data").let { User(it.text("name") ?: "", it.text("email") ?: "", it.optBoolean("gmailAccess")) }

    suspend fun overview(month: String): Overview = coroutineScope {
        val summary = async { call("GET", "/dashboard/summary?month=$month").getJSONObject("data") }
        val categories = async { categories(month) }
        val trend = async { call("GET", "/dashboard/monthly-trend?months=6&month=$month").list() }
        val recent = async { call("GET", "/dashboard/recent-transactions?limit=100&month=$month").list() }
        val sync = async { call("GET", "/dashboard/sync-status").getJSONObject("data") }
        Overview(
            summary.await().let {
                Summary(
                    it.money("recordedCredits"), it.money("totalExpenses"), it.money("investmentsOut"),
                    it.money("netCashFlow"), it.getInt("transactionCount"), it.getInt("pendingReviewCount"),
                    it.money("refunds"), it.money("investmentsAwaitingDebit"),
                    it.money("transfersIn"), it.money("transfersOut"), it.money("cardBillPayments"),
                )
            },
            categories.await(),
            trend.await().map(::month),
            recent.await().map { payment(it, it.text("sources") ?: it.text("source")) },
            sync.await().let { SyncStatus(it.getBoolean("syncEnabled"), it.text("lastSyncStatus") ?: "", it.text("lastSyncAt")) },
        )
    }

    suspend fun categories(month: String): List<CategoryTotal> =
        call("GET", "/dashboard/categories?month=$month").list().map { total(it, "category") }

    suspend fun allTime(): AllTime = call("GET", "/dashboard/all-time").getJSONObject("data").let {
        AllTime(
            it.text("firstMonth"), it.text("lastMonth"), it.getInt("transactionCount"),
            it.money("recordedCredits"), it.money("totalExpenses"), it.money("investments"),
            it.list("categories").map { row -> total(row, "category") }, it.list("trend").map(::month),
            it.list("merchants").map { row -> total(row, "merchant") },
        )
    }

    suspend fun waiting(): List<Payment> = coroutineScope {
        val rows = async { call("GET", "/pending-transactions").list() }
        val details = async { call("GET", "/reconciliation/pending").list().associateBy { it.getLong("pendingId") } }
        rows.await().filter { !it.getBoolean("synthetic") && it.getString("status") == "REVIEW_REQUIRED" }.map { row ->
            val extra = details.await()[row.getLong("id")]
            payment(row, extra?.text("sources") ?: row.text("source")).copy(
                duplicate = extra?.optJSONObject("duplicate")?.let {
                    "${it.getString("merchant")} · ${money(it.money("amount"))} · ${dateLabel(it.getString("transactionDate"))} · ${sourceNames(it.text("source"))}"
                },
            )
        }
    }

    suspend fun approve(row: Payment) = change("POST", "/pending-transactions/${row.id}/approve?version=${row.version}")
    suspend fun reject(row: Payment) = change("POST", "/pending-transactions/${row.id}/reject?version=${row.version}")
    suspend fun merge(row: Payment) = change("POST", "/reconciliation/pending/${row.id}/merge?version=${row.version}")
    suspend fun keepSeparate(row: Payment) = change("POST", "/reconciliation/pending/${row.id}/keep-separate?version=${row.version}")
    suspend fun editWaiting(id: Long, edit: PaymentEdit) = change("PUT", "/pending-transactions/$id", edit.json())
    suspend fun editConfirmed(id: Long, edit: PaymentEdit) = change("PUT", "/transactions/$id", edit.json())
    suspend fun delete(row: Payment) = change("DELETE", "/transactions/${row.id}?version=${row.version}")
    suspend fun returnToReview(row: Payment) = change("POST", "/auto-approval/reopen/${row.id}")

    suspend fun syncGmail(): String {
        val run = call("POST", "/gmail/sync-now")
        return syncMessage(run.getString("status"), run.optInt("importedForReview"), run.optInt("autoApproved"), run.optInt("statementPayments"))
    }

    suspend fun statementAlerts(): List<StatementAlert> = call("GET", "/statements/emails").list().map {
        StatementAlert(
            it.getLong("id"), it.text("sender") ?: "Bank statement", it.text("receivedAt"), it.text("message") ?: "",
            it.text("passwordHint"), it.getString("status").startsWith("PASSWORD_"),
        )
    }

    suspend fun retryStatement(id: Long, password: String?, remember: Boolean): Outcome =
        call("POST", "/statements/emails/$id/retry", JSONObject().put("password", password ?: JSONObject.NULL).put("remember", remember))
            .getJSONObject("data").let { Outcome(it.getString("status"), it.text("message") ?: "") }

    suspend fun dismissStatement(id: Long) = change("POST", "/statements/emails/$id/dismiss")

    /** The server reads the PDF and does not keep it. */
    suspend fun uploadStatement(pdf: ByteArray, password: String, remember: Boolean): Uploaded {
        val boundary = "finpilot-" + UUID.randomUUID()
        val body = ByteArrayOutputStream()
        fun part(header: String, value: ByteArray) {
            body.write("--$boundary\r\nContent-Disposition: form-data; $header\r\n\r\n".toByteArray())
            body.write(value)
            body.write("\r\n".toByteArray())
        }
        part("name=\"file\"; filename=\"statement.pdf\"\r\nContent-Type: application/pdf", pdf)
        if (password.isNotEmpty()) part("name=\"password\"\r\nContent-Type: text/plain; charset=UTF-8", password.toByteArray())
        body.write("--$boundary--\r\n".toByteArray())
        val data = call("POST", "/statements?remember=$remember", body.toByteArray(), "multipart/form-data; boundary=$boundary").getJSONObject("data")
        return Uploaded(
            read = data.getString("status") == "READ",
            // A statement that was read has something to say only when its total did not add up.
            message = if (data.getString("status") == "READ" && data.optBoolean("verified", true)) "" else data.text("message") ?: "",
            name = listOfNotNull(data.text("bank") ?: "Bank", if (data.optBoolean("card")) "credit card" else null, data.text("accountLast4")?.let { "ending $it" }).joinToString(" "),
            toReview = data.optInt("added") + data.optInt("possibleDuplicates"), approved = data.optInt("autoApproved"),
            known = data.optInt("alreadyRecorded"), unread = data.optJSONArray("unread")?.length() ?: 0,
        )
    }

    /** Returns the server's result, such as IMPORTED or UNSUPPORTED. */
    suspend fun sendSms(sender: String, body: String, receivedAt: String, id: String): String =
        call("POST", "/sms/import", JSONObject().put("sender", sender).put("body", body).put("receivedAt", receivedAt).put("messageId", id))
            .getJSONObject("data").getString("status")

    private suspend fun change(method: String, path: String, body: JSONObject? = null) {
        call(method, path, body)
    }

    private suspend fun call(method: String, path: String, body: JSONObject? = null, token: String? = session.token): JSONObject =
        call(method, path, body?.toString()?.toByteArray(), "application/json", token)

    private suspend fun call(method: String, path: String, body: ByteArray?, type: String, token: String? = session.token): JSONObject =
        withContext(Dispatchers.IO) {
            val connection = URL(BuildConfig.SERVER + "/api/v1" + path).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = method
                connection.connectTimeout = 10_000
                // A first sync can take a few minutes.
                connection.readTimeout = if (path.startsWith("/gmail") || path.startsWith("/statements")) 600_000 else 30_000
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.setRequestProperty("Accept", "application/json")
                token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
                if (body != null) {
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", type)
                    connection.outputStream.use { it.write(body) }
                }
                val status = connection.responseCode
                if (status == 401 || status in 300..399) throw SignedOutException()
                val text = (if (status < 400) connection.inputStream else connection.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
                val json = try { JSONObject(text) } catch (_: JSONException) { null }
                if (status >= 400 || json == null) {
                    // 502 to 504: the website is up but Spring Boot is not.
                    if (status in 502..504 && json == null) throw OfflineException()
                    throw ApiException(json?.text("message") ?: json?.text("detail") ?: "Something went wrong ($status). Please try again.", status)
                }
                json
            } catch (_: IOException) {
                throw OfflineException()
            } finally {
                connection.disconnect()
            }
        }

    private fun total(it: JSONObject, name: String) = CategoryTotal(it.getString(name), it.money("amount"), it.getInt("transactionCount"))

    private fun month(it: JSONObject) =
        MonthTotal(it.getString("month"), it.money("recordedCredits"), it.money("totalExpenses"), it.money("investments"))

    private fun payment(it: JSONObject, source: String?) = Payment(
        id = it.getLong("id"), version = it.getLong("version"), merchant = it.getString("merchant"), amount = it.money("amount"),
        category = it.text("category") ?: "UNCATEGORIZED", method = it.text("paymentMethod") ?: "UNKNOWN",
        credit = it.getString("transactionType") == "CREDIT", date = it.getString("transactionDate"), source = sourceNames(source),
        dateOnly = it.text("transactionTimeSource") == "DATE_ONLY",
        automatic = it.optBoolean("automaticallyApproved"), reviewable = it.optBoolean("reviewable"),
        details = listOfNotNull(
            it.text("upiId")?.let { id -> "UPI $id" }, it.text("referenceNumber")?.let { ref -> "Ref $ref" },
            it.text("accountLast4")?.let { last -> "Account ending $last" },
        ).joinToString(" · "),
    )

    private fun PaymentEdit.json() = JSONObject()
        .put("version", version).put("merchant", merchant).put("amount", amount).put("category", category)
        .put("transactionDate", date).put("transactionType", if (credit) "CREDIT" else "DEBIT").put("paymentMethod", method)
}

private fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key).ifBlank { null }
private fun JSONObject.money(key: String): BigDecimal = if (isNull(key)) BigDecimal.ZERO else BigDecimal(get(key).toString())
private fun JSONObject.list(key: String = "data"): List<JSONObject> = getJSONArray(key).let { rows: JSONArray -> List(rows.length()) { rows.getJSONObject(it) } }
