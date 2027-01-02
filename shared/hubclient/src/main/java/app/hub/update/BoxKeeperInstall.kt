package app.hub.update

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import app.hub.diagnostics.EventLog
import java.io.File

/**
 * Updates through Box Keeper (Nov 9): on a box with Box Keeper (its older name, net.hensley.tvlink, or the public
 * StreamBox Keeper), the app hands its downloaded update to Box Keeper, which installs it through the box's own
 * ADB. Android counts that as an ADB install, which Google's developer verification for sideloaded apps (worldwide
 * from 2027, TVs included) doesn't apply to, so the apps keep updating on anyone's box, at home or away. Box Keeper
 * installs only the asking app's own update, signed with the same key (its InstallFor).
 *
 * Box Keeper answers through [UpdateInstallReceiver] like Android's installer, with "via" = "boxkeeper". A failure
 * (its ADB not allowed on that box, or switched off) leaves Box Keeper out for a day and the app updates its own way.
 */
internal object BoxKeeperInstall {
    private const val ACTION = "io.github.expertlizard56.streamingboxkeeper.INSTALL_UPDATE"
    private const val EXTRA_REPLY = "reply"
    const val EXTRA_VIA = "via"
    const val VIA = "boxkeeper"
    private val PACKAGES = listOf("net.hensley.tvlink", "io.github.expertlizard56.streamingboxkeeper")
    private const val PREFS = "box_keeper_install"
    private const val FAILED_AT = "failedAt"
    private const val SKIP_AFTER_FAILURE_MS = 24 * 3_600_000L

    /** Box Keeper's receiver for updates, if it's on this device and hasn't failed in the last day. */
    fun find(context: Context): ComponentName? {
        val failedAt = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(FAILED_AT, 0)
        if (System.currentTimeMillis() - failedAt < SKIP_AFTER_FAILURE_MS) return null
        return PACKAGES.firstNotNullOfOrNull { pkg ->
            val receivers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.queryBroadcastReceivers(
                    Intent(ACTION).setPackage(pkg),
                    android.content.pm.PackageManager.ResolveInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.queryBroadcastReceivers(Intent(ACTION).setPackage(pkg), 0)
            }
            receivers.firstOrNull()?.activityInfo?.let { ComponentName(it.packageName, it.name) }
        }
    }

    /** Hands [apk] to Box Keeper ([to]); the answer comes to [UpdateInstallReceiver]. */
    fun send(context: Context, to: ComponentName, apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        context.grantUriPermission(to.packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        val reply = PendingIntent.getBroadcast(context, 0, Intent(context, UpdateInstallReceiver::class.java), flags)
        context.sendBroadcast(
            Intent(ACTION)
                .setComponent(to)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra(EXTRA_REPLY, reply),
        )
    }

    /** Box Keeper couldn't install it: the app installs its own way for the next day. */
    fun failed(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(FAILED_AT, System.currentTimeMillis()).apply()
        EventLog.event("update_boxkeeper_skipped_for_a_day")
    }
}
