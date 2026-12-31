package com.spenyo.app

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

fun md5(bytes: ByteArray): String = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

class DriveError(val status: Int, val body: String) : IOException("Drive answered $status")

/** The hidden folder that Google Drive keeps for this app. Spenyo cannot see any other file there. */
class DriveApi(private val token: String, private val base: String = "https://www.googleapis.com") {
    @Serializable
    data class Copy(val id: String, val md5Checksum: String, val modifiedTime: String = "")
    @Serializable
    private class Copies(val files: List<Copy> = emptyList())
    @Serializable
    class User(val displayName: String? = null, val emailAddress: String? = null)
    @Serializable
    private class About(val user: User? = null)

    fun user(): User = json.decodeFromString<About>(call("GET", "/drive/v3/about?fields=${escaped("user(displayName,emailAddress)")}")).user ?: User()

    fun newest(): Copy? = json.decodeFromString<Copies>(
        call("GET", "/drive/v3/files?spaces=appDataFolder&pageSize=1&orderBy=${escaped("modifiedTime desc")}&q=${escaped("name = '$NAME'")}&fields=${escaped("files($FIELDS)")}"),
    ).files.firstOrNull()

    fun read(copy: Copy): String = call("GET", "/drive/v3/files/${escaped(copy.id)}?alt=media")

    fun write(old: Copy?, book: ByteArray): Copy = json.decodeFromString(
        if (old != null) call("PATCH", "/upload/drive/v3/files/${escaped(old.id)}?uploadType=media&fields=$FIELDS", book, "application/json") else {
            val line = "spenyo-7d1f0c52a9e4"
            val about = """{"name":"$NAME","parents":["appDataFolder"]}"""
            val body = "--$line\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$about\r\n--$line\r\nContent-Type: application/json\r\n\r\n".toByteArray() + book + "\r\n--$line--\r\n".toByteArray()
            call("POST", "/upload/drive/v3/files?uploadType=multipart&fields=$FIELDS", body, "multipart/related; boundary=$line")
        },
    )

    private fun escaped(text: String) = URLEncoder.encode(text, "UTF-8")

    private fun call(method: String, path: String, body: ByteArray? = null, type: String? = null): String {
        val connection = URL(base + path).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 20_000
            connection.readTimeout = 60_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Authorization", "Bearer $token")
            // Java has no PATCH. Google reads the real method from this header.
            connection.requestMethod = if (method == "PATCH") "POST" else method
            if (method == "PATCH") connection.setRequestProperty("X-HTTP-Method-Override", "PATCH")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", type)
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val status = connection.responseCode
            if (status !in 200..299) throw DriveError(status, connection.errorStream?.use { it.readBytes().decodeToString().take(4000) }.orEmpty())
            return connection.inputStream.use { it.readBytes().decodeToString() }
        } finally { connection.disconnect() }
    }

    private companion object {
        const val NAME = "spenyo.json"
        const val FIELDS = "id,md5Checksum,modifiedTime"
        val json = Json { ignoreUnknownKeys = true }
    }
}

sealed interface Synced {
    /** The copy in Drive is the same as this phone. Null when there is nothing to save yet. */
    class Done(val md5: String?) : Synced
    /** Drive has a backup that this phone did not write. Only the user may replace it. */
    class Other(val copy: DriveApi.Copy) : Synced
}

/** [known] is the backup this phone wrote or restored last. */
fun syncBook(api: DriveApi, text: String?, known: String?, replace: Boolean = false): Synced {
    // Never sends a damaged file.
    val filled = text != null && Book.decode(text).payments.isNotEmpty()
    val copy = api.newest()
    val book = text.orEmpty().toByteArray()
    if (copy != null && filled && copy.md5Checksum == md5(book)) return Synced.Done(copy.md5Checksum)
    if (copy != null && copy.md5Checksum != known && !(replace && filled)) return Synced.Other(copy)
    if (!filled) return Synced.Done(known)
    return Synced.Done(api.write(copy, book).md5Checksum)
}

