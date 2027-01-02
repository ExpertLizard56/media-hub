package app.hub.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.hardware.display.DisplayManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import android.view.Display
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import java.time.Instant

/**
 * The device itself (a TV box or a phone; both apps use this), for the event log: what it is (once at start-up), and what changes under the
 * app while it runs: the network, the TV's display mode, where the sound goes, memory running
 * low. Also why the app last ended, when Android knows (a crash, a freeze, a low-memory kill),
 * and a crash's stack as it happens, so a box at someone else's house can be diagnosed.
 */
object DeviceReport {
    private val main = Handler(Looper.getMainLooper())

    private var appVersion = ""
    private var appCode = 0

    /** Once, from the app's onCreate, with the app's own version (BuildConfig). */
    fun start(context: Context, appVersion: String, appCode: Int) {
        this.appVersion = appVersion
        this.appCode = appCode
        val app = context.applicationContext
        installCrashLogging()
        logDevice(app)
        logDisplay(app)
        logAudioOutputs(app)
        logPreviousExits(app)
        watchNetwork(app)
        watchDisplay(app)
        watchAudioOutputs(app)
    }

    /** Memory running low, from Application.onTrimMemory: the level says how bad. */
    fun onTrimMemory(context: Context, level: Int) {
        val memory = memoryInfo(context)
        EventLog.event(
            "memory_trim",
            "level" to level,
            "avail_mb" to memory.availMem / MB,
            "low" to memory.lowMemory,
            "app_heap_mb" to Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) / MB },
        )
    }

    private fun logDevice(context: Context) {
        val memory = memoryInfo(context)
        val storage = StatFs(context.filesDir.path)
        EventLog.event(
            "device_info",
            "app_version" to appVersion,
            "app_code" to appCode,
            "maker" to Build.MANUFACTURER,
            "model" to Build.MODEL,
            "device" to Build.DEVICE,
            "android" to Build.VERSION.RELEASE,
            "sdk" to Build.VERSION.SDK_INT,
            "build" to Build.DISPLAY,
            "security_patch" to Build.VERSION.SECURITY_PATCH,
            "abi" to Build.SUPPORTED_ABIS.firstOrNull(),
            "cores" to Runtime.getRuntime().availableProcessors(),
            "ram_mb" to memory.totalMem / MB,
            "ram_avail_mb" to memory.availMem / MB,
            "low_ram_device" to (context.getSystemService(ActivityManager::class.java)?.isLowRamDevice ?: false),
            "app_heap_max_mb" to Runtime.getRuntime().maxMemory() / MB,
            "storage_free_mb" to storage.availableBytes / MB,
            "uptime_h" to SystemClock.elapsedRealtime() / 3_600_000,
        )
    }

    private fun memoryInfo(context: Context) = ActivityManager.MemoryInfo().also {
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(it)
    }

    // --- Crashes and past exits ---

    private fun installCrashLogging() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // Written before the process goes: the log's writer thread wouldn't get to it.
            EventLog.eventNow(
                "crash",
                "thread" to thread.name,
                "error" to "${error::class.qualifiedName}: ${error.message}",
                "cause" to error.cause?.let { "${it::class.qualifiedName}: ${it.message}" },
                "stack" to stackOf(error),
            )
            previous?.uncaughtException(thread, error)
        }
    }

    private fun stackOf(error: Throwable): String {
        val root = generateSequence(error) { it.cause }.last()
        return (
            error.stackTrace.take(
                STACK_FRAMES,
            ) + if (root !== error) root.stackTrace.take(STACK_FRAMES) else emptyList()
            )
            .joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
    }

    /**
     * Why the app's process ended before (Android 11+): each exit not logged yet, including the
     * ones the app couldn't see coming, like being frozen too long (ANR) or killed for memory.
     */
    private fun logPreviousExits(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) logExitsSince(context)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun logExitsSince(context: Context) {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return
        val prefs = context.getSharedPreferences("diagnostics", Context.MODE_PRIVATE)
        val loggedThrough = prefs.getLong(KEY_EXITS_LOGGED_THROUGH, 0)
        val exits = runCatching {
            manager.getHistoricalProcessExitReasons(
                context.packageName,
                0,
                10,
            )
        }.getOrDefault(emptyList())
            .filter { it.timestamp > loggedThrough }
            .sortedBy { it.timestamp }
        for (exit in exits) {
            EventLog.event(
                "previous_exit",
                "at" to Instant.ofEpochMilli(exit.timestamp),
                "reason" to exitReason(exit.reason),
                "description" to exit.description,
                "importance" to exit.importance,
                "pss_mb" to exit.pss / 1024,
                "rss_mb" to exit.rss / 1024,
                "status" to exit.status,
            )
        }
        exits.lastOrNull()?.let { last -> prefs.edit { putLong(KEY_EXITS_LOGGED_THROUGH, last.timestamp) } }
    }

    /** Why the app ended without being asked to: a crash, a freeze, too little memory. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun exitReason(reason: Int) = when (reason) {
        ApplicationExitInfo.REASON_ANR -> "anr"
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native_crash"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
        ApplicationExitInfo.REASON_SIGNALED -> "signaled"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive_resources"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "init_failure"
        ApplicationExitInfo.REASON_FREEZER -> "frozen"
        else -> otherExitReason(reason) ?: "code_$reason"
    }

    /** The rest: ended by a person, or by an install or Android's own tidy-up; null for any other reason. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun otherExitReason(reason: Int) = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "exited"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "user_stopped"
        ApplicationExitInfo.REASON_USER_STOPPED -> "user_stopped"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission_change"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency_died"
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "package_changed"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "updated"
        ApplicationExitInfo.REASON_OTHER -> "other"
        else -> null
    }

    // --- Network ---

    /**
     * Two views of the network: "network" is the one the app's traffic uses (on a box running
     * Tailscale, the VPN), "network_link" is the physical connection under it, with the Wi-Fi's
     * band, speed and signal.
     */
    private fun watchNetwork(context: Context) {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return
        connectivity.registerDefaultNetworkCallback(NetworkLogger("network", connectivity), main)
        val physical = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        connectivity.registerNetworkCallback(physical, NetworkLogger("network_link", connectivity), main)
    }

    private class NetworkLogger(private val event: String, private val connectivity: ConnectivityManager) :
        ConnectivityManager.NetworkCallback() {
        private var last: String? = null

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val fields = networkFields(caps, connectivity.getLinkProperties(network))
            // Wi-Fi signal moves all the time: logged when the connection itself changes, not each wobble.
            val key = fields.filter { it.first in KEY_NETWORK_FIELDS }.toString()
            if (key == last) return
            last = key
            EventLog.event(event, *fields.toTypedArray())
        }

        override fun onLost(network: Network) {
            last = null
            EventLog.event("${event}_lost")
        }
    }

    private fun networkFields(caps: NetworkCapabilities, link: LinkProperties?): List<Pair<String, Any?>> {
        val transport = TRANSPORTS.filter { caps.hasTransport(it.key) }.values.joinToString("+").ifEmpty { "other" }
        val wifi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) caps.transportInfo as? WifiInfo else null
        return listOfNotNull(
            "transport" to transport,
            "validated" to caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            "down_kbps" to caps.linkDownstreamBandwidthKbps,
            "up_kbps" to caps.linkUpstreamBandwidthKbps,
            wifi?.let { "wifi_mhz" to it.frequency },
            wifi?.let { "wifi_link_mbps" to it.linkSpeed },
            wifi?.let { "wifi_rssi" to it.rssi },
            caps.signalStrength.takeIf {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    it != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED
            }
                ?.let { "signal" to it },
            link?.let {
                "address" to
                    it.linkAddresses.firstOrNull { a -> a.address.address.size == 4 }?.address?.hostAddress
            },
            link?.let { "dns" to it.dnsServers.joinToString(",") { d -> d.hostAddress.orEmpty() } },
        )
    }

    // --- Display ---

    private var lastDisplay: String? = null

    /** The display's mode, when it changes (a phone reports "changed" for every rotation; those aren't). */
    private fun logDisplay(context: Context) {
        val display = context.getSystemService(
            DisplayManager::class.java,
        )?.getDisplay(Display.DEFAULT_DISPLAY) ?: return
        val mode = display.mode
        val hdr = display.hdrCapabilities?.supportedHdrTypes?.joinToString(",") { hdrName(it) }
        val fields = arrayOf(
            "mode" to "${mode.physicalWidth}x${mode.physicalHeight}@${"%.2f".format(mode.refreshRate)}",
            "modes" to display.supportedModes.joinToString(
                ",",
            ) { "${it.physicalWidth}x${it.physicalHeight}@${"%.0f".format(it.refreshRate)}" },
            "hdr" to hdr?.ifEmpty { "none" },
        )
        val key = fields.contentToString()
        if (key == lastDisplay) return
        lastDisplay = key
        EventLog.event("display", *fields)
    }

    private fun hdrName(type: Int) = when (type) {
        Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "dolby_vision"
        Display.HdrCapabilities.HDR_TYPE_HDR10 -> "hdr10"
        Display.HdrCapabilities.HDR_TYPE_HLG -> "hlg"
        Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> "hdr10+"
        else -> "type_$type"
    }

    private fun watchDisplay(context: Context) {
        context.getSystemService(
            DisplayManager::class.java,
        )?.registerDisplayListener(
            object : DisplayManager.DisplayListener {
                override fun onDisplayChanged(displayId: Int) {
                    if (displayId == Display.DEFAULT_DISPLAY) logDisplay(context)
                }

                // A display coming or going doesn't change the picture's mode, so there's nothing to log.
                override fun onDisplayAdded(displayId: Int) = Unit
                override fun onDisplayRemoved(displayId: Int) = Unit
            },
            main,
        )
    }

    // --- Sound output ---

    /** Where the sound can go (HDMI, ARC, Bluetooth…) and what each takes: channels and formats. */
    private fun logAudioOutputs(context: Context) {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        for (device in audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            EventLog.event(
                "audio_output",
                "type" to audioType(device.type),
                "name" to device.productName,
                "channels" to device.channelCounts.maxOrNull(),
                "rates" to device.sampleRates.joinToString(","),
                "formats" to device.encodings.joinToString(",") { encodingName(it) },
            )
        }
    }

    private fun watchAudioOutputs(context: Context) {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        audio.registerAudioDeviceCallback(
            object : AudioDeviceCallback() {
                private var initial = true

                override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
                    // Called once straight away with every device, already logged at start-up.
                    if (initial) {
                        initial = false
                        return
                    }
                    added.filter { it.isSink }.forEach {
                        EventLog.event(
                            "audio_output_added",
                            "type" to audioType(it.type),
                            "name" to it.productName,
                        )
                    }
                }

                override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
                    removed.filter { it.isSink }.forEach {
                        EventLog.event(
                            "audio_output_removed",
                            "type" to audioType(it.type),
                            "name" to it.productName,
                        )
                    }
                }
            },
            main,
        )
    }

    private fun audioType(type: Int) = when (type) {
        AudioDeviceInfo.TYPE_HDMI -> "hdmi"
        AudioDeviceInfo.TYPE_HDMI_ARC -> "hdmi_arc"
        AudioDeviceInfo.TYPE_HDMI_EARC -> "hdmi_earc"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "bluetooth"
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "bluetooth_le"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired_headphones"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "earpiece"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "speaker"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "usb"
        AudioDeviceInfo.TYPE_LINE_DIGITAL -> "spdif"
        AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "remote_submix"
        AudioDeviceInfo.TYPE_FM -> "fm"
        else -> "type_$type"
    }

    private fun encodingName(encoding: Int) = when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> "pcm16"
        AudioFormat.ENCODING_PCM_FLOAT -> "pcm_float"
        AudioFormat.ENCODING_AC3 -> "ac3"
        AudioFormat.ENCODING_E_AC3 -> "eac3"
        AudioFormat.ENCODING_E_AC3_JOC -> "eac3_joc"
        AudioFormat.ENCODING_DTS -> "dts"
        AudioFormat.ENCODING_DTS_HD -> "dts_hd"
        AudioFormat.ENCODING_DOLBY_TRUEHD -> "truehd"
        AudioFormat.ENCODING_AAC_LC -> "aac"
        AudioFormat.ENCODING_IEC61937 -> "iec61937"
        else -> "enc_$encoding"
    }

    private const val MB = 1024L * 1024
    private const val STACK_FRAMES = 12
    private const val KEY_EXITS_LOGGED_THROUGH = "exits_logged_through"
    private val TRANSPORTS = mapOf(
        NetworkCapabilities.TRANSPORT_VPN to "vpn",
        NetworkCapabilities.TRANSPORT_ETHERNET to "ethernet",
        NetworkCapabilities.TRANSPORT_WIFI to "wifi",
    )

    /** What makes a network change worth a line (not the signal's every wobble). */
    private val KEY_NETWORK_FIELDS = setOf("transport", "validated", "wifi_mhz", "address")
}
