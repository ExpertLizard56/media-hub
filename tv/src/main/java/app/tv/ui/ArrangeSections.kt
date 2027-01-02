package app.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.hub.ui.Input
import app.hub.ui.LocalInput
import app.hub.ui.onKeyDown
import app.hub.ui.requestFocusWhenReady
import kotlinx.coroutines.launch
import app.tv.repository.Arranged

/**
 * Settings, Arrange sections (Oct 3; On Demand's too, Dec 24): Live TV, Sports and On Demand
 * amongst each other (on a TV, where they're one list), each one's sections within it, and the rows of On
 * Demand's pages within those, with up and down buttons, kept as each is pressed. In the box Settings opened;
 * Back, or Left from the up buttons, closes it.
 */
@Composable
fun ArrangeSectionsPanel(initial: List<Arranged>, onChange: (List<Arranged>) -> Unit, onClose: () -> Unit) {
    var arrangement by remember(initial) { mutableStateOf(initial) }
    val first = remember { FocusRequester() }
    Column {
        // The heading stays in view; only the rows under it scroll (Oct 3: scrolled away, it never came back).
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
            Icon(Icons.Filled.SwapVert, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(14.dp))
            Text("Arrange sections", color = Color.White, fontSize = 20.sp)
        }
        Text(
            "The order they're listed in on this device",
            color = Dim,
            fontSize = 14.sp,
            modifier = Modifier.padding(bottom = 6.dp),
        )
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ArrangeRows(arrangement, onClose, movable = LocalInput.current != Input.TOUCH, focus = first) {
                arrangement = it
                onChange(it)
            }
        }
    }
    LaunchedEffect(Unit) { first.requestFocusWhenReady() }
}

/** [items] with their buttons, each followed by what's inside it, a step further in; [focus] goes on the first. */
@Composable
private fun ArrangeRows(
    items: List<Arranged>,
    onClose: () -> Unit,
    depth: Int = 0,
    movable: Boolean = true,
    focus: FocusRequester? = null,
    onChange: (List<Arranged>) -> Unit,
) {
    items.forEachIndexed { i, item ->
        // Keyed, so the highlight goes with a row as it moves.
        key(item.key) {
            ArrangeRow(
                if (depth == 0) item.title.uppercase() else item.title,
                depth,
                canUp = i > 0,
                canDown = i < items.lastIndex,
                focus = if (i == 0) focus else null,
                movable = movable,
                onClose = onClose,
                onMove = { by -> onChange(items.moved(i, by)) },
            )
            ArrangeRows(item.inside, onClose, depth + 1) { inside ->
                onChange(items.toMutableList().also { it[i] = item.copy(inside = inside) })
            }
        }
    }
}

private fun <T> List<T>.moved(index: Int, by: Int): List<T> {
    val to = index + by
    if (to !in indices) return this
    return toMutableList().also { it.add(to, it.removeAt(index)) }
}

@Composable
private fun ArrangeRow(
    label: String,
    /** 0 for a part's heading, 1 for its sections, 2 for the rows in one. */
    depth: Int,
    canUp: Boolean,
    canDown: Boolean,
    focus: FocusRequester? = null,
    /** Has the buttons at all. */
    movable: Boolean = true,
    onClose: () -> Unit,
    onMove: (by: Int) -> Unit,
) {
    val heading = depth == 0
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp * depth, top = if (heading) 10.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            color = if (depth > 1) Dim else Color.White,
            modifier = Modifier.weight(1f),
            fontSize = if (depth == 1) 18.sp else 16.sp,
            fontWeight = if (heading) FontWeight.Black else FontWeight.Normal,
            letterSpacing = if (heading) 2.sp else 0.sp,
        )
        if (!movable) return@Row
        // The first button that can be pressed takes the opening highlight.
        val upFocus = if (canUp) focus else null
        Box(Modifier.onKeyDown(Key.DirectionLeft, onClose)) {
            ArrowButton(Icons.Filled.KeyboardArrowUp, "Move $label up", canUp, upFocus) { onMove(-1) }
        }
        Spacer(Modifier.width(8.dp))
        ArrowButton(
            Icons.Filled.KeyboardArrowDown,
            "Move $label down",
            canDown,
            if (upFocus == null) focus else null,
        ) { onMove(1) }
    }
}

/** Greyed when it can't move any further, but it keeps the highlight: a row that reached the end lost it (Dec 24). */
@Composable
private fun ArrowButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    focus: FocusRequester?,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val inView = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    Box(
        Modifier
            .bringIntoViewRequester(inView)
            .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
            .size(44.dp)
            .onFocusChanged { focused = it.isFocused }
            .background(if (focused) FocusedBackground else Color(0xFF2E353D), CircleShape)
            .clip(CircleShape)
            .clickable {
                if (!enabled) return@clickable
                onClick()
                // The list goes along with it, once it's in its new place.
                scope.launch {
                    withFrameNanos {}
                    withFrameNanos {}
                    inView.bringIntoView()
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = (if (focused) FocusedText else Color.White).copy(alpha = if (enabled) 1f else 0.25f),
        )
    }
}
