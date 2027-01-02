package app.tv.ui

import app.tv.model.Channel
import app.tv.repository.ChannelRepository
import app.tv.repository.Section
import java.time.Instant

sealed interface Screen {
    data object Loading : Screen
    data object Channels : Screen
    data object Playing : Screen
}

/** Settings, Lineup, open in the Settings box over the guide: its groups, or one group's channels. */
sealed interface Lineup {
    data class Groups(
        val groups: List<ChannelRepository.Group>,
        /** Group to highlight on entry — the one just left, when coming back from it. */
        val focusKey: String?,
    ) : Lineup
    data class Channels(val group: ChannelRepository.Group, val choices: List<ChannelRepository.ChannelChoice>) :
        Lineup
}

data class UiState(
    val screen: Screen = Screen.Loading,
    val channels: List<Channel> = emptyList(),
    /** [channels] ready to draw; built with them so the list screen does no parsing. */
    val rows: List<ChannelRow> = emptyList(),
    /** How [channels] splits into sports/entertainment/news networks, live and upcoming events, event feeds. */
    val sections: List<Section> = emptyList(),
    /** Index into [channels] of the channel playing, or last played. */
    val currentIndex: Int = 0,
    /** The stretch of time [rows]' guide cells were laid out for. */
    val window: GuideWindow = GuideWindow.at(Instant.now()),
    /** Minutes the guide is scrolled on from where it rests (the half hour of now); never negative. */
    val guideShift: Int = 0,
    /** A downloaded update waiting for its Update button: the version it brings. */
    val updateReady: String? = null,
    /** Neither an IPTV provider nor private channels set up : the list says where to add them. */
    val noSources: Boolean = false,
    /** Why no channels came back from what's set up, said where the list would be; null if they did. */
    val loadProblem: String? = null,
)
