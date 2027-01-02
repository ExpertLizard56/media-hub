package app.hub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A button at the top of the rail (Settings, Search, Update). */
class RailAction(
    val label: String,
    /** Said for it, and shown by apps in an info line while it's highlighted. */
    val description: String,
    val onClick: () -> Unit,
    val focusRequester: FocusRequester? = null,
    /** Drawn in the Update button's green, to be seen. */
    val highlight: Boolean = false,
    /** Touch (TouchStyle.GROUPED_CHIPS) draws it as a round icon button; the remote rail shows the label. */
    val icon: ImageVector? = null,
)

/** A place the rail goes to (a section of a list, a tab). [group] heads a run of them ("TELEVISION"). */
class RailItem(
    val title: String,
    val group: String? = null,
    val description: String = title,
    /** Touch tabs show it over the name (TouchStyle.BOTTOM_BAR, SIDE); the remote rail doesn't. */
    val icon: ImageVector? = null,
    /** The icon while it's the current one, if different (filled for outlined). */
    val selectedIcon: ImageVector? = null,
)

/** How a rail is drawn on a touch screen: chips above the content, tabs along the bottom (a phone), or tabs down the side (a tablet). */
enum class TouchStyle {
    CHIPS,
    BOTTOM_BAR,
    SIDE,

    /**
     * The TV app's bar on a phone (Oct 3; one row where it's wide enough, Dec 23): the
     * actions as round icon buttons, a switch with a part for each group (Live TV, Sports, On Demand), and
     * beside or under them a sliding row of that group's places only.
     */
    GROUPED_CHIPS,
}

/**
 * The way round an app with a remote: its actions on top, then its places, under headings, which
 * scroll when there are more than fit while the actions stay put (so they're never thought gone).
 * Moving through the places tells the app ([onFocusItem]: the TV app jumps its list there); Right
 * or Select goes in ([onEnterItem]); Left at the edge goes nowhere. [current] is marked.
 *
 * Drawn as cheaply as list rows: focus only changes colours read at draw time. Size it with
 * [modifier] (a width and fillMaxHeight). On a touch screen apps draw [touchStyle] instead.
 */
@Composable
fun Rail(
    actions: List<RailAction>,
    items: List<RailItem>,
    current: Int,
    focusRequesters: List<FocusRequester>,
    onFocusAction: (RailAction) -> Unit,
    onFocusItem: (Int) -> Unit,
    onEnterItem: (Int) -> Unit,
    modifier: Modifier = Modifier,
    touchStyle: TouchStyle = TouchStyle.CHIPS,
) {
    // On a touch screen it's tabs or chips to tap (RailTouch.kt), not a highlight to move.
    if (LocalInput.current == Input.TOUCH) {
        TouchRail(actions, items, current, onEnterItem, modifier, touchStyle)
        return
    }
    val tokens = LocalTokens.current
    val style = tokens.body.copy(lineHeight = 18.sp, fontWeight = FontWeight.Medium)
    val corner = CornerRadius(with(LocalDensity.current) { tokens.corner.toPx() })
    Column(
        modifier
            .background(tokens.raised, RoundedCornerShape(tokens.corner))
            .border(1.dp, tokens.edge, RoundedCornerShape(tokens.corner))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (action in actions) {
            RailActionLabel(action, tokens, style, corner, onFocusAction)
        }
        if (actions.isNotEmpty()) Spacer(Modifier.height(12.dp))
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items.forEachIndexed { i, item ->
                val before = items.getOrNull(i - 1)
                if (item.group != null && (before == null || item.group != before.group)) {
                    RailGroupHeading(item.group, i > 0, tokens)
                }
                RailPlace(i, item, i == current, tokens, style, corner, focusRequesters[i], onFocusItem, onEnterItem)
            }
        }
    }
}

