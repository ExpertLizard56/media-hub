package app.tv.settings

import android.content.Context
import androidx.core.content.edit

/** Keeps the Xtream login in app-private storage on the device. */
class CredentialStore(context: Context) {
    private val prefs = context.getSharedPreferences("credentials", Context.MODE_PRIVATE)

    fun load(): XtreamCredentials? {
        val server = prefs.getString(KEY_SERVER, null) ?: return null
        val user = prefs.getString(KEY_USER, null) ?: return null
        val pass = prefs.getString(KEY_PASS, null) ?: return null
        return XtreamCredentials(server, user, pass)
    }

    fun save(credentials: XtreamCredentials) {
        prefs.edit {
            putString(KEY_SERVER, credentials.serverUrl)
            putString(KEY_USER, credentials.username)
            putString(KEY_PASS, credentials.password)
        }
    }

    private companion object {
        const val KEY_SERVER = "xtream_server"
        const val KEY_USER = "xtream_user"
        const val KEY_PASS = "xtream_pass"
    }
}
