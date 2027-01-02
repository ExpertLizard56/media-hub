package app.hub.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The [Rail] on a touch screen, in the shape the app asks for ([TouchStyle]):
 *
 * - CHIPS: one sliding row: the actions as round buttons, then the places as chips, the current
 *   one filled (the TV app's TouchBar on a phone held sideways).
 * - BOTTOM_BAR: tabs along the bottom, icon over name, the current one bright (the Music app's
 *   Home / Search / Your Library on a phone). Actions aren't shown here: an app puts them on its screens.
 * - SIDE: the same tabs down the left on a wide touch screen (a tablet), with the actions on top.
 * - GROUPED_CHIPS: the TV app's bar (round icons, then a switch between the groups and that group's
 *   places), in one row where there's room and two where there isn't.
 *
 * Taps go straight to onEnterItem / the action: there's no highlight to move on a touch screen.
 */
@Composable
internal fun TouchRail(
    actions: List<RailAction>,
    items: List<RailItem>,
    current: Int,
    onEnterItem: (Int) -> Unit,
    modifier: Modifier,
    style: TouchStyle,
) {
    when (style) {
        TouchStyle.CHIPS -> Chips(actions, items, current, onEnterItem, modifier)
        TouchStyle.BOTTOM_BAR -> BottomBar(items, current, onEnterItem, modifier)
        TouchStyle.SIDE -> Side(actions, items, current, onEnterItem, modifier)
        TouchStyle.GROUPED_CHIPS -> GroupedChips(actions, items, current, onEnterItem, modifier)
    }
}

@Composable
private fun Chips(
    actions: List<RailAction>,
    items: List<RailItem>,
    current: Int,
    onEnterItem: (Int) -> Unit,
    modifier: Modifier,
) {
    val tokens = LocalTokens.current
    Row(
        modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (action in actions) {
            Pill(
                action.label,
                action.description,
                filled = action.highlight,
                onClick = action.onClick,
                fill = tokens.update,
                onFill = tokens.onUpdate,
            )
        }
        items.forEachIndexed { i, item ->
            Pill(
                item.title,
                item.description,
                filled = i == current,
                onClick = { onEnterItem(i) },
                fill = tokens.focused,
                onFill = tokens.onFocused,
                selected = i == current,
            )
        }
    }
}

