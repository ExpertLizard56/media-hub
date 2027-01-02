package app.tv.ui.ondemand

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import app.hub.diagnostics.EventLog

/** What plays a trailer on a TV, the first one installed: SmartTube, then YouTube. */
private val TV_APPS = listOf("org.smarttube.stable", "com.google.android.youtube.tv")

/**
 * Opens a trailer's YouTube [address]: on a TV in one of [TV_APPS], on a phone or tablet in the YouTube
 * app, or where there's none in whatever opens web pages. False if nothing here can.
 */
internal fun openTrailer(context: Context, address: String): Boolean {
    val view = Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE)
    val intents = if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) {
        // By name: Android doesn't count SmartTube as YouTube's app, and would open a web browser, where
        // a remote can't get back from the trailer.
        TV_APPS.map { Intent(view).setPackage(it) }
    } else {
        // Asked for without browsers first: with one installed Android would ask which app to use.
        val app = Intent(view).takeIf { Build.VERSION.SDK_INT >= 30 }?.addFlags(Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER)
        listOfNotNull(app, view)
    }
    for (intent in intents) {
        val inApp = intent !== view
        try {
            context.startActivity(intent)
            EventLog.event("trailer_opened", "address" to address, "in_app" to inApp, "app" to intent.`package`)
            return true
        } catch (e: ActivityNotFoundException) {
            EventLog.event("trailer_not_opened", "address" to address, "in_app" to inApp, "app" to intent.`package`, "error" to e.message)
        }
    }
    return false
}
