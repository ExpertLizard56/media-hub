package app.hub.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat
import app.hub.diagnostics.EventLog

/**
 * Android's answer to an update install ([Updater.install]), or Box Keeper's ([BoxKeeperInstall]; a failure there
 * leaves Box Keeper out for a day). When it needs a person to confirm
 * (the first update on a device), its confirmation screen is shown; failures are logged.
 * Success usually isn't heard: the app is replaced, and closed, as it finishes.
 */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                EventLog.event("update_confirm_shown")
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                    ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ?.let(context::startActivity)
            }

            PackageInstaller.STATUS_SUCCESS -> EventLog.event("update_installed")

            else -> {
                val via = intent.getStringExtra(BoxKeeperInstall.EXTRA_VIA)
                EventLog.event(
                    "update_install_failed",
                    "status" to status,
                    "message" to intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
                    "via" to via,
                )
                if (via == BoxKeeperInstall.VIA) BoxKeeperInstall.failed(context)
            }
        }
    }
}
