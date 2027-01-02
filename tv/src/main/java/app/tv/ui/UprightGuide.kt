package app.tv.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * The guide held upright, on a phone or tablet (Oct 3; the app was landscape only).
 * A wide guide doesn't fit, so: the channel on now across the top (MainActivity draws it there),
 * Settings, Search and the sections in a row under it, and below, one line per channel with what's
 * on now. Turned sideways, it's the TV guide again, or the channel full screen if one is on.
 */
@Composable
internal fun UprightGuide(
    rows: List<ChannelRow>,
    listState: LazyListState,
    /** A channel's on: the top of the screen is its picture. */
    smallPicture: Boolean,
    touchBar: @Composable () -> Unit,
    panelOpen: Boolean,
    panelContent: @Composable ColumnScope.() -> Unit,
    onClosePanel: () -> Unit,
    onPlay: (Int) -> Unit,
    onMenu: (ChannelRow) -> Unit,
    /** The row being moved (Reorder), outlined. */
    movingKey: String?,
    window: GuideWindow,
    onShowGuideFrom: (Instant) -> Unit,
    /** Said where the list would be when it's empty (nothing set up, or nothing ticked in Lineup). */
    emptyMessage: String,
) {
    // Swiped right to left: the guide by time, as on the TV, with logos only (Oct 3).
    val pages = rememberPagerState { 2 }
    Column(Modifier.fillMaxSize()) {
        // The picture is under this screen, in this space.
        if (smallPicture) Spacer(Modifier.fillMaxWidth().aspectRatio(16f / 9f))
        Box(
            Modifier.padding(UprightBarPadding),
        ) { touchBar() }
        if (rows.isEmpty()) {
            BasicText(
                emptyMessage,
                Modifier.padding(16.dp),
                style = TextStyle(fontSize = 16.sp),
                color = { Dim },
            )
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            HorizontalPager(pages, Modifier.fillMaxSize(), beyondViewportPageCount = 1) { page ->
                if (page == 0) {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        itemsIndexed(rows, key = { _, row -> row.key }) { index, row ->
                            UprightRow(
                                row,
                                moving = row.key == movingKey,
                                onLongClick = { onMenu(row) },
                            ) { onPlay(index) }
                        }
                    }
                } else {
                    // Each part of the guide has its own place to keep level with.
                    key(listState) { UprightGrid(rows, window, listState, onPlay, onShowGuideFrom) }
                }
            }
            if (panelOpen) {
                // Taps outside the open box close it rather than reach the list under it.
                Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { onClosePanel() } })
                HeaderPanel(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    onClose = onClosePanel,
                    content = panelContent,
                )
            }
        }
    }
}

/**
 * The guide by time, upright: each channel's logo and its programmes under the times, on the same
 * list position as the list beside it. Events (Live, Upcoming, Feeds) have no times: their cards.
 */
@Composable
private fun UprightGrid(
    rows: List<ChannelRow>,
    window: GuideWindow,
    listState: LazyListState,
    onPlay: (Int) -> Unit,
    onShowFrom: (Instant) -> Unit,
) {
    val scope = rememberCoroutineScope()
    // Its own scroll position, kept level with the list's.
    val gridState = rememberLazyListState(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
    LaunchedEffect(Unit) {
        snapshotFlow {
            listState.firstVisibleItemIndex
        }.collect {
            if (!gridState.isScrollInProgress) {
                gridState.scrollToItem(
                    it,
                )
            }
        }
    }
    LaunchedEffect(Unit) {
        snapshotFlow {
            gridState.firstVisibleItemIndex
        }.collect {
            if (gridState.isScrollInProgress) {
                listState.scrollToItem(
                    it,
                )
            }
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 8.dp).guideSwipe(window, GridLogoWidth, onShowFrom)) {
        GuideTimes(window, visible = true, guideStart = GridLogoWidth)
        LazyColumn(
            state = gridState,
            contentPadding = PaddingValues(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            itemsIndexed(rows, key = { _, row -> row.key }) { index, row ->
                Row(Modifier.fillMaxWidth().height(GuideRowHeight), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.width(GridLogoWidth).fillMaxHeight().onTap { onPlay(index) },
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        ChannelIcon(row.channel)
                    }
                    val card = row.event
                    if (card != null) {
                        Row(
                            Modifier.weight(
                                1f,
                            ).fillMaxHeight().background(
                                CardBackground,
                                RoundedCornerShape(8.dp),
                            ).onTap { onPlay(index) }
                                .padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (card.badge.isNotEmpty()) {
                                Badge(card)
                                Spacer(Modifier.width(8.dp))
                            }
                            BasicText(
                                listOfNotNull(row.title, card.line1).joinToString(" · "),
                                style = LineStyle,
                                color = { Color.White },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        Box(Modifier.weight(1f).fillMaxHeight()) {
                            GuideStrip(
                                row,
                                window,
                                focusSoon = { step -> scope.launch { step() } },
                                onVertical = { false },
                                registerBoxAt = {},
                                onShowFrom = onShowFrom,
                                onClick = { onPlay(index) },
                                onFocusCell = {},
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The logo column of the upright guide by time. */
private val GridLogoWidth = 60.dp

/** One channel: its number, logo and name, and what's on now (an event: its card's lines). Long press: its pop-up. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UprightRow(row: ChannelRow, moving: Boolean, onLongClick: () -> Unit, onClick: () -> Unit) {
    val card = row.event
    val now = row.details
    // An event's time and badge, or what's on the channel now and when it ends.
    val line = when {
        card != null -> listOfNotNull(card.line1, card.line2).joinToString(" · ")
        now != null -> listOfNotNull(now.title, now.time).joinToString(" · ")
        else -> row.subtitle
    }
    Row(
        Modifier
            .fillMaxWidth()
            .background(CardBackground, RoundedCornerShape(12.dp))
            .then(if (moving) Modifier.border(3.dp, Amber, RoundedCornerShape(12.dp)) else Modifier)
            .combinedClickable(
                onLongClick = if (card == null || card.badgeKind == BadgeKind.FEED) onLongClick else null,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            if (row.leftBottom != null) row.leftTop + "\n" + row.leftBottom else row.leftTop,
            Modifier.width(52.dp),
            style = NumberStyle,
            color = { Dim },
        )
        ChannelIcon(row.channel)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            BasicText(
                row.title,
                style = NameStyle,
                color = { Color.White },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (card != null && card.badge.isNotEmpty()) Box(Modifier.padding(top = 4.dp)) { Badge(card) }
            line?.let {
                Spacer(
                    Modifier.height(2.dp),
                )
                BasicText(it, style = LineStyle, color = { Dim }, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private val NumberStyle = TextStyle(fontSize = 14.sp)
private val NameStyle = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Medium)
private val LineStyle = TextStyle(fontSize = 14.sp)