data class DriveState(
    val on: Boolean = false, val name: String? = null, val email: String? = null, val savedAt: Long = 0, val busy: Boolean = false,
    /** When the backup of another phone was made. Nothing is saved until the user chooses. */
    val otherFrom: Long? = null, val problem: String? = null,
)

/** Google needs the user, for the first permission or because it was taken back. */
class AskUser(val screen: PendingIntent) : Exception()

/** Keeps a copy of the payments in the user's own Google Drive. The screens and the background work share it. */
object DriveBackup {
    private const val SCOPE = "https://www.googleapis.com/auth/drive.appdata"
    private const val WORK = "drive-backup"
    const val NOT_SET_UP = "Google Drive backup is not set up for this copy of Spenyo yet."
    var state by mutableStateOf(DriveState())
        private set
    private val oneAtATime = Mutex()

    private fun settings(context: Context) = context.getSharedPreferences("drive", Context.MODE_PRIVATE)
    fun bookFile(context: Context) = File(context.filesDir, "spenyo.json")

    /** Reads what earlier runs left, and catches up when the last changes were not saved. */
    fun start(context: Context) {
        val saved = settings(context)
        state = state.copy(on = saved.getBoolean("on", false), name = saved.getString("name", null), email = saved.getString("email", null), savedAt = saved.getLong("at", 0), otherFrom = saved.getLong("other", 0).takeIf { it > 0 }, problem = saved.getString("problem", null))
    }

