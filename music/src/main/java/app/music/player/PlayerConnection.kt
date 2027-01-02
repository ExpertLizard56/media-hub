package app.music.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.hub.diagnostics.EventLog
import app.music.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The screens' handle on [PlaybackService]: what's playing, and the buttons. Nothing outside this
 * package sees a Media3 type; tracks go in as [Track]s and come out as ids.
 *
 * The queue is saved as it changes ([QueueMemory]), so the app opens where it was left, paused.
 */
class PlayerConnection(private val context: Context, private val memory: QueueMemory) {
    enum class Repeat { OFF, ALL, ONE }

    data class State(
        val connected: Boolean = false,
        /** The queue in play order (shuffled order when shuffling), as track ids. */
        val queue: List<String> = emptyList(),
        /** Where in [queue] the current track is; -1 with nothing loaded. */
        val position: Int = -1,
        val isPlaying: Boolean = false,
        val isBuffering: Boolean = false,
        val positionMs: Long = 0,
        val durationMs: Long = 0,
        val shuffle: Boolean = false,
        val repeat: Repeat = Repeat.OFF,
        val error: String? = null,
    ) {
        val currentId: String? get() = queue.getOrNull(position)
        val upNext: List<String> get() = if (position < 0) emptyList() else queue.drop(position + 1)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var controller: MediaController? = null
    private var ticker: Job? = null

    /** Turns saved ids back into tracks (the library may have changed since). */
    var resolve: (String) -> Track? = { null }

    /** Which song a shuffle starts with (the smart shuffle's first pick). */
    var shuffleStart: (List<Track>) -> Int = { it.indices.random() }

    /** The phone's own copy of a track, if downloaded: played instead of streaming it. */
    var localFile: (String) -> java.io.File? = { null }

    fun connect() {
        if (controller != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            val c = runCatching { future.get() }.getOrElse {
                EventLog.error("player_connect_failed", it)
                return@addListener
            }
            controller = c
            c.addListener(listener)
            if (c.mediaItemCount == 0) restore(c)
            publish()
        }, ContextCompat.getMainExecutor(context))
    }

    /** True once the playback service is reached: [play] does nothing before then. */
    val connected: Boolean get() = controller != null

    /** Plays [tracks] from [start] (shuffled from a random track when [shuffle]). */
    fun play(tracks: List<Track>, start: Int = 0, shuffle: Boolean = false) {
        val c = controller ?: return
        if (tracks.isEmpty()) return
        c.shuffleModeEnabled = shuffle
        val first = if (shuffle) shuffleStart(tracks).coerceIn(tracks.indices) else start.coerceIn(tracks.indices)
        c.setMediaItems(tracks.map(::mediaItem), first, 0)
        c.prepare()
        c.play()
        EventLog.event("play", "tracks" to tracks.size, "start" to first, "shuffle" to shuffle)
    }

    fun playPause() {
        val c = controller ?: return
        if (c.playbackState == Player.STATE_ENDED) c.seekTo(0, 0)
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        if (c.isPlaying) c.pause() else c.play()
    }

    fun next() = controller?.seekToNext() ?: Unit

    /** Back to the start of the track, or the one before if it's just begun (as every player does). */
    fun previous() = controller?.seekToPrevious() ?: Unit

    fun seekTo(ms: Long) {
        // Noted first: the controller tells its listeners about the seek while seekTo is still running.
        seekedTo = ms to SystemClock.elapsedRealtime()
        shown = controller?.currentMediaItem?.mediaId to ms
        controller?.seekTo(ms)
        _state.value = _state.value.copy(positionMs = ms)
    }

    // Just after a seek the controller can report the old spot for a moment, more than once, which
    // pulled the bar back after letting go (Oct 13, twice). So for 2 s after a seek nothing
    // from before it counts, and besides that the position never steps back a little within a song
    // on its own: only a seek, a new song or a big jump (repeat, Previous) moves it back.
    private var seekedTo: Pair<Long, Long>? = null
    private var shown: Pair<String?, Long>? = null

