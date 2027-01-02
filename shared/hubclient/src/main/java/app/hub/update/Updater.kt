package app.hub.update

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import app.hub.Hub
import app.hub.diagnostics.EventLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Keeps the app up to date by itself: checks GitHub ([updateUrl], a public release that holds only the app's files,
 * so no device needs the hub for updates; Nov 9) for a newer version, downloads and verifies it, and installs it: through Box Keeper when the device has it ([BoxKeeperInstall], an ADB
 * install, which Google's 2027 developer verification leaves alone), otherwise through Android's package installer.
 *
 * The update file ([updateUrl], next to the APK it names in the same release) is written by scripts/publish-update.sh:
 * {"versionCode": 118, "versionName": "0.1.118", "apk": "tv-118.apk", "sha256": "…"}.
 * The TV app's is in the release tagged "tv", the Music app's in "music" ([GITHUB]).
 *
 * The first update on a box or phone needs a person, once: Android asks them to let the app install
 * apps, and to confirm the install. After that the app is its own installer and updates without asking.
 *
 * [installedVersion] is the app's own BuildConfig.VERSION_CODE; downloads are saved as
 * "[apkPrefix]-<versionCode>.apk".
 *
 * A developer device ([developer]) is one whose [deviceId] (its diagnostics folder's name) is in the
 * hub's updates/developers.json, ["id", …]: test devices, which take an update within half a
 * minute of its publishing ([AppUpkeep]). Edited on the Pi; no file, or no hub, means none.
 */
class Updater(
    private val context: Context,
    private val http: OkHttpClient,
    private val hub: Hub,
    private val updateUrl: String,
    private val apkPrefix: String,
    private val installedVersion: Int,
    private val deviceId: () -> String = { "" },
) {
    private val dir = File(context.cacheDir, "updates")

    /** A newer version, downloaded and verified, waiting to be installed. */
    @Volatile var ready: File? = null
        private set

    @Volatile var readyVersion: String? = null
        private set

    val enabled: Boolean get() = updateUrl.isNotEmpty()

    /** This device takes updates at once (updates/developers.json); learned at each [check]. */
    @Volatile var developer = false
        private set

    /** Looks for a newer version and downloads it; false if the hub couldn't be asked (logged). */
    suspend fun check(): Boolean = withContext(Dispatchers.IO) {
        if (!enabled) return@withContext true
        try {
            val url = updateUrl.toHttpUrl()
            checkDeveloperIfHub()
            val info = UpdateInfo.parse(get(url.toString()).use { it.body.string() })
            if (info.versionCode <= installedVersion) {
                EventLog.event("update_none", "installed" to installedVersion, "offered" to info.versionCode)
                return@withContext true
            }
            val apkUrl = url.resolve(info.apk) ?: throw IllegalArgumentException("Bad apk address in $updateUrl")
            val sha256 = info.sha256.lowercase()
            dir.mkdirs()
            val file = File(dir, "$apkPrefix-${info.versionCode}.apk")
            if (!file.exists() || sha256(file) != sha256) {
                get(
                    apkUrl.toString(),
                ).use { response -> file.outputStream().use { response.body.byteStream().copyTo(it) } }
                if (sha256(file) != sha256) {
                    file.delete()
                    throw IOException("Downloaded update doesn't match its checksum")
                }
            }
            dir.listFiles()?.filter { it != file }?.forEach { it.delete() }
            ready = file
            readyVersion = info.versionName
            EventLog.event(
                "update_downloaded",
                "installed" to installedVersion,
                "version" to info.versionCode,
                "bytes" to file.length(),
            )
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            // The hub wasn't reachable, or the download broke off: the next look tries again.
            EventLog.error("update_check_failed", e)
            false
        } catch (e: IllegalArgumentException) {
            // The hub's answer isn't an update file this version understands (see [UpdateInfo.parse]).
            EventLog.error("update_check_failed", e)
            false
        }
    }

    /**
     * Android lets this app install without asking anyone: it's the app's own installer, allowed to
     * install apps, and holds UPDATE_PACKAGES_WITHOUT_USER_ACTION. Otherwise the install needs a
     * person, so it waits to be offered in the app (the TV app's channel list): tried as the app is left, Android's
     * question is blocked from showing and the update is lost (seen Sep 29).
     */
    val canInstallSilently: Boolean
        get() = BoxKeeperInstall.find(context) != null || ownInstallIsSilent

    private val ownInstallIsSilent: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && context.packageManager.canRequestPackageInstalls() &&
            installerOfRecord() == context.packageName &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION,
            ) == PackageManager.PERMISSION_GRANTED

    /** The app may install its update: through Box Keeper ([BoxKeeperInstall]), or the device's "install unknown apps" switch for it. */
    val mayInstall: Boolean
        get() = BoxKeeperInstall.find(context) != null || context.packageManager.canRequestPackageInstalls()

    /** Opens the setting that lets the app install apps (a person turns it on, once per device). */
    fun askToAllowInstalls() {
        EventLog.event("update_permission_asked")
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** Hands the downloaded version to Android's installer. The app is replaced (and closed) when it's done. */
    fun install() {
        val file = ready ?: return
        BoxKeeperInstall.find(context)?.let { boxKeeper ->
            // The file stays: if Box Keeper can't, the next check finds it downloaded and the app installs it itself.
            EventLog.event("update_install", "version" to readyVersion, "silent" to true, "via" to BoxKeeperInstall.VIA)
            BoxKeeperInstall.send(context, boxKeeper, file)
            ready = null
            return
        }
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(
                    PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED,
                )
            }
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val flags =
                PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            val done = PendingIntent.getBroadcast(
                context,
                id,
                Intent(context, UpdateInstallReceiver::class.java),
                flags,
            )
            EventLog.event("update_install", "version" to readyVersion, "silent" to canInstallSilently)
            session.commit(done.intentSender)
        }
        ready = null
    }

    /** Only devices at home have the hub: one that can't be reached just means not a developer device. */
    private suspend fun checkDeveloperIfHub() {
        if (!hub.enabled) return
        try {
            checkDeveloper(hub.url(http) + "/update/developers.json")
        } catch (e: IOException) {
            EventLog.error("update_developers_unreachable", e)
        }
    }

    private fun checkDeveloper(url: String) {
        val response = http.newCall(Request.Builder().url(url).build()).execute()
        val ids = response.use {
            if (it.code == 404) {
                null
            } else if (it.isSuccessful) {
                it.body.string()
            } else {
                return
            }
        }
        // The file is edited by hand on the Pi: a typo in it mustn't stop this device's update check.
        val now = try {
            ids != null && Json.parseToJsonElement(ids).jsonArray.any { it.jsonPrimitive.content == deviceId() }
        } catch (e: IllegalArgumentException) {
            EventLog.error("update_developers_unreadable", e)
            return
        }
        if (now != developer) EventLog.event("update_developer", "on" to now)
        developer = now
    }

    private fun installerOfRecord(): String? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        context.packageManager.getInstallSourceInfo(
            context.packageName,
        ).installingPackageName
    } else {
        null
    }

    private fun get(url: String) = http.newCall(Request.Builder().url(url).build()).execute().also {
        if (!it.isSuccessful) {
            it.close()
            throw IOException("HTTP ${it.code} for $url")
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * The update file (the class's doc has its shape), read into what a check needs: the one
     * place its fields are named. Writing the file is publish-update.sh's job, so this only has to cope
     * with it being missing a field or holding something else (an error page, a file being written):
     * everything that isn't an update file throws [IllegalArgumentException], the one failure [check]
     * reports as a failed look rather than crashing the app over.
     */
    private class UpdateInfo(val versionCode: Int, val versionName: String, val apk: String, val sha256: String) {
        companion object {
            fun parse(body: String): UpdateInfo {
                val json = Json.parseToJsonElement(body) as? JsonObject
                    ?: throw IllegalArgumentException("the update file isn't a JSON object")
                fun string(name: String): String = (json[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: throw IllegalArgumentException("the update file has no \"$name\"")
                return UpdateInfo(
                    versionCode = (json["versionCode"] as? JsonPrimitive)?.content?.toIntOrNull()
                        ?: throw IllegalArgumentException("the update file has no numeric \"versionCode\""),
                    versionName = string("versionName"),
                    apk = string("apk"),
                    sha256 = string("sha256"),
                )
            }
        }
    }

    companion object {
        /** The public releases the apps update from: one per app, its files replaced at each publish. */
        const val GITHUB = "https://github.com/ExpertLizard56/app-updates/releases/download"
    }
}
