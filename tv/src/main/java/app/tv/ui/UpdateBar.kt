package app.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.hub.ui.LocalTokens
import app.hub.ui.UpdateButton
import app.hub.ui.remoteRing

/*
 * A downloaded update, said where the person is looking (Nov 9). It was a row in the sidebar alone,
 * where it was easy to miss (the Music app moved its Update bar to every screen on Nov 1 for the same
 * reason): now a green Update bar sits along the bottom of the guide, at the bottom of the box
 * Settings, Search and Lineup open in (which keeps the sidebar out of reach), and a small note in the
 * corner of the picture while a channel is full screen.
 */

/** The version text both say. */
private fun ready(version: String) = "A new version of TV is ready ($version)"

/**
 * Along the bottom of the guide, and at the bottom of the Settings, Search and Lineup box: what's
 * waiting, and the shared green [UpdateButton] to put it in (nothing installs until it's chosen).
 * With a remote the button takes the highlight like anything else (the rail's Update row stays too).
 */
@Composable
internal fun UpdateBar(
    version: String,
    onInstall: () -> Unit,
    modifier: Modifier = Modifier,
    /** Where Down from the last channel of the guide goes (ChannelListScreen asks for it). */
    focusRequester: FocusRequester? = null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .background(DetailsBackground, RoundedCornerShape(12.dp))
            .border(1.dp, DetailsEdge, RoundedCornerShape(12.dp))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(ready(version), color = Dim, style = TvTokens.body, modifier = Modifier.weight(1f))
        UpdateButton(
            version,
            onInstall,
            Modifier.remoteRing()
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
        )
    }
}

/**
 * The same news over the picture while a channel is full screen: a small note in the corner, never
 * over what's on (the remote's keys are the player's there, so nothing to press: Back shows the
 * guide, with the bar above the list).
 */
@Composable
internal fun UpdateNote(version: String, modifier: Modifier = Modifier) {
    Text(
        ready(version),
        color = LocalTokens.current.update,
        style = BannerLineStyle,
        maxLines = 1,
        modifier = modifier
            .background(BannerBackground, RoundedCornerShape(8.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}
