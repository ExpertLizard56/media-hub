package app.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

/**
 * The info box opened down over the guide, for Search and Settings (Oct 3): in the
 * box's place and at its width, as tall as what's in it. The highlight stays inside until it's
 * closed (Back); the guide under it can't take it.
 */
@Composable
internal fun HeaderPanel(modifier: Modifier, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onClose)
    Column(
        modifier
            .heightIn(min = DetailsHeight)
            .background(DetailsBackground, RoundedCornerShape(12.dp))
            .border(1.dp, DetailsEdge, RoundedCornerShape(12.dp))
            // Taps on the box itself stay with it.
            .pointerInput(Unit) { detectTapGestures { } }
            .focusProperties { onExit = { cancelFocusChange() } }
            .focusGroup()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}