    /** Saves in the background once there is internet. Several changes go together. */
    fun changed(context: Context) {
        if (!settings(context).getBoolean("on", false)) return
        val work = OneTimeWorkRequestBuilder<DriveWorker>().setInitialDelay(1, TimeUnit.MINUTES).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
            .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED)).build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, work)
    }

    /** Throws [AskUser] with the screen to open when Google has to ask the user first. */
    suspend fun authorize(context: Context): AuthorizationResult {
        val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE)))
        val email = settings(context).getString("email", null)
        // After signing out the user may want another account.
        if (email != null) request.setAccount(Account(email, "com.google")) else if (settings(context).getBoolean("choose", false)) request.setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT)
        val result = Identity.getAuthorizationClient(context).authorize(request.build()).await()
        result.pendingIntent?.takeIf { result.hasResolution() }?.let { throw AskUser(it) }
        return result
    }

    suspend fun connect(context: Context, answer: Intent?) {
        val result = if (answer == null) authorize(context) else Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(answer)
        val token = result.accessToken?.takeIf { SCOPE in result.grantedScopes } ?: throw Problem("Spenyo needs the Google Drive permission to save a backup.")
        val user = withContext(Dispatchers.IO) { DriveApi(token).user() }
        settings(context).edit(commit = true) { putBoolean("on", true); putString("name", user.displayName); putString("email", user.emailAddress); remove("problem"); remove("choose") }
        state = state.copy(on = true, name = user.displayName, email = user.emailAddress, problem = null)
    }

    /** The user has signed out, so the app opens with the sign-in page. */
    fun signedOut(context: Context) = settings(context).getBoolean("choose", false)

    /** The backup stays in Drive. */
    fun disconnect(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
        settings(context).edit(commit = true) { clear(); putBoolean("choose", true) }
        state = DriveState()
    }

    /** Runs with a fresh token, and once more when Google no longer accepts the one it gave. */
    private suspend fun <T> withDrive(context: Context, work: (DriveApi) -> T): T {
        val token = authorize(context).accessToken ?: throw IOException("No token")
        return withContext(Dispatchers.IO) {
            try { work(DriveApi(token)) } catch (error: DriveError) {
                if (error.status != 401) throw error
                Identity.getAuthorizationClient(context).clearToken(ClearTokenRequest.builder().setToken(token).build()).await()
                work(DriveApi(authorize(context).accessToken ?: throw IOException("No token")))
            }
        }
    }

    suspend fun save(context: Context, replace: Boolean = false) = oneAtATime.withLock {
        val saved = settings(context)
        if (!saved.getBoolean("on", false)) return@withLock
        state = state.copy(busy = true)
        try {
            val result = withDrive(context) { api ->
                // Users of an earlier version have no name yet.
                if (state.name == null) api.user().displayName?.let { name -> saved.edit(commit = true) { putString("name", name) }; state = state.copy(name = name) }
                val file = bookFile(context)
                syncBook(api, if (file.exists()) file.readText() else null, saved.getString("md5", null), replace)
            }
            // The user may have turned it off meanwhile.
            if (!saved.getBoolean("on", false)) return@withLock
            when (result) {
                is Synced.Done -> done(context, result.md5)
                is Synced.Other -> {
                    val from = runCatching { Instant.parse(result.copy.modifiedTime).epochSecond }.getOrDefault(1L)
                    saved.edit(commit = true) { putLong("other", from); remove("problem") }
                    state = state.copy(otherFrom = from, problem = null)
                }
            }
        } finally { state = state.copy(busy = false) }
    }

    private fun done(context: Context, md5: String?) {
        val at = if (md5 != null) now() else state.savedAt
        settings(context).edit(commit = true) { putString("md5", md5); putLong("at", at); remove("other"); remove("problem") }
        state = state.copy(savedAt = at, otherFrom = null, problem = null)
    }

    /** The text of the backup and its fingerprint. */
    suspend fun read(context: Context): Pair<String, String> = oneAtATime.withLock {
        state = state.copy(busy = true)
        try {
            withDrive(context) { api -> api.newest()?.let { api.read(it) to it.md5Checksum } } ?: throw Problem("There is no backup in this Google Drive yet.")
        } finally { state = state.copy(busy = false) }
    }

    /** This phone now has what that backup had, so it may save over it. */
    fun restored(context: Context, md5: String) { done(context, md5); changed(context) }

    fun failed(context: Context, message: String) {
        settings(context).edit(commit = true) { putString("problem", message) }
        state = state.copy(problem = message)
    }

    /** Whether Drive has everything. An empty app has nothing to save. */
    fun saved(context: Context): Boolean {
        val file = bookFile(context)
        if (!file.exists()) return true
        val text = file.readText()
        return md5(text.toByteArray()) == settings(context).getString("md5", null) || runCatching { Book.decode(text).payments.isEmpty() }.getOrDefault(false)
    }

    fun explain(error: Exception): String = when (error) {
        is Problem -> error.message
        is AskUser -> "Google needs you to connect Drive again."
        is ApiException -> when (error.statusCode) {
            CommonStatusCodes.CANCELED, 12501 -> "Google Drive was not connected."
            CommonStatusCodes.NETWORK_ERROR -> "Connect to the internet and try again."
            CommonStatusCodes.DEVELOPER_ERROR -> NOT_SET_UP
            CommonStatusCodes.API_NOT_CONNECTED -> "This phone needs Google Play services for the Drive backup."
            else -> "Google could not connect Drive (code ${error.statusCode}). Try again."
        }
        is DriveError -> when {
            "storageQuotaExceeded" in error.body -> "Your Google Drive is full. Free some space and try again."
            "accessNotConfigured" in error.body || "SERVICE_DISABLED" in error.body -> NOT_SET_UP
            error.status == 401 || error.status == 403 -> "Google needs you to connect Drive again."
            else -> "Google Drive did not answer. Try again later."
        }
        is IOException -> "Could not reach Google Drive. Check your internet and try again."
        else -> "Something went wrong. Please try again."
    }

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { waiting ->
        addOnSuccessListener { waiting.resume(it) }.addOnFailureListener { waiting.resumeWithException(it) }.addOnCanceledListener { waiting.cancel() }
    }
}

class DriveWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        DriveBackup.start(context)
        try {
            // A change can arrive while the previous one is being saved.
            repeat(3) {
                DriveBackup.save(context)
                if (DriveBackup.state.otherFrom != null || DriveBackup.saved(context)) return Result.success()
            }
            return Result.retry()
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            // Without internet, or when Google is busy, trying later is enough.
            val later = (error is IOException && (error !is DriveError || error.status >= 500 || error.status == 429)) || (error is ApiException && error.statusCode == CommonStatusCodes.NETWORK_ERROR)
            if (later) return Result.retry()
            DriveBackup.failed(context, DriveBackup.explain(error))
            return Result.failure()
        }
    }
}
