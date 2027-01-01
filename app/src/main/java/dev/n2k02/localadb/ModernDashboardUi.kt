package dev.n2k02.localadb

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.animation.core.tween
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp

/** Accessible, status-based accents shared by Home, Apps and Adb. */
internal enum class DashboardTone(val accent: Color) {
    GOOD(Color(0xFF57E3AB)),
    INFO(Color(0xFF87C5FF)),
    WARN(Color(0xFFFFD186)),
    ERROR(Color(0xFFFF8E98)),
    NEUTRAL(Color(0xFFBAC7DB));

    // Dark surfaces use the original bright palette; light surfaces need darker ink.
    fun inkFor(lightSurface: Boolean): Color = if (!lightSurface) accent else when (this) {
        GOOD -> Color(0xFF08633E)
        INFO -> Color(0xFF12558D)
        WARN -> Color(0xFF805000)
        ERROR -> Color(0xFF9E2536)
        NEUTRAL -> Color(0xFF425269)
    }

    val uiAccent: Color
        @Composable get() = inkFor(MaterialTheme.colorScheme.surface.luminance() > 0.5f)
}

/** LocalADB's dark palette follows the approved dashboard; keep the shared theme's
 * typography, shapes and light appearance. */
@Composable
internal fun LocalAdbVisualTheme(content: @Composable () -> Unit) {
    val original = MaterialTheme.colorScheme
    val scheme = remember(original) {
        if (original.surface.luminance() > 0.5f) original else original.copy(
        background = Color(0xFF0C0E16),
        surface = Color(0xFF121520),
        surfaceContainerLowest = Color(0xFF0C0E16),
        surfaceContainerLow = Color(0xFF191D2A),
        surfaceContainer = Color(0xFF141824),
        surfaceContainerHigh = Color(0xFF232838),
        surfaceContainerHighest = Color(0xFF2B3142),
        surfaceVariant = Color(0xFF2B3142),
        onSurface = Color(0xFFF4F5FA),
        onSurfaceVariant = Color(0xFFD1D7E6),
        outline = Color(0xFF707A91),
        outlineVariant = Color(0xFF3B4357),
        primary = Color(0xFF86B5FF),
        onPrimary = Color(0xFF101D34),
        primaryContainer = Color(0xFF304B7B),
        onPrimaryContainer = Color(0xFFDDE9FF),
        secondaryContainer = Color(0xFF304B7B),
        onSecondaryContainer = Color(0xFFDDE9FF),
        errorContainer = Color(0xFF422B35),
        onErrorContainer = Color(0xFFFFADB7),
    )
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

/** A single shared visual system; no oversized page headers or nested screens. */
@Composable
internal fun ModernPanel(
    modifier: Modifier = Modifier,
    tone: DashboardTone = DashboardTone.INFO,
    compact: Boolean = false,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    Surface(
        modifier = modifier,
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.85f)),
    ) {
        Box(Modifier.padding(if (compact) 12.dp else 16.dp)) { content() }
    }
}

@Composable
internal fun ModernStatusChip(
    text: String,
    tone: DashboardTone,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    icon: ImageVector? = when (tone) {
        DashboardTone.GOOD -> Icons.Rounded.CheckCircle
        DashboardTone.WARN -> Icons.Rounded.Schedule
        DashboardTone.ERROR -> Icons.Rounded.ErrorOutline
        DashboardTone.INFO -> Icons.Rounded.Info
        DashboardTone.NEUTRAL -> null
    },
) {
    val shape = RoundedCornerShape(50)
    val ink by animateColorAsState(tone.uiAccent, animationSpec = tween(120), label = "status ink")
    Surface(
        modifier = modifier,
        shape = shape,
        color = ink.copy(alpha = 0.15f),
        contentColor = ink,
        border = BorderStroke(1.dp, ink.copy(alpha = 0.35f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = if (compact) 8.dp else 10.dp,
                vertical = if (compact) 4.dp else 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(if (compact) 12.dp else 14.dp))
            }
            Text(text, style = if (compact) MaterialTheme.typography.labelSmall
                else MaterialTheme.typography.labelMedium, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun ModernSectionHeader(
    title: String,
    icon: ImageVector,
    tone: DashboardTone,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    status: String? = null,
    statusTone: DashboardTone = tone,
    compact: Boolean = false,
    trailingAction: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = RoundedCornerShape(15.dp),
            color = tone.uiAccent.copy(alpha = 0.12f),
            modifier = Modifier.size(if (compact) 38.dp else 45.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = tone.uiAccent,
                    modifier = Modifier.size(if (compact) 20.dp else 25.dp))
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (compact) 2 else 3,
                    overflow = TextOverflow.Ellipsis)
            }
        }
        if (status != null || trailingAction != null) {
            Column(horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                trailingAction?.invoke()
                if (status != null) ModernStatusChip(status, statusTone, compact = compact)
            }
        }
    }
}

@Composable
internal fun ModernMetric(
    label: String,
    value: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    tone: DashboardTone = DashboardTone.INFO,
    compact: Boolean = false,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 5.dp, vertical = if (compact) 6.dp else 11.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(icon, contentDescription = null, tint = tone.uiAccent,
                modifier = Modifier.size(if (compact) 15.dp else 19.dp))
            Text(label, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            Text(value, style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Two-line metrics preserve the 1×4 Home summary without tall nested tiles. */
@Composable
internal fun HomeMetric(
    label: String, value: String, icon: ImageVector, modifier: Modifier,
    tone: DashboardTone = DashboardTone.INFO,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 3.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Icon(icon, contentDescription = null, tint = tone.uiAccent,
                    modifier = Modifier.size(13.dp))
                Text(label, style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(value, style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (tone == DashboardTone.GOOD && value != "2000")
                    tone.uiAccent else MaterialTheme.colorScheme.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
