package app.hub.ui

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration

/** How the person is using the app: a remote's arrows and Select (the Onn boxes), or a finger. */
enum class Input { REMOTE, TOUCH }

/**
 * The input the screen is being used with. An app provides it once at the top, from [inputOf];
 * components draw for it (a remote's highlight, a finger's pressed state and bigger targets).
 */
val LocalInput = staticCompositionLocalOf { Input.TOUCH }

/** A phone or tablet held upright: layouts that are a column rather than side by side. */
val LocalUpright = staticCompositionLocalOf { false }

/** A device with no touch screen is used with a remote. */
fun inputOf(configuration: Configuration): Input =
    if (configuration.touchscreen == Configuration.TOUCHSCREEN_NOTOUCH) Input.REMOTE else Input.TOUCH

/** [inputOf] for the current configuration. */
@Composable
fun currentInput(): Input = inputOf(LocalConfiguration.current)
