package app.tv.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.tv.material3.Icon
import app.hub.diagnostics.EventLog
import kotlinx.coroutines.launch

/** Searching by voice: whether it's listening, and what to say about it. */
internal class VoiceSearch(private val on: State<Boolean>, private val says: State<String?>, val press: () -> Unit) {
    val listening: Boolean get() = on.value
    val note: String? get() = says.value
}

/**
 * The system's speech recogniser, listening in the background, so what's said is typed into the
 * search box as it's heard. (Google TV's voice screen drew a second search bar and microphone over
 * this one: Sep 27.) [VoiceSearch.press] starts it, or stops it; [onHeard] runs when a result is in.
 */
@Composable
internal fun rememberVoiceSearch(query: () -> String, onQuery: (String) -> Unit, onHeard: () -> Unit): VoiceSearch {
    val context = LocalContext.current
    val listening = remember { mutableStateOf(false) }
    val note = remember { mutableStateOf<String?>(null) }
    val recognizer = remember {
        if (SpeechRecognizer.isRecognitionAvailable(context)) SpeechRecognizer.createSpeechRecognizer(context) else null
    }
    DisposableEffect(recognizer) { onDispose { recognizer?.destroy() } }
    val start = {
        listenWith(
            recognizer,
            context,
            query = query,
            onQuery = onQuery,
            onListening = { listening.value = it },
            onNote = { note.value = it },
            onHeard = onHeard,
        )
    }
    // The microphone is asked for the first time it's used; the person answers Android's prompt.
    val askMicrophone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            start()
        } else {
            note.value =
                "TV isn't allowed to use the microphone. Allow it in the TV's app settings to search by voice."
        }
    }
    return VoiceSearch(listening, note) {
        pressMicrophone(
            recognizer,
            listening.value,
            context,
            onStart = start,
            onAskPermission = { askMicrophone.launch(Manifest.permission.RECORD_AUDIO) },
        )
    }
}

/** What the recogniser heard, if anything: the best of its results. */
private fun heard(bundle: Bundle?): String? =
    bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }

/** What to say when the recogniser gives up. */
private fun errorNote(error: Int): String = when (error) {
    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
        "Didn't catch that. Press the microphone and try again."

    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "TV isn't allowed to use the microphone"

    else -> "Voice search didn't work (error $error)"
}

/**
 * Listens with [recognizer] and types what's heard through [onQuery] as it comes, reporting
 * whether it's listening and what went wrong; [onHeard] runs when a result is in.
 */
private fun listenWith(
    recognizer: SpeechRecognizer?,
    context: Context,
    query: () -> String,
    onQuery: (String) -> Unit,
    onListening: (Boolean) -> Unit,
    onNote: (String?) -> Unit,
    onHeard: () -> Unit,
) {
    val r = recognizer ?: run {
        onNote("Voice search isn't available on this box")
        return
    }
    r.setRecognitionListener(
        object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                onListening(true)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                heard(partialResults)?.let(onQuery)
            }

            override fun onResults(results: Bundle?) {
                onListening(false)
                heard(results)?.let(onQuery)
                EventLog.event("voice_search", "heard" to query().take(60))
                onHeard()
            }

            override fun onError(error: Int) {
                onListening(false)
                onNote(errorNote(error))
                EventLog.event("voice_search_failed", "error" to error)
            }

            // Only what was heard and what went wrong matter; the listener's other moments are noise here.
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        },
    )
    onNote(null)
    onListening(true)
    r.startListening(
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName),
    )
}

/** The microphone: stop listening, start it, or ask for the microphone the first time. */
private fun pressMicrophone(
    recognizer: SpeechRecognizer?,
    listening: Boolean,
    context: Context,
    onStart: () -> Unit,
    onAskPermission: () -> Unit,
) {
    when {
        listening -> recognizer?.stopListening()

        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED -> onStart()

        else -> onAskPermission()
    }
}

/** The microphone next to the search box: speak instead of typing. */
@Composable
internal fun MicButton(listening: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier
            .size(52.dp)
            .onFocusChanged { focused = it.isFocused }
            // Red while listening; pressing it again stops.
            .background(
                if (listening) {
                    LiveRed
                } else if (focused) {
                    FocusedBackground
                } else {
                    Color(0xFF2E353D)
                },
                CircleShape,
            )
            // Round all through: the focus glow showed as a square on the info box's colour.
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Filled.Mic,
            contentDescription = "Voice search",
            tint = if (focused && !listening) FocusedText else Color.White,
        )
    }
}
