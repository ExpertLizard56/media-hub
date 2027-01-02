package app.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * The app with no Media Hub yet (Nov 9: the apps carry none built in): its address and install code, then Connect.
 * [onConnect] pairs (shared HubSettings) and starts the app again with it, or says what went wrong.
 */
@Composable
fun ConnectHubScreen(onConnect: suspend (address: String, installCode: String) -> String?) {
    var address by rememberSaveable { mutableStateOf("") }
    var installCode by rememberSaveable { mutableStateOf("") }
    var said by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ready = address.isNotBlank() && installCode.isNotBlank() && !busy
    Column(
        Modifier
            .fillMaxSize()
            .background(MusicColors.background)
            .verticalScroll(rememberScrollState())
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Text("Connect to your Media Hub", color = Color.White, fontSize = 26.sp)
        Text(
            "Your music lives on your Media Hub. Type its address and install code, both shown on the Media Hub's " +
                "own page.",
            color = MusicColors.subtext,
            fontSize = 15.sp,
            modifier = Modifier.widthIn(max = 480.dp),
        )
        OutlinedTextField(
            address,
            { address = it },
            singleLine = true,
            label = { Text("Hub address") },
            placeholder = { Text("homeassistant.local") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(),
        )
        OutlinedTextField(
            installCode,
            { installCode = it },
            singleLine = true,
            label = { Text("Install code") },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(),
        )
        Button(
            enabled = ready,
            onClick = {
                busy = true
                said = "Connecting…"
                scope.launch {
                    said = onConnect(address, installCode)
                    busy = false
                }
            },
        ) { Text("Connect") }
        said?.let { Text(it, color = Color.White, fontSize = 15.sp) }
    }
}
