package app.tv.hub

import app.hub.Hub
import app.hub.diagnostics.EventLog
import app.tv.settings.Tuner
import app.tv.settings.XtreamCredentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * One device hands its provider login to another (Oct 1), so a new phone or box
 * needn't have it typed: the device that has it shows a short code ([offer]), the other is given
 * the code ([take]). The login travels locked with a key made from the code, through the hub
 * (server/src/share.rs), which keeps it in memory for ten minutes, gives it out once, and is only told a
 * hash of the code, so it can't unlock it. Nothing is written anywhere, and the login never shows.
 */
class LoginShare(private val http: OkHttpClient, private val hub: Hub) {

    /** What a device sends another: each way of getting channels it has (Oct 12); any may be missing. */
    data class Logins(val xtream: XtreamCredentials?, val tuner: Tuner?, val playlist: String?)

    /** Locks [logins] with a new code and leaves them at the hub; returns the code to show ("K7QM-2XPA"). */
    suspend fun offer(logins: Logins): String = withContext(Dispatchers.IO) {
        val code = (1..CODE_LENGTH).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
        val plain = buildJsonObject {
            logins.xtream?.let {
                put("server", it.serverUrl)
                put("username", it.username)
                put("password", it.password)
            }
            logins.tuner?.let {
                put("tuner", it.url)
                put("tuner_through_hub", it.throughHub)
            }
            logins.playlist?.let { put("playlist", it) }
        }.toString().toByteArray()
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(
            TRANSFORM,
        ).apply { init(Cipher.ENCRYPT_MODE, keyFor(code), GCMParameterSpec(TAG_BITS, iv)) }
        val locked = iv + cipher.doFinal(plain)
        val request = Request.Builder().url(urlFor(code)).put(locked.toRequestBody()).build()
        http.newCall(
            request,
        ).execute().use { if (!it.isSuccessful) throw IllegalStateException("The hub answered ${it.code}") }
        EventLog.event("login_share_offered")
        code.chunked(CODE_LENGTH / 2).joinToString("-")
    }

    /** The login the code was shown for; null if there's none (mistyped, more than ten minutes old, or already taken). */
    suspend fun take(typed: String): Logins? = withContext(Dispatchers.IO) {
        val code = normalize(typed)
        if (code.length != CODE_LENGTH) return@withContext null
        val locked = http.newCall(Request.Builder().url(urlFor(code)).build()).execute().use { response ->
            if (!response.isSuccessful) {
                EventLog.event("login_share_missed", "code" to response.code)
                return@withContext null
            }
            response.body.bytes()
        }
        // Sent by the app before its rename (Live TV, still on a phone on Oct 11): locked with
        // the old name's salt. Tried when the current one doesn't open it.
        val opened = open(locked, code)
        val plain = Json.parseToJsonElement(String(opened)).jsonObject
        fun field(name: String) = (plain[name] as? JsonPrimitive)?.contentOrNull
        val server = field("server")
        val username = field("username")
        val password = field("password")
        val xtream = if (server != null && username != null && password != null) {
            XtreamCredentials(
                server,
                username,
                password,
            )
        } else {
            null
        }
        val tuner = field("tuner")?.let { Tuner(it, field("tuner_through_hub") == "true") }
        val playlist = field("playlist")
        EventLog.event(
            "login_share_taken",
            "xtream" to (xtream != null),
            "tuner" to (tuner != null),
            "playlist" to (playlist != null),
        )
        Logins(xtream, tuner, playlist)
    }

    /**
     * [locked] opened with whichever of [SALTS] it was locked with: a code sent by an app from before
     * the rename is locked with the old one. If none opens it, the last refusal is the thrown one's
     * cause, so the log says what the code itself wouldn't.
     */
    private fun open(locked: ByteArray, code: String): ByteArray {
        var refused: AEADBadTagException? = null
        for (salt in SALTS) {
            try {
                val cipher = Cipher.getInstance(TRANSFORM).apply {
                    init(Cipher.DECRYPT_MODE, keyFor(code, salt), GCMParameterSpec(TAG_BITS, locked, 0, IV_BYTES))
                }
                return cipher.doFinal(locked, IV_BYTES, locked.size - IV_BYTES)
            } catch (e: AEADBadTagException) {
                // Not the salt it was locked with: the next one may be.
                refused = e
            }
        }
        throw AEADBadTagException("no salt opens it").apply { initCause(refused) }
    }

    private suspend fun urlFor(code: String) = hub.url(http) + "/share/" + sha256Hex(code)

    private fun keyFor(code: String, salt: ByteArray = SALTS.first()): SecretKeySpec {
        val spec = PBEKeySpec(code.toCharArray(), salt, ITERATIONS, KEY_BITS)
        return SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
    }

    private fun sha256Hex(text: String) =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        /** Letters and digits easy to read off a TV and type: no 0/O, 1/I/L. */
        private const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
        const val CODE_LENGTH = 8
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private const val KEY_BITS = 256
        private const val ITERATIONS = 100_000
        private const val TRANSFORM = "AES/GCM/NoPadding"

        /** The current salt first; then the one before the rename to TV (Oct 10). */
        private val SALTS = listOf("tv-login-share".toByteArray(), "livetv-login-share".toByteArray())
        private val random = SecureRandom()

        /** What was typed, as the code: capitals, without the dash or spaces. */
        fun normalize(typed: String) = typed.uppercase().filter { it in ALPHABET }
    }
}
