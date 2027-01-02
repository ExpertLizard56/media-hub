package app.tv.player

/** What the UI needs to know about playback, without touching Media3. */
sealed interface PlayerStatus {
    data object Idle : PlayerStatus
    data object Starting : PlayerStatus
    data object Playing : PlayerStatus
    data object Buffering : PlayerStatus
    data class Failed(val message: String) : PlayerStatus
}

/** Where playback is in the channel's recording (see [LivePlayer.timeshift]). */
data class TimeshiftStatus(
    val paused: Boolean,
    /** How far behind live; 0 when at live. */
    val behindMs: Long,
    /** How much is recorded and can be skipped back through. */
    val recordedMs: Long,
)
