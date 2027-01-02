package app.tv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.SettingsInputAntenna
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.hub.ui.onKeyDown
import app.tv.hub.LoginShare
import app.tv.settings.Tuner
import app.tv.settings.XtreamCredentials
import kotlinx.coroutines.launch

/**
 * Settings, M3U Playlist or HDHomeRun (Oct 12): what's added, to change or remove, in the Settings
 * box and headed like the others. Add checks it, saves it and loads the channels again; Back or Left closes it.
 */
@Composable
fun AddressPanel(
    icon: ImageVector,
    title: String,
    hint: String,
    label: String,
    /** What's added now, said plainly; null if nothing is. */
    current: String?,
    currentAddress: String?,
    onAdd: (String) -> Unit,
    onRemove: () -> Unit,
    onClose: () -> Unit,
) {
    Column(
        Modifier
            .onKeyDown(Key.DirectionLeft, onClose)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(14.dp))
            Text(title, color = Color.White, fontSize = 20.sp)
        }
        if (current != null) Text(current, color = Color.White, fontSize = 16.sp)
        AddressFields(hint, label, currentAddress, onAdd, initialFocus = true)
        if (current != null) Button(onClick = onRemove, modifier = Modifier.onTap(onTap = onRemove)) { Text("Remove") }
    }
}

/** Settings, M3U Playlist. */
@Composable
fun PlaylistPanel(current: String?, onAdd: (String) -> Unit, onRemove: () -> Unit, onClose: () -> Unit) = AddressPanel(
    Icons.Filled.PlaylistPlay, "M3U Playlist", PLAYLIST_HINT, "Playlist link",
    current?.let { "Added: $it" }, current, onAdd, onRemove, onClose,
)

/** Settings, HDHomeRun. */
@Composable
fun TunerPanel(current: Tuner?, onAdd: (String) -> Unit, onRemove: () -> Unit, onClose: () -> Unit) = AddressPanel(
    Icons.Filled.SettingsInputAntenna, "HDHomeRun", TUNER_HINT, "Tuner address",
    current?.let {
        if (it.throughHub) "Added: ${it.url}, through the Media Hub" else "Added: ${it.url}"
    },
    current?.url, onAdd, onRemove, onClose,
)

/**
 * Settings, Xtream Codes (Oct 3; named by its method, Oct 12): the login as saved, to change, in the Settings box
 * and headed like the others. Connect saves it and loads the channels again; Back or Left closes it.
 */
@Composable
fun ProviderPanel(
    initial: XtreamCredentials?,
    onSubmit: (server: String, username: String, password: String) -> Unit,
    onClose: () -> Unit,
) {
    var server by rememberSaveable { mutableStateOf(initial?.serverUrl.orEmpty()) }
    var username by rememberSaveable { mutableStateOf(initial?.username.orEmpty()) }
    var password by rememberSaveable { mutableStateOf(initial?.password.orEmpty()) }
    Column(
        Modifier
            .onKeyDown(Key.DirectionLeft, onClose)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Filled.AccountCircle,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.width(14.dp))
            Text("Xtream Codes", color = Color.White, fontSize = 20.sp)
        }
        Text("Your server, username and password", color = Dim, fontSize = 14.sp)
        ProviderFields(server, username, password, { server = it }, { username = it }, { password = it }, onSubmit)
    }
}

/**
 * Settings, Media Hub (Nov 9): the hub this app uses, joined by its address and install code (shared HubSettings,
 * the hub's /pair/). Connect pairs and the app starts again with it; Back or Left closes it.
 */
@Composable
fun HubPanel(
    /** The hub in use now, said plainly; null if none. */
    current: String?,
    /** Whether it gives this device On Demand, said plainly. */
    onDemand: String?,
    onConnect: suspend (address: String, installCode: String) -> String?,
    onForget: () -> Unit,
    onClose: () -> Unit,
) {
    var address by rememberSaveable { mutableStateOf("") }
    var installCode by rememberSaveable { mutableStateOf("") }
    var said by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun connect() {
        if (busy) return
        busy = true
        said = "Connecting…"
        scope.launch {
            said = onConnect(address, installCode)
            busy = false
        }
    }
    Column(
        Modifier
            .onKeyDown(Key.DirectionLeft, onClose)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Hub, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(14.dp))
            Text("Media Hub", color = Color.White, fontSize = 20.sp)
        }
        Text(current ?: "Not connected", color = Color.White, fontSize = 16.sp)
        if (current != null && onDemand != null) Text(onDemand, color = Dim, fontSize = 14.sp)
        Text(
            "Your Media Hub's address and install code, both shown on the Media Hub's own page.",
            color = Dim,
            fontSize = 14.sp,
        )
        TvTextField("Hub address", address, { address = it }, KeyboardType.Uri, initialFocus = true)
        TvTextField("Install code", installCode, { installCode = it }, KeyboardType.Text)
        val ready = address.isNotBlank() && installCode.isNotBlank() && !busy
        Button(
            onClick = ::connect,
            enabled = ready,
            modifier = Modifier.onTap { if (ready) connect() },
        ) { Text("Connect") }
        said?.let { Text(it, color = Color.White, fontSize = 16.sp) }
        if (current != null) {
            Button(onClick = onForget, modifier = Modifier.onTap(onTap = onForget)) { Text("Disconnect") }
        }
    }
}

/** Why a sent login wasn't taken (SourceSettings.takeLogin). */
internal const val CODE_NEEDS_HUB =
    "The login travels through your Media Hub: connect this device to it first, in Settings, Sources, Media Hub."
internal const val CODE_REFUSED =
    "That code didn't work. Codes last 10 minutes and work once: send a new one from the other device."

/**
 * Settings, Sources, From another device (Dec 24; on the start's login screen before, which is gone):
 * the logins from a device that has them, by the code it shows (LoginShare). Back or Left closes it.
 */
@Composable
fun FromDevicePanel(hubConnected: Boolean, onTake: suspend (code: String) -> String?, onClose: () -> Unit) {
    var code by rememberSaveable { mutableStateOf("") }
    var said by rememberSaveable { mutableStateOf(if (hubConnected) null else CODE_NEEDS_HUB) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // A tap can arrive as both a click and a tap (the phone asked twice, Oct 1): take once.
    fun take() {
        if (busy) return
        busy = true
        said = "Getting the login…"
        scope.launch {
            said = onTake(code)
            busy = false
        }
    }
    Column(
        Modifier
            .onKeyDown(Key.DirectionLeft, onClose)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Devices, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(14.dp))
            Text("From another device", color = Color.White, fontSize = 20.sp)
        }
        Text(
            "On a device that has your channels, open Settings and choose Send login to another device, " +
                "then enter the code it shows.",
            color = Dim,
            fontSize = 14.sp,
        )
        // Capitals, with the dash put in, as the other device shows it ("K7QM-2XPA"; Oct 3).
        // A password keyboard: no word suggestions, which held letters back while the box rewrote
        // them in capitals and lost every one after the first. The code still shows as typed.
        TvTextField(
            "Code",
            code,
            { code = LoginShare.normalize(it).take(LoginShare.CODE_LENGTH) },
            KeyboardType.Password,
            initialFocus = true,
            code = true,
        )
        val ready = code.length == LoginShare.CODE_LENGTH && !busy
        Button(
            onClick = ::take,
            enabled = ready,
            modifier = Modifier.onTap { if (ready) take() },
        ) { Text("Get login") }
        said?.let { Text(it, color = Color.White, fontSize = 16.sp) }
    }
}
