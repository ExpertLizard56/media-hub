package app.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text

/**
 * Reorder on a touch screen, which has no Up and Down keys (Oct 3): buttons along the bottom, over
 * the list, for the row being moved ([title]).
 */
@Composable
internal fun BoxScope.TouchMoveBar(title: String, onMove: (down: Boolean) -> Unit, onDone: () -> Unit) {
    Row(
        Modifier
            .align(Alignment.BottomCenter)
            .padding(bottom = 24.dp)
            .background(DetailsBackground, RoundedCornerShape(28.dp))
            .border(1.dp, DetailsEdge, RoundedCornerShape(28.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "Moving $title",
            color = Color.White,
            fontSize = 16.sp,
            maxLines = 1,
            modifier = Modifier.padding(start = 8.dp, end = 4.dp),
        )
        MoveButton(Icons.Filled.KeyboardArrowUp, "Up") { onMove(false) }
        MoveButton(Icons.Filled.KeyboardArrowDown, "Down") { onMove(true) }
        MoveButton(Icons.Filled.Check, "Done", onDone)
    }
}

@Composable
private fun MoveButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).background(FocusedBackground, CircleShape).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = FocusedText)
    }
}
