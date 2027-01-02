package app.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.hub.ui.requestFocusWhenReady
import kotlinx.coroutines.launch

/** The search box and the microphone beside it: the keyboard only opens when Select is pressed on the box. */
@Composable
internal fun SearchBox(
    query: String,
    onQueryChange: (String) -> Unit,
    typing: Boolean,
    onStartTyping: () -> Unit,
    onStopTyping: () -> Unit,
    hadFocus: Boolean,
    onHadFocus: (Boolean) -> Unit,
    listening: Boolean,
    field: FocusRequester,
    mic: FocusRequester,
    firstResult: FocusRequester,
    hasResults: Boolean,
    onMicPressed: () -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    Row(
        // Down goes to the first thing found, not to a heading's button on the way.
        Modifier.widthIn(max = 700.dp).focusProperties { if (hasResults) down = firstResult },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The box shows what's typed or heard; the keyboard only opens when Select is
        // pressed on it, so arriving on it (or the search opening) doesn't pop it up.
        val boxModifier = Modifier
            .weight(1f)
            .border(2.dp, if (listening) LiveRed else Color.White, RoundedCornerShape(10.dp))
        if (typing) {
            SearchTextField(
                query,
                onQueryChange,
                hadFocus,
                onHadFocus,
                field,
                firstResult,
                hasResults,
                boxModifier,
                onStopped = onStopTyping,
            )
        } else {
            SearchQueryBox(query, listening, boxModifier, onOpen = onStartTyping)
        }
        Spacer(Modifier.width(12.dp))
        MicButton(listening, Modifier.focusRequester(mic)) {
            keyboard?.hide()
            onMicPressed()
        }
    }
}

/** The box while typing: the keyboard up, Search or Down into the results, Right to the microphone. */
@Composable
private fun SearchTextField(
    query: String,
    onQueryChange: (String) -> Unit,
    hadFocus: Boolean,
    onHadFocus: (Boolean) -> Unit,
    field: FocusRequester,
    firstResult: FocusRequester,
    hasResults: Boolean,
    boxModifier: Modifier,
    /** The keyboard was dismissed and focus left the box: back to just showing the query. */
    onStopped: () -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        textStyle = TextStyle(color = Color.White, fontSize = 22.sp),
        cursorBrush = SolidColor(Color.White),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(
            onSearch = {
                keyboard?.hide()
                if (hasResults) {
                    firstResult.requestFocus()
                } else {
                    scope.launch { firstResult.requestFocusWhenReady(maxFrames = 30) }
                }
            },
        ),
        modifier = boxModifier
            .focusRequester(field)
            .onFocusChanged {
                if (it.isFocused) {
                    onHadFocus(true)
                } else if (hadFocus) {
                    onStopped()
                }
            }
            // With the keyboard closed: Down into the results, Right to the microphone
            // (the box would otherwise keep them for moving its cursor).
            .onPreviewKeyEvent {
                if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (it.key) {
                    Key.DirectionDown -> {
                        focusManager.moveFocus(FocusDirection.Down)
                        true
                    }

                    Key.DirectionRight -> {
                        focusManager.moveFocus(FocusDirection.Right)
                        true
                    }

                    else -> false
                }
            }
            .padding(horizontal = 16.dp, vertical = 10.dp),
    )
    LaunchedEffect(Unit) {
        field.requestFocusWhenReady()
        keyboard?.show()
    }
}

/** The box while not typing: what was typed or heard, or what to do to start. */
@Composable
private fun SearchQueryBox(query: String, listening: Boolean, boxModifier: Modifier, onOpen: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        boxModifier
            .onFocusChanged { focused = it.isFocused }
            .background(if (focused) Color(0x33FFFFFF) else Color.Transparent, RoundedCornerShape(10.dp))
            .clickable(onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(
            query.ifEmpty { if (listening) "Listening\u2026" else "Press Select to type" },
            color = if (query.isEmpty()) Dim else Color.White,
            fontSize = 22.sp,
            maxLines = 1,
        )
    }
}
