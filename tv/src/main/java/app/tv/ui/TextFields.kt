package app.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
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
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.tv.hub.LoginShare

internal const val PLAYLIST_HINT = "A playlist link (M3U) from your server or service."
internal const val TUNER_HINT = "Your antenna tuner's address on the home network, like 192.168.1.50."

/** An address or link to type, and Add. */
@Composable
internal fun AddressFields(
    hint: String,
    label: String,
    initial: String?,
    onAdd: (String) -> Unit,
    /** On a panel of its own: the box has the highlight as it opens. */
    initialFocus: Boolean = false,
) {
    var address by rememberSaveable { mutableStateOf(initial.orEmpty()) }
    Text(hint, color = Dim, fontSize = 14.sp)
    TvTextField(label, address, { address = it }, KeyboardType.Uri, initialFocus = initialFocus)
    val ready = address.isNotBlank()
    Button(
        onClick = { onAdd(address) },
        enabled = ready,
        modifier = Modifier.onTap { if (ready) onAdd(address) },
    ) { Text("Add") }
}

/** The provider's address, username and password, and Connect. */
@Composable
internal fun ProviderFields(
    server: String,
    username: String,
    password: String,
    onServer: (String) -> Unit,
    onUsername: (String) -> Unit,
    onPassword: (String) -> Unit,
    onSubmit: (server: String, username: String, password: String) -> Unit,
) {
    TvTextField("Server URL", server, onServer, KeyboardType.Uri, initialFocus = true)
    TvTextField("Username", username, onUsername, KeyboardType.Text)
    TvTextField("Password", password, onPassword, KeyboardType.Password, isPassword = true)
    val ready = server.isNotBlank() && username.isNotBlank() && password.isNotBlank()
    Button(
        onClick = { onSubmit(server, username, password) },
        enabled = ready,
        modifier = Modifier.onTap { if (ready) onSubmit(server, username, password) },
    ) { Text("Connect") }
}

/**
 * A text field that behaves like a TV control: the D-pad moves past it freely, and the
 * keyboard only opens when Select is pressed on it. The keyboard's next key (→|) closes
 * it and moves on to the next control; Back closes it and stays put.
 */
@Composable
internal fun TvTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    keyboardType: KeyboardType,
    isPassword: Boolean = false,
    initialFocus: Boolean = false,
    /** A login code: typed in capitals, shown with a dash in the middle. */
    code: Boolean = false,
) {
    var editing by remember { mutableStateOf(false) }
    // Where focus goes when editing ends: null = wherever the D-pad took it, else back here.
    var afterEdit by remember { mutableStateOf<FocusDirection?>(null) }
    val displayFocus = remember { FocusRequester() }
    val editFocus = remember { FocusRequester() }

    fun finishEditing(then: FocusDirection) {
        afterEdit = then
        editing = false
    }

    Column {
        Text(label, color = Dim, fontSize = 14.sp)
        Spacer(Modifier.height(4.dp))
        if (editing) {
            TvTextFieldEditing(
                value,
                onValueChange,
                keyboardType,
                isPassword,
                code,
                editFocus,
                onFinish = ::finishEditing,
                onFocusLost = { editing = false },
            )
        } else {
            TvTextFieldDisplay(
                value,
                isPassword,
                code,
                displayFocus,
                initialFocus,
                afterEdit,
                onEdit = { editing = true },
                onAfterEditDone = { afterEdit = null },
            )
        }
    }
}

/** "K7QM2XPA" as "K7QM-2XPA": the dash after the first half, once there's more. */
private fun withCodeDash(code: String) = if (code.length > LoginShare.CODE_LENGTH / 2) {
    code.substring(
        0,
        LoginShare.CODE_LENGTH / 2,
    ) + "-" + code.substring(LoginShare.CODE_LENGTH / 2)
} else {
    code
}

