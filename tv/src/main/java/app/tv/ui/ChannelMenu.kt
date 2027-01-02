package app.tv.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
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
import androidx.compose.foundation.layout.offset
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
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Input
import androidx.compose.material.icons.filled.Numbers
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SettingsInputAntenna
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Button
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.hub.ui.LocalUpright
import app.hub.ui.ignoreHeldSelect
import app.hub.ui.onKeyDown
import app.hub.ui.requestFocusWhenReady

/**
 * The sidebar's Settings: Lineup (what this box shows) and Login (the provider account), in one
 * button rather than two (Sep 30). Back or Left closes it.
 */
@Composable
fun SettingsPanel(
    onLineup: () -> Unit,
    onSources: () -> Unit,
    onShareLogin: () -> Unit,
    onArrange: () -> Unit,
    onCategories: () -> Unit,
    onClose: () -> Unit,
) {
    val first = remember { FocusRequester() }
    // In the info box above the guide, opened down (Oct 3; it was a pop-up). Left closes it, as Back does.
    Column(
        Modifier
            .onKeyDown(Key.DirectionLeft, onClose)
            // A phone's short screen doesn't fit it all.
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 10.dp)) {
            Icon(Icons.Filled.Settings, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(14.dp))
            Text("Settings", color = Color.White, fontSize = 20.sp)
        }
        MenuOption(Icons.Filled.Checklist, "Lineup", Modifier.focusRequester(first), onClick = onLineup)
        Text(
            "Pick the categories and channels this box shows",
            color = Dim,
            fontSize = 14.sp,
            modifier = Modifier.padding(start = 52.dp, bottom = 6.dp),
        )
        // The three ways in under one button (Oct 25).
        MenuOption(Icons.Filled.Input, "Sources", onClick = onSources)
        Text(
            "Xtream Codes, M3U playlist, HDHomeRun and Media Hub",
            color = Dim,
            fontSize = 14.sp,
            modifier = Modifier.padding(start = 52.dp, bottom = 6.dp),
        )
        MenuOption(Icons.Filled.PlaylistAdd, "Categories", onClick = onCategories)
        Text(
            "Make your own sections of hand-picked channels",
            color = Dim,
            fontSize = 14.sp,
            modifier = Modifier.padding(start = 52.dp, bottom = 6.dp),
        )
        MenuOption(Icons.Filled.SwapVert, "Arrange sections", onClick = onArrange)
        Text(
            "The order of everything in Live TV, Sports and On Demand",
            color = Dim,
            fontSize = 14.sp,
            modifier = Modifier.padding(start = 52.dp, bottom = 6.dp),
        )
        MenuOption(Icons.Filled.Send, "Send login to another device", onClick = onShareLogin)
        Text(
            "Shows a code to enter on a new phone or box instead of typing the login",
            color = Dim,
            fontSize = 14.sp,
            modifier = Modifier.padding(start = 52.dp),
        )
    }
    LaunchedEffect(Unit) { first.requestFocusWhenReady() }
}

/**
 * Settings, Sources (Oct 25): the ways of getting channels, each saying whether it's
 * set up, each opening its own box. Back or Left closes it.
 */
@Composable
fun SourcesPanel(
    xtream: Boolean,
    playlist: Boolean,
    tuner: Boolean,
    hub: Boolean,
    onXtream: () -> Unit,
    onPlaylist: () -> Unit,
    onTuner: () -> Unit,
    onHub: () -> Unit,
    onFromDevice: () -> Unit,
    onClose: () -> Unit,
) {
    val first = remember { FocusRequester() }
    Column(
        Modifier
            .onKeyDown(Key.DirectionLeft, onClose)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 10.dp)) {
            Icon(Icons.Filled.Input, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(14.dp))
            Text("Sources", color = Color.White, fontSize = 20.sp)
        }
        fun state(on: Boolean) = if (on) "Set up" else "Not set up"
        MenuOption(Icons.Filled.AccountCircle, "Xtream Codes", Modifier.focusRequester(first), onClick = onXtream)
        Text(
            "Server, username and password · ${state(xtream)}",
            color = Dim,
            fontSize = 14.sp,
            modifier = Modifier.padding(start = 52.dp, bottom = 6.dp),
        )
        MenuOption(Icons.Filled.PlaylistPlay, "M3U Playlist", onClick = onPlaylist)
        Text(
            "A playlist link · ${state(playlist)}",
            color = Dim,
            fontSize = 14.sp,
            modifier = Modifier.padding(start = 52.dp, bottom = 6.dp),
        )
        MenuOption(Icons.Filled.SettingsInputAntenna, "HDHomeRun", onClick = onTuner)
        Text(
            "An antenna tuner · ${state(tuner)}",
            color = Dim,
            fontSize = 14.sp,
            modifier = Modifier.padding(start = 52.dp, bottom = 6.dp),
        )
        MenuOption(Icons.Filled.Hub, "Media Hub", onClick = onHub)
        Text(
            "Your own hub: antenna, On Demand · ${if (hub) "Connected" else "Not connected"}",
            color = Dim,
            fontSize = 14.sp,
            modifier = Modifier.padding(start = 52.dp, bottom = 6.dp),
        )
        MenuOption(Icons.Filled.Devices, "From another device", onClick = onFromDevice)
        Text(
            "The logins from one of your devices, by a code" + if (hub) "" else " · Needs the Media Hub",
            color = Dim,
            fontSize = 14.sp,
            modifier = Modifier.padding(start = 52.dp),
        )
    }
    LaunchedEffect(Unit) { first.requestFocusWhenReady() }
}