/** One of the rail's buttons on top (Settings, Search, Update); the green one is meant to be seen. */
@Composable
private fun RailActionLabel(
    action: RailAction,
    tokens: Tokens,
    style: TextStyle,
    corner: CornerRadius,
    onFocusAction: (RailAction) -> Unit,
) {
    // Read in the colour and the drawing, not here, so moving the highlight recomposes nothing.
    var focused by remember { mutableStateOf(false) }
    val fg = ColorProducer {
        when {
            focused -> tokens.onFocused
            action.highlight -> tokens.onUpdate
            else -> tokens.subtext
        }
    }
    BasicText(
        action.label,
        Modifier
            .clearAndSetSemantics {
                contentDescription = action.label
                role = Role.Button
                onClick {
                    action.onClick()
                    true
                }
            }
            .fillMaxWidth()
            .then(action.focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocusAction(action)
            }
            .onPreviewKeyEvent { it.type == KeyEventType.KeyDown && it.key == Key.DirectionLeft }
            .drawBehind {
                drawRoundRect(
                    when {
                        focused -> tokens.focused
                        action.highlight -> tokens.update
                        else -> tokens.card
                    },
                    cornerRadius = corner,
                )
            }
            .clickable(onClick = action.onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        style = style,
        color = fg,
    )
}

/** A heading over a run of places ("TELEVISION"), with a line under it. */
@Composable
private fun RailGroupHeading(group: String, afterOthers: Boolean, tokens: Tokens) {
    Spacer(Modifier.height(if (afterOthers) 20.dp else 8.dp))
    BasicText(
        group,
        Modifier.padding(horizontal = 12.dp),
        style = tokens.label,
        color = { tokens.text },
        maxLines = 1,
        // "ON DEMAND" is a little too wide for a TV's rail.
        autoSize = TextAutoSize.StepBased(8.sp, tokens.label.fontSize, 0.5.sp),
    )
    Box(
        Modifier.padding(
            start = 12.dp,
            end = 12.dp,
            top = 6.dp,
            bottom = 6.dp,
        ).fillMaxWidth().height(2.dp).background(tokens.edge),
    )
}

/** One place in the rail: the focused colours while it's highlighted, and a bar marking the current one. */
@Composable
private fun RailPlace(
    index: Int,
    item: RailItem,
    isCurrent: Boolean,
    tokens: Tokens,
    style: TextStyle,
    corner: CornerRadius,
    focusRequester: FocusRequester,
    onFocusItem: (Int) -> Unit,
    onEnterItem: (Int) -> Unit,
) {
    // Read in the colour and the drawing, not here, so moving the highlight recomposes nothing.
    var focused by remember { mutableStateOf(false) }
    val fg = ColorProducer {
        when {
            focused -> tokens.onFocused
            isCurrent -> tokens.text
            else -> tokens.subtext
        }
    }
    // The current one is kept in sight, however it came to be that.
    val inSight = remember { BringIntoViewRequester() }
    LaunchedEffect(isCurrent) { if (isCurrent) inSight.bringIntoView() }
    Row(
        Modifier
            .bringIntoViewRequester(inSight)
            .clearAndSetSemantics {
                contentDescription = item.description
                role = Role.Button
                onClick {
                    onEnterItem(index)
                    true
                }
            }
            .fillMaxWidth()
            .focusRequester(focusRequester)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocusItem(index)
            }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionRight -> {
                        onEnterItem(index)
                        true
                    }

                    Key.DirectionLeft -> true

                    else -> false
                }
            }
            .drawBehind {
                if (focused) {
                    drawRoundRect(tokens.focused, cornerRadius = corner)
                } else if (isCurrent) {
                    drawRect(tokens.text, size = size.copy(width = 3.dp.toPx()))
                }
            }
            .clickable { onEnterItem(index) }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Narrow on purpose: long titles wrap to two lines.
        BasicText(
            item.title,
            Modifier.weight(1f),
            style = style,
            color = fg,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
