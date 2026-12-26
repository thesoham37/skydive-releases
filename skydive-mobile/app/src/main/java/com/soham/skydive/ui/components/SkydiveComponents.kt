package com.soham.skydive.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.soham.skydive.R
import com.soham.skydive.session.OrbState
import com.soham.skydive.session.SessionState
import com.soham.skydive.ui.theme.SkydiveThemeTokens
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/**
 * Custom SKYDIVE MOBILE brand logo (`R.drawable.skydive_logo`) wrapped with crisp rounded
 * corners and a subtle border so it integrates seamlessly in both dark and light mode.
 */
@Composable
fun SkydiveBrandLogo(
    size: Dp = 32.dp,
    orbState: OrbState? = null,
    modifier: Modifier = Modifier,
) {
    val semantic = SkydiveThemeTokens.colors
    val borderColor = when (orbState) {
        null -> semantic.subtleBorder
        OrbState.IDLE -> semantic.sky.copy(alpha = 0.55f)
        OrbState.LISTENING -> Color(0xFF22D3EE)
        OrbState.THINKING -> semantic.indigo
        OrbState.EXECUTING -> semantic.emerald
        OrbState.PAUSED -> semantic.amber
        OrbState.COMPLETED -> semantic.emerald
        OrbState.ERROR -> semantic.coral
    }
    val shape = RoundedCornerShape(size * 0.24f)
    Surface(
        modifier = modifier.size(size),
        shape = shape,
        color = Color.White,
        border = BorderStroke(if (orbState != null) 1.5.dp else 1.dp, borderColor),
    ) {
        Image(
            painter = painterResource(id = R.drawable.skydive_logo),
            contentDescription = "SKYDIVE MOBILE logo",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .clip(shape),
        )
    }
}

/**
 * Clean-room SKYDIVE MOBILE orbital dive emblem rendered with Compose Canvas.
 */
@Composable
fun SkydiveOrbEmblem(
    orbState: OrbState = OrbState.IDLE,
    size: Dp = 28.dp,
    modifier: Modifier = Modifier,
) {
    val semantic = SkydiveThemeTokens.colors
    val accent = when (orbState) {
        OrbState.IDLE -> semantic.sky
        OrbState.LISTENING -> Color(0xFF22D3EE)
        OrbState.THINKING -> semantic.indigo
        OrbState.EXECUTING -> semantic.emerald
        OrbState.PAUSED -> semantic.amber
        OrbState.COMPLETED -> semantic.emerald
        OrbState.ERROR -> semantic.coral
    }
    Canvas(modifier = modifier.size(size)) {
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val minDim = this.size.minDimension
        val coreR = minDim * 0.34f
        val ringR = minDim * 0.44f

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xFF1A2942), Color(0xFF0A1120)),
                center = Offset(cx - coreR * 0.25f, cy - coreR * 0.25f),
                radius = coreR * 1.4f,
            ),
            radius = coreR,
            center = Offset(cx, cy),
        )
        drawCircle(
            color = accent.copy(alpha = 0.85f),
            radius = ringR,
            center = Offset(cx, cy),
            style = Stroke(width = maxOf(1.6f, minDim * 0.07f)),
        )
        val dotAngle = -Math.PI / 4.0
        drawCircle(
            color = accent,
            radius = maxOf(1.8f, minDim * 0.075f),
            center = Offset(
                cx + (ringR * cos(dotAngle)).toFloat(),
                cy + (ringR * sin(dotAngle)).toFloat(),
            ),
        )
        val w = coreR * 0.46f
        val h = coreR * 0.32f
        val chevron = Path().apply {
            moveTo(cx - w, cy + h * 0.45f)
            lineTo(cx, cy - h * 0.85f)
            lineTo(cx + w, cy + h * 0.45f)
        }
        drawPath(
            path = chevron,
            color = accent,
            style = Stroke(
                width = maxOf(1.6f, minDim * 0.075f),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
    }
}

@Composable
fun StatusPill(
    text: String,
    contentColor: Color,
    containerColor: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = containerColor,
        border = BorderStroke(1.dp, contentColor.copy(alpha = 0.32f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(13.dp),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = contentColor,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun SectionHeader(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (trailing != null) {
            Spacer(modifier = Modifier.width(8.dp))
            trailing()
        }
    }
}

/**
 * Persistent compact cancellation banner enforcing the single immediate Stop invariant.
 */
@Composable
fun ActiveRunStopBanner(
    visible: Boolean,
    orbState: OrbState,
    sessionState: SessionState,
    statusDetail: String?,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = SkydiveThemeTokens.colors
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
        modifier = modifier,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            shape = MaterialTheme.shapes.medium,
            color = semantic.skyContainer,
            border = BorderStroke(1.dp, semantic.sky.copy(alpha = 0.45f)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SkydiveOrbEmblem(orbState = orbState, size = 26.dp)
                    Column {
                        Text(
                            text = sessionState.name.replace('_', ' '),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = statusDetail?.takeIf { it.isNotBlank() } ?: orbState.accessibilityLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = onStop,
                    modifier = Modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = semantic.coral,
                        contentColor = Color.White,
                    ),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Stop")
                }
            }
        }
    }
}

@Composable
fun EmptyStateCard(
    icon: ImageVector,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    primaryActionLabel: String? = null,
    onPrimaryAction: (() -> Unit)? = null,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, SkydiveThemeTokens.colors.subtleBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SkydiveThemeTokens.colors.skyContainer,
            ) {
                Box(modifier = Modifier.padding(14.dp)) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = SkydiveThemeTokens.colors.sky,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (primaryActionLabel != null && onPrimaryAction != null) {
                Spacer(modifier = Modifier.height(18.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = onPrimaryAction,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text(primaryActionLabel)
                    }
                    if (secondaryActionLabel != null && onSecondaryAction != null) {
                        OutlinedButton(
                            onClick = onSecondaryAction,
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text(secondaryActionLabel)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ConfirmDestructiveDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val semantic = SkydiveThemeTokens.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = { Text(message, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = semantic.coral,
                    contentColor = Color.White,
                ),
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Cancel")
            }
        },
    )
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
        bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
        bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}

fun formatDurationSeconds(seconds: Long?): String {
    if (seconds == null || seconds < 0L) return "—"
    val hrs = seconds / 3600L
    val mins = (seconds % 3600L) / 60L
    val secs = seconds % 60L
    return when {
        hrs > 0L -> "${hrs}h ${mins}m"
        mins > 0L -> "${mins}m ${secs}s"
        else -> "${secs}s"
    }
}