    private fun position(c: MediaController): Long {
        var now = c.currentPosition.coerceAtLeast(0)
        val id = c.currentMediaItem?.mediaId
        seekedTo?.let { (target, at) ->
            val since = SystemClock.elapsedRealtime() - at
            if (since > 2_000) {
                seekedTo = null
            } // Before the target, or further past it than the time since (a position from before a
            // seek backwards): not where the player can be.
            else if (now < target - 250 || now > target + since + 500) {
                now = target
            }
        }
        shown?.let { (lastId, last) ->
            if (lastId == id && now < last && last - now < 2_000) now = last
        }
        shown = id to now
        return now
    }

    fun toggleShuffle() {
        val c = controller ?: return
        c.shuffleModeEnabled = !c.shuffleModeEnabled
    }

    fun cycleRepeat() {
        val c = controller ?: return
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    /** Right after the current track. */
    fun playNext(track: Track) {
        val c = controller ?: return
        if (c.mediaItemCount == 0) return play(listOf(track))
        c.addMediaItem(c.currentMediaItemIndex + 1, mediaItem(track))
    }

    /** At the end of the queue. */
    fun addToQueue(tracks: List<Track>) {
        val c = controller ?: return
        if (c.mediaItemCount == 0) return play(tracks)
        c.addMediaItems(tracks.map(::mediaItem))
    }

    /** Jumps to the track at [position] in [State.queue]. */
    fun skipTo(position: Int) {
        val c = controller ?: return
        val index = playOrder(c).getOrNull(position) ?: return
        c.seekTo(index, 0)
        c.play()
    }

    /**
     * Moves a queued track from [from] to [to] (positions in [State.queue]). When shuffling, the
     * shuffled order is first made the queue's own order and shuffle turned off, so what was coming
     * next stays exactly as it was, and the move is then simply a move. Nothing stops or restarts.
     */
    fun move(from: Int, to: Int) {
        val c = controller ?: return
        if (from == to) return
        val order = playOrder(c)
        if (from !in order.indices || to !in order.indices) return
        if (c.shuffleModeEnabled) {
            val current = (0 until c.mediaItemCount).toMutableList()
            for (k in order.indices) {
                val i = current.indexOf(order[k])
                if (i != k) {
                    c.moveMediaItem(i, k)
                    current.add(k, current.removeAt(i))
                }
            }
            c.shuffleModeEnabled = false
        }
        c.moveMediaItem(from, to)
        EventLog.event("queue_moved", "from" to from, "to" to to)
    }

    /** Takes the track at [position] in [State.queue] out of the queue. */
    fun removeAt(position: Int) {
        val c = controller ?: return
        val index = playOrder(c).getOrNull(position) ?: return
        if (index != c.currentMediaItemIndex) c.removeMediaItem(index)
    }

    /** Takes these songs out of the queue, the playing one too (the next one plays on). True if that emptied it. */
    fun removeTracks(trackIds: Set<String>): Boolean {
        val c = controller ?: return false
        if (c.mediaItemCount == 0) return false
        for (i in c.mediaItemCount - 1 downTo 0) {
            if (c.getMediaItemAt(i).mediaId in trackIds) c.removeMediaItem(i)
        }
        return c.mediaItemCount == 0
    }

    /**
     * The song that failed (no network yet, the hub away for a moment) is tried again from where it
     * was: called when the network comes back. It plays on only if it was meant to be playing.
     */
    fun retryIfFailed() {
        val c = controller ?: return
        if (c.playerError == null || c.mediaItemCount == 0) return
        EventLog.event("playback_retry", "track" to c.currentMediaItem?.mediaId)
        c.prepare()
    }

    fun clearError() {
        _state.value = _state.value.copy(error = null)
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            publish()
            if (events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                )
            ) {
                save()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            _state.value = _state.value.copy(
                error = when (error.errorCode) {
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                    -> "Can't reach your music right now"

                    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
                    -> "That song isn't in the library any more"

                    else -> "Couldn't play that song"
                },
            )
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) startTicking() else save()
        }
    }

    private fun publish() {
        val c = controller ?: return
        val order = playOrder(c)
        _state.value = _state.value.copy(
            connected = true,
            queue = order.map { c.getMediaItemAt(it).mediaId },
            position = order.indexOf(c.currentMediaItemIndex).takeIf { c.mediaItemCount > 0 } ?: -1,
            isPlaying = c.isPlaying,
            isBuffering = c.playbackState == Player.STATE_BUFFERING,
            positionMs = position(c),
            durationMs = c.duration.takeIf { it > 0 } ?: 0,
            shuffle = c.shuffleModeEnabled,
            repeat = when (c.repeatMode) {
                Player.REPEAT_MODE_ALL -> Repeat.ALL
                Player.REPEAT_MODE_ONE -> Repeat.ONE
                else -> Repeat.OFF
            },
        )
    }

    /** The queue's items in the order they'll play: shuffled when shuffling. */
    private fun playOrder(c: Player): List<Int> {
        val timeline = c.currentTimeline
        if (timeline.isEmpty) return emptyList()
        val order = ArrayList<Int>(timeline.windowCount)
        var i = timeline.getFirstWindowIndex(c.shuffleModeEnabled)
        while (i != C_INDEX_UNSET && order.size < timeline.windowCount) {
            order += i
            i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, c.shuffleModeEnabled)
        }
        return order
    }

    /** While playing, the position moves on its own; the screens see it twice a second. */
    private fun startTicking() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            var sinceSave = 0
            while (isActive) {
                val c = controller ?: break
                if (!c.isPlaying) break
                _state.value = _state.value.copy(
                    positionMs = position(c),
                    durationMs = c.duration.takeIf { it > 0 } ?: 0,
                )
                if (++sinceSave >= 20) {
                    sinceSave = 0
                    save()
                }
                delay(500)
            }
        }
    }

    private fun save() {
        val c = controller ?: return
        if (c.mediaItemCount == 0) return memory.clear()
        memory.save(
            QueueMemory.Saved(
                trackIds = (0 until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId },
                index = c.currentMediaItemIndex,
                positionMs = position(c),
                shuffle = c.shuffleModeEnabled,
            ),
        )
    }

    /** The saved queue, back in the player, paused where it was. */
    private fun restore(c: MediaController) {
        val saved = memory.read() ?: return
        val pairs = saved.trackIds.mapIndexedNotNull { i, id -> resolve(id)?.let { i to it } }
        if (pairs.isEmpty()) return
        val index = pairs.indexOfFirst { it.first == saved.index }
        c.shuffleModeEnabled = saved.shuffle
        c.setMediaItems(
            pairs.map { mediaItem(it.second) },
            index.coerceAtLeast(0),
            if (index >= 0) saved.positionMs else 0,
        )
        c.prepare()
        EventLog.event("queue_restored", "tracks" to pairs.size)
    }

    private fun mediaItem(track: Track): MediaItem = MediaItem.Builder()
        .setMediaId(track.id)
        .setUri(localFile(track.id)?.let(Uri::fromFile) ?: Uri.parse(track.streamUrl))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artist.ifEmpty { null })
                .setAlbumTitle(track.album.ifEmpty { null })
                .setAlbumArtist(track.albumArtist.ifEmpty { null })
                .setTrackNumber(track.trackNumber.takeIf { it > 0 })
                .setArtworkUri(track.artUrl?.let(Uri::parse))
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .build(),
        )
        .build()

    private companion object {
        val C_INDEX_UNSET = androidx.media3.common.C.INDEX_UNSET
    }
}
