package app.hub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * The green Update button an app shows once a new version is downloaded (app.hub.lifecycle.AppUpkeep's
 * updateReady), the same in every app: nothing installs until it's chosen. A pill for touch;
 * with a remote, apps put it among their rail's actions instead.
 */
@Composable
fun UpdateButton(version: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = LocalTokens.current
    BasicText(
        "Update",
        modifier
            .clearAndSetSemantics {
                contentDescription = "Update to $version"
                role = Role.Button
                onClick {
                    onClick()
                    true
                }
            }
            .background(tokens.update, RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        style = tokens.body.copy(fontWeight = FontWeight.Bold),
        color = { tokens.onUpdate },
    )
}