/** Shows a login code with its dash while the typed text stays without it, so the cursor keeps its place. */
private val CodeDash = VisualTransformation { text ->
    val half = LoginShare.CODE_LENGTH / 2
    TransformedText(
        AnnotatedString(withCodeDash(text.text)),
        object : OffsetMapping {
            override fun originalToTransformed(offset: Int) = if (offset > half) offset + 1 else offset
            override fun transformedToOriginal(offset: Int) = if (offset > half) offset - 1 else offset
        },
    )
}

/** The field while it is being typed in: the keyboard up, D-pad Up and Down ending the edit. */
@Composable
private fun TvTextFieldEditing(
    value: String,
    onValueChange: (String) -> Unit,
    keyboardType: KeyboardType,
    isPassword: Boolean,
    code: Boolean,
    editFocus: FocusRequester,
    /** The edit is over: where the D-pad should go next (Enter: back to this field). */
    onFinish: (FocusDirection) -> Unit,
    /** Focus moved away after the keyboard was dismissed: just stop editing, don't pull focus back. */
    onFocusLost: () -> Unit,
) {
    var hadFocus by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = TextStyle(color = Color.White, fontSize = 20.sp),
        cursorBrush = SolidColor(Color.White),
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboardType,
            imeAction = ImeAction.Next,
            autoCorrectEnabled = false,
            capitalization = if (code) KeyboardCapitalization.Characters else KeyboardCapitalization.None,
        ),
        keyboardActions = KeyboardActions(onAny = { onFinish(FocusDirection.Down) }),
        visualTransformation = when {
            isPassword -> PasswordVisualTransformation()
            code -> CodeDash
            else -> VisualTransformation.None
        },
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(editFocus)
            // Keyboard closed but still editing: the text box would swallow Up/Down, so
            // treat them as "done, move on". (While the keyboard is open it gets these keys first.)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionDown -> {
                        onFinish(FocusDirection.Down)
                        true
                    }

                    Key.DirectionUp -> {
                        onFinish(FocusDirection.Up)
                        true
                    }

                    else -> false
                }
            }
            .onFocusChanged {
                // D-pad moved off the field after the keyboard was dismissed: stop editing.
                if (it.isFocused) {
                    hadFocus = true
                } else if (hadFocus) {
                    onFocusLost()
                }
            }
            .border(2.dp, Color.White, shape)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    )
    BackHandler { onFinish(FocusDirection.Enter) }
    LaunchedEffect(Unit) { editFocus.requestFocus() }
}

/** The field while it is not being typed in: a button that shows the value and opens the keyboard. */
@Composable
private fun TvTextFieldDisplay(
    value: String,
    isPassword: Boolean,
    code: Boolean,
    displayFocus: FocusRequester,
    initialFocus: Boolean,
    /** Where the focus goes now that the edit has ended: null = wherever the D-pad took it. */
    afterEdit: FocusDirection?,
    onEdit: () -> Unit,
    onAfterEditDone: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val shape = RoundedCornerShape(8.dp)
    Surface(
        onClick = onEdit,
        modifier = Modifier.fillMaxWidth().focusRequester(displayFocus).onTap { onEdit() },
        shape = ClickableSurfaceDefaults.shape(shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            focusedContainerColor = Color(0x22FFFFFF),
            contentColor = Color.White,
            focusedContentColor = Color.White,
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(BorderStroke(2.dp, Slate), shape = shape),
            focusedBorder = Border(BorderStroke(2.dp, Color.White), shape = shape),
        ),
    ) {
        Text(
            text = when {
                isPassword -> "•".repeat(value.length)
                code -> withCodeDash(value)
                else -> value
            },
            fontSize = 20.sp,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
    LaunchedEffect(Unit) {
        when (val direction = afterEdit) {
            null -> if (initialFocus) displayFocus.requestFocus()

            FocusDirection.Enter -> displayFocus.requestFocus()

            else -> {
                displayFocus.requestFocus()
                focusManager.moveFocus(direction)
            }
        }
        onAfterEditDone()
    }
}
