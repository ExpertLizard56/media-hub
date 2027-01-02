package app.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.key
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.Icon
import androidx.tv.material3.ListItem
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.hub.ui.HeadedRow
import app.hub.ui.requestFocusWhenReady
import app.tv.repository.ChannelRepository

/**
 * Sports leagues, then provider categories, each with "57 of 75 on". Select opens a group to
 * pick its channels; long-press switches the whole group on (or off, if it was all on).
 */
@Composable
fun CategoriesScreen(
    groups: List<ChannelRepository.Group>,
    focusKey: String?,
    onOpen: (ChannelRepository.Group) -> Unit,
    onToggleAll: (ChannelRepository.Group) -> Unit,
    onDone: () -> Unit,
) {
    val focusIndex = groups.indexOfFirst { it.key == focusKey }.coerceAtLeast(0)
    // A channel can be in a league and a category; count each channel once via the categories.
    val categories = groups.filter { it.kind == ChannelRepository.GroupKind.CATEGORY }
    val firstOther = groups.indexOfFirst { it.kind == ChannelRepository.GroupKind.CATEGORY && it.depth == 0 }

    SelectionList(
        header = {
            Text(
                "Showing ${categories.sumOf { it.visibleCount }} of ${categories.sumOf { it.channelCount }} channels",
                color = Color.White,
                style = MaterialTheme.typography.titleLarge,
            )
            Text("Select opens a group · hold Select to switch all on/off", color = Dim)
        },
        onDone = onDone,
        items = groups,
        key = { it.key },
        focusIndex = focusIndex,
        // Sports heads its own block; the categories not under it get a heading.
        sectionTitle = { i -> if (i == firstOther) "Other categories" else null },
    ) { group, modifier ->
        ListItem(
            selected = false,
            onClick = { onOpen(group) },
            onLongClick = { onToggleAll(group) },
            // Indented under Sports or a country, shows a step further under their category.
            modifier = modifier
                .padding(start = 40.dp * group.depth)
                .onTap(onLongPress = { onToggleAll(group) }) { onOpen(group) },
            leadingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CheckMark(on = group.visibleCount, of = group.channelCount)
                    GroupIcon(iconFor(group))
                }
            },
            headlineContent = { Text(displayGroupName(group)) },
            supportingContent = { Text(groupStatus(group)) },
        )
    }
}

/** One group's channels, each with a check mark. League groups also show each channel's category. */
@Composable
fun CategoryChannelsScreen(
    group: ChannelRepository.Group,
    choices: List<ChannelRepository.ChannelChoice>,
    onToggle: (ChannelRepository.ChannelChoice) -> Unit,
    onAll: (Boolean) -> Unit,
    onDone: () -> Unit,
) {
    val on = choices.count { it.visible }
    val showCategory =
        group.kind == ChannelRepository.GroupKind.LEAGUE || group.kind == ChannelRepository.GroupKind.SPORTS
    SelectionList(
        header = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                GroupIcon(iconFor(group))
                Text(displayGroupName(group), color = Color.White, style = MaterialTheme.typography.titleLarge)
            }
            Text("$on of ${choices.size} on", color = Dim)
        },
        extraButtons = {
            Button(onClick = { onAll(true) }, modifier = Modifier.onTap { onAll(true) }) { Text("All on") }
            Button(onClick = { onAll(false) }, modifier = Modifier.onTap { onAll(false) }) { Text("All off") }
        },
        onDone = onDone,
        items = choices,
        key = { it.channel.id },
        focusIndex = 0,
    ) { choice, modifier ->
        val details = listOfNotNull(
            displayNumber(choice.channel)?.let { "Channel $it" }, // "Channel #149"
            if (showCategory) sourceLabel(choice.channel) else choice.channel.network,
            eventLabel(choice.event),
        ).joinToString(" · ")
        ListItem(
            selected = false,
            onClick = { onToggle(choice) },
            modifier = modifier.onTap { onToggle(choice) },
            leadingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CheckMark(on = if (choice.visible) 1 else 0, of = 1)
                    ChannelIcon(choice.channel)
                }
            },
            headlineContent = { Text(displayName(choice.channel)) },
            supportingContent = details.takeIf { it.isNotEmpty() }?.let { { Text(it) } },
        )
    }
}

private fun iconFor(group: ChannelRepository.Group) = when (group.kind) {
    ChannelRepository.GroupKind.SPORTS -> Icons.Filled.EmojiEvents
    ChannelRepository.GroupKind.LEAGUE -> leagueIcon(group.name)
    ChannelRepository.GroupKind.SHOW -> Icons.Filled.LiveTv
    ChannelRepository.GroupKind.CATEGORY -> categoryIcon(group.name)
}

/** Category names lose the provider's emoji; the icon stands in for it. */
private fun displayGroupName(group: ChannelRepository.Group) = displayCategory(group.name) ?: group.name

/** ✓ all on, – some on, blank none. */
@Composable
private fun CheckMark(on: Int, of: Int) {
    val mark = when {
        on == 0 -> ""
        on >= of -> "✓"
        else -> "–"
    }
    Text(mark, modifier = Modifier.width(32.dp), fontSize = 22.sp)
}

/**
 * Shared layout for the selection screens: Done (and any extra buttons) above a list,
 * Up from the first row goes to Done, and the row at [focusIndex] is highlighted on entry.
 */
@Composable
private fun <T> SelectionList(
    header: @Composable () -> Unit,
    onDone: () -> Unit,
    items: List<T>,
    key: (T) -> Any,
    focusIndex: Int,
    extraButtons: @Composable () -> Unit = {},
    /** Heading shown above the row at an index, or null for none. */
    sectionTitle: (index: Int) -> String? = { null },
    row: @Composable (item: T, modifier: Modifier) -> Unit,
) {
    val doneFocus = remember { FocusRequester() }
    val rowFocus = remember { FocusRequester() }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (focusIndex - 3).coerceAtLeast(0))
    var initialFocusDone by remember { mutableStateOf(false) }

    // In the Settings box over the guide (Oct 3), headed like the other Settings boxes.
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 12.dp)) {
                Icon(
                    Icons.Filled.Checklist,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.width(14.dp))
                Text("Lineup", color = Color.White, fontSize = 20.sp)
            }
            // Wraps when it doesn't fit across (upright on a phone).
            FlowRow(
                itemVerticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onDone,
                    modifier = Modifier.focusRequester(doneFocus).onTap(onTap = onDone),
                ) { Text("Done") }
                extraButtons()
                Column { header() }
            }
            Spacer(Modifier.height(16.dp))
            LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                itemsIndexed(items, key = { _, item -> key(item) }) { index, item ->
                    val modifier = Modifier
                        .then(if (index == focusIndex) Modifier.focusRequester(rowFocus) else Modifier)
                        .then(if (index == 0) Modifier.focusProperties { up = doneFocus } else Modifier)
                    HeadedRow(
                        sectionTitle(index),
                        {
                            Text(
                                it,
                                color = Dim,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
                            )
                        },
                    ) { row(item, modifier) }
                    if (index == focusIndex && !initialFocusDone) {
                        LaunchedEffect(Unit) {
                            rowFocus.requestFocusWhenReady()
                            initialFocusDone = true
                        }
                    }
                }
            }
        }
    }
    if (items.isEmpty()) LaunchedEffect(Unit) { doneFocus.requestFocusWhenReady() }
    BackHandler(onBack = onDone)
}

/** A group's second line: how much of it is on. */
private fun groupStatus(group: ChannelRepository.Group): String = "${group.visibleCount} of ${group.channelCount} on"