/**
 * The code another device takes this box's login with (Settings, Send login; LoginShare): shown
 * large, with where to enter it. Back or Done closes it.
 */
@Composable
fun LoginShareDialog(code: String, smallPicture: Boolean, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val done = remember { FocusRequester() }
        SmallPictureScrim(smallPicture)
        BoxWithConstraints(Modifier.fillMaxSize().steadyWhenHeld().tapOutsideCloses(onClose), contentAlignment = Alignment.Center) {
            Column(
                Modifier.keepsTaps()
                    .width(popUpWidth(520.dp, maxWidth, smallPicture))
                    .background(CardBackground, RoundedCornerShape(16.dp))
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("Send login", color = Color.White, fontSize = 20.sp)
                Text(code, color = Color.White, fontSize = 40.sp, letterSpacing = 4.sp)
                Text(
                    "On the other device, open Settings, Sources, From another device and enter this code. It works once, for 10 minutes.",
                    color = Dim,
                    fontSize = 15.sp,
                )
                Button(
                    onClick = onClose,
                    modifier = Modifier.focusRequester(done).onTap(onTap = onClose),
                ) { Text("Done") }
            }
        }
        LaunchedEffect(Unit) { done.requestFocusWhenReady() }
    }
}

/**
 * The pop-up that opens when Select is held on a channel: the channel, then its options.
 * Favorite, Reorder (moves the row in place), Channel number and Channel name.
 * Back or Left closes it.
 */
@Composable
fun ChannelMenu(
    row: ChannelRow,
    onToggleFavorite: () -> Unit,
    onReorder: () -> Unit,
    onEditNumber: () -> Unit,
    onEditName: () -> Unit,
    onHide: () -> Unit,
    onAddToCategory: () -> Unit,
    /** On a TV: drops down from the bottom of the info box above the guide, at its middle (Oct 3). */
    dropFromInfo: Boolean = false,
    /** On a touch screen: what's on, in a box above the menu (Oct 3). */
    details: (@Composable () -> Unit)? = null,
    smallPicture: Boolean = false,
    onClose: () -> Unit,
) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val first = remember { FocusRequester() }
        SmallPictureScrim(smallPicture)
        BoxWithConstraints(
            Modifier.fillMaxSize().steadyWhenHeld().tapOutsideCloses(onClose),
            contentAlignment = if (dropFromInfo) Alignment.TopStart else Alignment.Center,
        ) {
            val width = popUpWidth(420.dp, maxWidth, smallPicture)
            // Where the info box is (ChannelListScreen): from the sidebar to the small picture or the margin.
            val infoStart = 16.dp + SidebarWidth + 12.dp
            val infoEnd = maxWidth - HeaderEnd - if (smallPicture) MiniPlayerGap + MiniPlayerWidth else 0.dp
            val infoBottom = 24.dp + if (smallPicture) MiniPlayerHeight else DetailsHeight
            val appear = remember { MutableTransitionState(!dropFromInfo).apply { targetState = true } }
            Column(
                Modifier.keepsTaps()
                    .then(
                        if (dropFromInfo) {
                            Modifier.padding(
                                top = infoBottom + 6.dp,
                            ).offset(x = (infoStart + infoEnd - width) / 2)
                        } else {
                            Modifier
                        },
                    )
                    .width(width)
                    // On a short screen (a phone held sideways) the options scroll rather than run off it.
                    .heightIn(max = maxHeight - if (dropFromInfo) infoBottom + 12.dp else 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                details?.invoke()
                AnimatedVisibility(
                    appear,
                    Modifier.weight(1f, fill = false),
                    enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                ) {
                    Column(
                        Modifier
                            // The held press that opened this mustn't also press its first option.
                            .ignoreHeldSelect()
                            .onKeyDown(Key.DirectionLeft, onClose)
                            .fillMaxWidth()
                            .background(CardBackground, RoundedCornerShape(16.dp))
                            .verticalScroll(rememberScrollState())
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(bottom = 10.dp),
                        ) {
                            ChannelIcon(row.channel)
                            Spacer(Modifier.width(14.dp))
                            Text(
                                row.title,
                                color = Color.White,
                                fontSize = 20.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        MenuOption(
                            if (row.favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                            if (row.favorite) "Remove from favorites" else "Favorite",
                            Modifier.focusRequester(first),
                            onClick = onToggleFavorite,
                        )
                        MenuOption(Icons.Filled.SwapVert, "Reorder", onClick = onReorder)
                        MenuOption(Icons.Filled.Numbers, "Channel number", onClick = onEditNumber)
                        MenuOption(Icons.Filled.Edit, "Channel name", onClick = onEditName)
                        MenuOption(Icons.Filled.PlaylistAdd, "Add to category", onClick = onAddToCategory)
                        MenuOption(Icons.Filled.VisibilityOff, "Hide channel", onClick = onHide)
                    }
                }
            }
        }
        LaunchedEffect(Unit) { first.requestFocusWhenReady() }
    }
}

@Composable
internal fun MenuOption(icon: ImageVector, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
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
        Text(label, color = fg, fontSize = 18.sp)
    }
}

