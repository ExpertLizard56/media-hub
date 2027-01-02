package app.tv.source.antenna

/**
 * What the antenna's channels are called by, from the hub (server/src/antenna) or an HDHomeRun
 * itself. Their answers are read by the Rust core (shared/core/src/tuner.rs), which uses the same two.
 */
object AntennaParser {
    const val SOURCE_ID = "antenna"

    /**
     * The category antenna channels go in. "Locals" in the name puts it with the other local
     * stations (repository/Locals.kt), under Locals in the sidebar (Sep 29).
     */
    const val CATEGORY = "📡 Antenna Locals"
}
