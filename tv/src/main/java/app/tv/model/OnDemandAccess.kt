package app.tv.model

import java.io.IOException

/** Whether this device's Media Hub gives it its movies and shows. On Demand itself is always there. */
enum class OnDemandAccess {
    /** Not asked yet, or it couldn't be. */
    UNKNOWN,
    ALLOWED,

    /** The hub has it, but its owner hasn't allowed this device. */
    NOT_ALLOWED,

    /** The hub has none set up. */
    NOT_SET_UP,

    /** This device isn't connected to a hub. */
    NO_HUB,
}

/**
 * There are no movies and shows for this device from a hub; [access] is why. The screen says only that there
 * are no sources, whichever it is: the hub is one source of On Demand, not what decides it.
 */
class OnDemandRefused(val access: OnDemandAccess, cause: Throwable? = null) : IOException("No sources", cause)
