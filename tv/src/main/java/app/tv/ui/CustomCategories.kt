package app.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Button
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.hub.ui.onKeyDown
import app.hub.ui.requestFocusWhenReady

/*
 * Categories made on this device (Oct 3): a name and hand-picked channels, listed as a
 * section of its own under Television (Arrange sections moves it). Made and deleted in Settings,
 * Categories; channels go in from the channel menu (hold a channel, Add to category).
 */

/** Settings, Categories: make one, see each with its channel count, delete one. Back or Left closes it. */
@Composable
fun CategoriesPanel(
    categories: List<Pair<String, Int>>,
    onCreate: () -> Unit,
    onDelete: (String) -> Unit,
    onClose: () -> Unit,
) {
    val first = remember { FocusRequester() }
    Column(
        Modifier.onKeyDown(Key.DirectionLeft, onClose),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
            Icon(
                Icons.Filled.PlaylistAdd,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.width(14.dp))
            Text("Categories", color = Color.White, fontSize = 20.sp)
        }
        Text(
            "Your own sections of hand-picked channels. To put a channel in one, hold it and choose Add to category.",
            color = Dim,
            fontSize = 14.sp,
            modifier = Modifier.padding(bottom = 10.dp),
        )
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PanelRow(Icons.Filled.Add, "New category", null, Modifier.focusRequester(first), onClick = onCreate)
            for ((name, count) in categories) {
                PanelRow(
                    Icons.Filled.Delete,
                    "Delete $name",
                    if (count == 1) "1 channel" else "$count channels",
                ) { onDelete(name) }
            }
        }
    }
    LaunchedEffect(Unit) { first.requestFocusWhenReady() }
}

/**
 * The channel menu's Add to category: each category with a tick if the channel's in it (pressing
 * one puts it in or takes it out), and New category, which makes one with this channel in it.
 */
@Composable
fun CategoryPickerDialog(
    row: ChannelRow,
    categories: List<Pair<String, Boolean>>,
    onToggle: (String) -> Unit,
    onNew: () -> Unit,
    smallPicture: Boolean,
    onClose: () -> Unit,
) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val first = remember { FocusRequester() }
        SmallPictureScrim(smallPicture)
        BoxWithConstraints(Modifier.fillMaxSize().steadyWhenHeld().tapOutsideCloses(onClose), contentAlignment = Alignment.Center) {
            Column(
                Modifier.keepsTaps()
                    .onKeyDown(Key.DirectionLeft, onClose)
                    .width(minOf(460.dp, maxWidth - 32.dp))
                    .heightIn(max = maxHeight - 48.dp)
                    .background(CardBackground, RoundedCornerShape(16.dp))
                    .padding(20.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 10.dp)) {
                    ChannelIcon(row.channel)
                    Spacer(Modifier.width(14.dp))
                    Text(
                        "Add ${row.title} to",
                        color = Color.White,
                        fontSize = 20.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    categories.forEachIndexed { i, (name, inIt) ->
                        PanelRow(
                            if (inIt) Icons.Filled.CheckBox else Icons.Filled.CheckBoxOutlineBlank,
                            name,
                            null,
                            if (i == 0) Modifier.focusRequester(first) else Modifier,
                        ) { onToggle(name) }
                    }
                    PanelRow(
                        Icons.Filled.Add,
                        "New category",
                        null,
                        if (categories.isEmpty()) Modifier.focusRequester(first) else Modifier,
                        onClick = onNew,
                    )
                }
            }
        }
        LaunchedEffect(Unit) { first.requestFocusWhenReady() }
    }
}

/**
 * A new category's name, and which half it's listed under (Oct 3): Under Television
 * or Under Sports makes it. The keyboard opens straight away.
 */
@Composable
fun CategoryNameDialog(smallPicture: Boolean, onDone: (name: String, sports: Boolean) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    val field = remember { FocusRequester() }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val keyboard = LocalSoftwareKeyboardController.current
        SmallPictureScrim(smallPicture)
        BoxWithConstraints(Modifier.fillMaxSize().steadyWhenHeld().tapOutsideCloses(onDismiss), contentAlignment = Alignment.Center) {
            Column(
                Modifier.keepsTaps()
                    .width(minOf(520.dp, maxWidth - 32.dp))
                    .background(CardBackground, RoundedCornerShape(16.dp))
                    // With the keyboard up on a phone held sideways there's little room: it scrolls, the box whole.
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("New category", color = Color.White, fontSize = 20.sp)
                BasicTextField(
                    value = text,
                    onValueChange = { text = it.take(40) },
                    singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 24.sp),
                    cursorBrush = SolidColor(Color.White),
                    keyboardOptions = KeyboardOptions(
                        imeAction = ImeAction.Done,
                        capitalization = KeyboardCapitalization.Words,
                    ),
                    // Done just closes the keyboard: the half is still to be picked.
                    keyboardActions = KeyboardActions(onDone = { keyboard?.hide() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(field)
                        .border(2.dp, Color.White, RoundedCornerShape(10.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                )
                Text("List it under", color = Dim, fontSize = 14.sp)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { onDone(text, false) },
                        modifier = Modifier.onTap { onDone(text, false) },
                    ) { Text("Live TV") }
                    Button(
                        onClick = { onDone(text, true) },
                        modifier = Modifier.onTap { onDone(text, true) },
                    ) { Text("Sports") }
                    Button(onClick = onDismiss, modifier = Modifier.onTap(onTap = onDismiss)) { Text("Cancel") }
                }
            }
        }
        LaunchedEffect(Unit) {
            field.requestFocusWhenReady()
            keyboard?.show()
        }
    }
}

@Composable
private fun PanelRow(
    icon: ImageVector,
    label: String,
    detail: String?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val fg = if (focused) FocusedText else Color.White
    Row(
        modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .background(if (focused) FocusedBackground else Color.Transparent, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(14.dp))
        Text(
            label,
            color = fg,
            fontSize = 18.sp,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        detail?.let { Text(it, color = if (focused) FocusedDim else Dim, fontSize = 14.sp) }
    }
}
