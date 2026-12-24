package app.openhikes.core.designsystem

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

enum class ButtonRole {
    PRIMARY,
    SECONDARY,
    DESTRUCTIVE
}

/**
 * OpenHikes Action Button with Glass/Material styling and role colors.
 */
@Composable
fun RoleButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    role: ButtonRole = ButtonRole.PRIMARY
) {
    val contentColor = when (role) {
        ButtonRole.PRIMARY -> MaterialTheme.colorScheme.primary
        ButtonRole.SECONDARY -> MaterialTheme.colorScheme.onSurface
        ButtonRole.DESTRUCTIVE -> MaterialTheme.colorScheme.error
    }

    Box(
        modifier = modifier
            .liquidGlass(shape = CircleShape, elevation = 6.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(20.dp)
                )
            }
            Text(
                text = text,
                color = contentColor,
                style = MaterialTheme.typography.labelLarge
            )
        }
    }
}
