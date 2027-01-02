package app.hub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** A short message along the bottom, with an optional action ("Undo"). */
class Notice(val text: String, val action: String? = null, val onAction: (() -> Unit)? = null)

/**
 * The messages along the bottom, one at a time, each for [showMs]. Kept by the view model (so a
 * message survives the screen being rebuilt); [NoticeBar] draws [current].
 *
 * A message waits its turn behind the one showing, so two in a row both get read, unless it
 * [replaces][show] it: a run of the same kind ("… swapped with …" on each press of Reorder), where
 * only the latest matters and waiting would put the screen behind the presses.
 */
class Notices(private val scope: CoroutineScope, private val showMs: Long = 3_000) {
    private val _current = MutableStateFlow<Notice?>(null)
    val current: StateFlow<Notice?> = _current.asStateFlow()
    private val waiting = ArrayDeque<Notice>()
    private var timer: Job? = null

    fun show(text: String, action: String? = null, replace: Boolean = false, onAction: (() -> Unit)? = null) {
        val notice = Notice(text, action, onAction)
        if (replace) waiting.clear()
        if (_current.value == null || replace) {
            display(
                notice,
            )
        } else if (waiting.size < MAX_WAITING) {
            waiting.addLast(notice)
        }
    }

    /** The action was taken (or the message was dismissed): on to the next. */
    fun dismiss() = display(waiting.removeFirstOrNull())

    private fun display(notice: Notice?) {
        timer?.cancel()
        _current.value = notice
        if (notice != null) {
            timer = scope.launch {
                delay(showMs)
                display(waiting.removeFirstOrNull())
            }
        }
    }

    private companion object {
        /** More than this waiting and the newest are dropped: they'd be stale by their turn. */
        const val MAX_WAITING = 2
    }
}

/** [notice] along the bottom (place it with the modifier: Alignment.BottomCenter in a Box). */
@Composable
fun NoticeBar(notice: Notice?, modifier: Modifier = Modifier, onDismiss: () -> Unit = {}) {
    notice ?: return
    val tokens = LocalTokens.current
    Row(
        modifier
            .padding(bottom = 32.dp)
            .background(tokens.focused, RoundedCornerShape(tokens.corner))
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(notice.text, style = tokens.body.copy(fontSize = 18.sp), color = { tokens.onFocused })
        if (notice.action != null && notice.onAction != null) {
            Spacer(Modifier.width(20.dp))
            BasicText(
                notice.action,
                Modifier.clickable {
                    notice.onAction.invoke()
                    onDismiss()
                },
                style = tokens.body.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold),
                color = { tokens.onFocused },
            )
        }
    }
}