enum class ChannelEdit { NUMBER, NAME }

/**
 * Typing a channel's number or name. The keyboard opens straight away; its Done key, or Save,
 * keeps what's typed. For a name, "Use original name" goes back to the source's.
 */
@Composable
fun ChannelEditDialog(
    row: ChannelRow,
    kind: ChannelEdit,
    onDone: (String) -> Unit,
    onDismiss: () -> Unit,
    smallPicture: Boolean = false,
) {
    val initial = when (kind) {
        ChannelEdit.NUMBER -> row.channel.number?.toString().orEmpty()
        ChannelEdit.NAME -> row.title
    }
    var text by remember { mutableStateOf(TextFieldValue(initial, TextRange(initial.length))) }
    val field = remember { FocusRequester() }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // The dialog's own window: taken outside it, Down moved the screen behind (Sep 27).
        val keyboard = LocalSoftwareKeyboardController.current
        val focusManager = LocalFocusManager.current
        SmallPictureScrim(smallPicture)
        BoxWithConstraints(Modifier.fillMaxSize().steadyWhenHeld().tapOutsideCloses(onDismiss), contentAlignment = Alignment.Center) {
            Column(
                Modifier.keepsTaps()
                    .width(popUpWidth(520.dp, maxWidth, smallPicture))
                    .background(CardBackground, RoundedCornerShape(16.dp))
                    // With the keyboard up on a phone held sideways there's little room: it scrolls, the box whole.
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ChannelIcon(row.channel)
                    Spacer(Modifier.width(14.dp))
                    Text(
                        if (kind == ChannelEdit.NUMBER) "Channel number for ${row.title}" else "Name for this channel",
                        color = Color.White,
                        fontSize = 20.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (kind == ChannelEdit.NUMBER) {
                    Text("If another channel has this number, the two swap.", color = Dim, fontSize = 14.sp)
                }
                BasicTextField(
                    value = text,
                    onValueChange = { new ->
                        text = if (kind == ChannelEdit.NUMBER) {
                            new.copy(
                                text = new.text.filter { it.isDigit() }.take(5),
                            )
                        } else {
                            new
                        }
                    },
                    singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 24.sp),
                    cursorBrush = SolidColor(Color.White),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (kind == ChannelEdit.NUMBER) KeyboardType.Number else KeyboardType.Text,
                        imeAction = ImeAction.Done,
                        autoCorrectEnabled = false,
                    ),
                    keyboardActions = KeyboardActions(onDone = { onDone(text.text) }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(field)
                        // With the keyboard closed, Down moves on to the buttons instead of staying in the box.
                        .onPreviewKeyEvent {
                            if (it.type == KeyEventType.KeyDown && it.key == Key.DirectionDown) {
                                focusManager.moveFocus(FocusDirection.Down)
                                true
                            } else {
                                false
                            }
                        }
                        .border(2.dp, Color.White, RoundedCornerShape(10.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                )
                // Onto a second line if the pop-up's narrowed beside the small picture.
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { onDone(text.text) },
                        modifier = Modifier.onTap { onDone(text.text) },
                    ) { Text("Save") }
                    if (kind == ChannelEdit.NAME && row.channel.customName != null) {
                        Button(
                            onClick = { onDone("") },
                            modifier = Modifier.onTap { onDone("") },
                        ) { Text("Use original name") }
                    }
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

/**
 * A pop-up's width: as designed, or with the small picture up, narrower if need be so that, still in
 * the middle of the screen, it keeps the usual gap from the picture (Sep 30).
 */
@Composable
private fun popUpWidth(wanted: Dp, screenWidth: Dp, smallPicture: Boolean): Dp = when {
    // Upright the picture is above, not beside: as wide as wanted, inside the screen's edges.
    LocalUpright.current -> minOf(wanted, screenWidth - 32.dp)

    smallPicture -> minOf(wanted, screenWidth - MiniPlayerSpace * 2)

    else -> wanted
}