@Composable
private fun Pill(
    label: String,
    description: String,
    filled: Boolean,
    onClick: () -> Unit,
    fill: androidx.compose.ui.graphics.Color,
    onFill: androidx.compose.ui.graphics.Color,
    selected: Boolean = false,
) {
    val tokens = LocalTokens.current
    BasicText(
        label,
        style = tokens.body.copy(
            color = if (filled) onFill else tokens.text,
            fontWeight = FontWeight.Medium,
        ),
        maxLines = 1,
        modifier = Modifier
            .background(if (filled) fill else tokens.highlight, RoundedCornerShape(50))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Tab
                this.selected = selected
                onClick {
                    onClick()
                    true
                }
            }
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun BottomBar(items: List<RailItem>, current: Int, onEnterItem: (Int) -> Unit, modifier: Modifier) {
    val tokens = LocalTokens.current
    Row(modifier.fillMaxWidth().background(tokens.background).navigationBarsPadding().padding(vertical = 6.dp)) {
        items.forEachIndexed { i, item ->
            Tab(item, i == current, { onEnterItem(i) }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun Side(
    actions: List<RailAction>,
    items: List<RailItem>,
    current: Int,
    onEnterItem: (Int) -> Unit,
    modifier: Modifier,
) {
    val tokens = LocalTokens.current
    Column(
        modifier.width(
            96.dp,
        ).background(tokens.background).statusBarsPadding().navigationBarsPadding().padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (action in actions) {
            Pill(
                action.label,
                action.description,
                filled = action.highlight,
                onClick = action.onClick,
                fill = tokens.update,
                onFill = tokens.onUpdate,
            )
        }
        if (actions.isNotEmpty()) Spacer(Modifier.height(8.dp))
        items.forEachIndexed { i, item ->
            Tab(item, i == current, { onEnterItem(i) }, Modifier.fillMaxWidth())
        }
    }
}

/** A tab: its icon (if it has one) over its name; the current one in text colour, the rest dimmer. */
@Composable
private fun Tab(item: RailItem, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val tokens = LocalTokens.current
    val colour = if (selected) tokens.text else tokens.subtext
    Column(
        modifier
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .clearAndSetSemantics {
                contentDescription = item.description
                role = Role.Tab
                this.selected = selected
                onClick {
                    onClick()
                    true
                }
            }
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val icon = if (selected) item.selectedIcon ?: item.icon else item.icon
        if (icon != null) {
            Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                Image(icon, null, colorFilter = ColorFilter.tint(colour), modifier = Modifier.size(26.dp))
            }
            Spacer(Modifier.height(4.dp))
        }
        BasicText(
            item.title,
            style = tokens.small.copy(
                color = colour,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                textAlign = TextAlign.Center,
                fontSize = 12.sp,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** From this width [TouchStyle.GROUPED_CHIPS] is one row: the places still have room to slide beside the rest. */
private val OneRowFrom = 560.dp

/** [TouchStyle.GROUPED_CHIPS]: actions as round icons, then the switch between the groups, and beside or under them the open group's places. */
@Composable
private fun GroupedChips(
    actions: List<RailAction>,
    items: List<RailItem>,
    current: Int,
    onEnterItem: (Int) -> Unit,
    modifier: Modifier,
) {
    val tokens = LocalTokens.current
    val group = items.getOrNull(current)?.group
    // The groups in the list's own order, each with where it starts.
    val groups = items.indices.filter { i -> i == 0 || items[i].group != items[i - 1].group }
        .map { i -> items[i].group to i }.distinctBy { it.first }
    // A group that's a place itself (its one item has its name) is only on the switch: nothing to pick within it.
    val within = items.indices.filter { items[it].group == group }
    val shown = if (within.size == 1 && items[within[0]].title == group) emptyList() else within
    val state = rememberLazyListState()
    LaunchedEffect(current, group) {
        val at = shown.indexOf(current)
        if (at >= 0) state.animateScrollToItem((at - 1).coerceAtLeast(0))
    }
    val buttons: @Composable (List<RailAction>) -> Unit = { some ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (action in some) {
                val icon = action.icon
                if (icon != null && !action.highlight) {
                    RoundIcon(icon, action.description, action.onClick)
                } else {
                    Pill(
                        action.label,
                        action.description,
                        filled = action.highlight,
                        onClick = action.onClick,
                        fill = tokens.update,
                        onFill = tokens.onUpdate,
                    )
                }
            }
        }
    }
    // One button with a part for each group (Dec 23); slides where the names don't fit.
    val switch: @Composable () -> Unit = {
        Row(
            Modifier.background(tokens.card, RoundedCornerShape(20.dp)).clip(RoundedCornerShape(20.dp))
                .horizontalScroll(rememberScrollState()),
        ) {
            for ((name, start) in groups) SwitchPart(name ?: "All", name == group) { onEnterItem(start) }
        }
    }
    val places: @Composable (Modifier) -> Unit = { width ->
        LazyRow(
            state = state,
            modifier = width,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            itemsIndexed(shown, key = { _, i -> i }) { _, i ->
                Pill(
                    items[i].title,
                    items[i].description,
                    filled = i == current,
                    onClick = { onEnterItem(i) },
                    fill = tokens.focused,
                    onFill = tokens.onFocused,
                    selected = i == current,
                )
            }
        }
    }
    BoxWithConstraints(modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        if (maxWidth >= OneRowFrom) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                buttons(actions)
                Spacer(Modifier.width(16.dp))
                switch()
                // Sets the switch apart from the places it picks between.
                if (shown.isNotEmpty()) {
                    Box(Modifier.padding(horizontal = 12.dp).width(2.dp).height(28.dp).background(tokens.edge))
                }
                places(Modifier.weight(1f))
            }
        } else {
            // The Update button goes down with the places: beside the others it left no room for the switch.
            val (seen, plain) = actions.partition { it.highlight }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    buttons(plain)
                    switch()
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (seen.isNotEmpty()) buttons(seen)
                    places(Modifier.weight(1f))
                }
            }
        }
    }
}

/** One group on the switch, as tall as the round buttons beside it; the open one filled. */
@Composable
private fun SwitchPart(name: String, on: Boolean, onClick: () -> Unit) {
    val tokens = LocalTokens.current
    Box(
        Modifier.height(40.dp)
            .background(if (on) tokens.focused else tokens.card, RoundedCornerShape(20.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .clearAndSetSemantics {
                contentDescription = name
                role = Role.Tab
                selected = on
                onClick {
                    onClick()
                    true
                }
            }
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            name,
            style = tokens.body.copy(color = if (on) tokens.onFocused else tokens.text, fontWeight = FontWeight.Bold),
            maxLines = 1,
        )
    }
}

@Composable
private fun RoundIcon(icon: ImageVector, description: String, onClick: () -> Unit) {
    val tokens = LocalTokens.current
    Box(
        Modifier.size(40.dp).background(tokens.card, RoundedCornerShape(20.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
                onClick {
                    onClick()
                    true
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Image(icon, null, colorFilter = ColorFilter.tint(tokens.text), modifier = Modifier.size(22.dp))
    }
}
