package dev.moduled.manager.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Space inside scrollable content so its final item clears the floating navigation. */
internal val LocalScreenBottomPadding = staticCompositionLocalOf { 0.dp }

@Composable
internal fun ScreenColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = ModuledSpacing.screen,
                end = ModuledSpacing.screen,
                top = ModuledSpacing.section,
                bottom = ModuledSpacing.section + LocalScreenBottomPadding.current,
            ),
        verticalArrangement = Arrangement.spacedBy(ModuledSpacing.section),
        content = content,
    )
}

@Composable
internal fun InfoCard(
    title: String,
    eyebrow: String? = null,
    action: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(),
    ) {
        Column(modifier = Modifier.padding(ModuledSpacing.card)) {
            if (eyebrow != null) {
                Text(
                    text = eyebrow,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(4.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                )
                action?.invoke()
            }
            Spacer(Modifier.height(ModuledSpacing.item))
            Column(verticalArrangement = Arrangement.spacedBy(ModuledSpacing.item), content = content)
        }
    }
}

/** Wrap actions on narrow screens and at large font scales. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActionFlow(content: @Composable () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ModuledSpacing.item),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        content = { content() },
    )
}

internal enum class StatusTone { NEUTRAL, POSITIVE, ATTENTION, ERROR }

/** Informational status, with no fake click action or button-sized padding. */
@Composable
internal fun StatusBadge(text: String, tone: StatusTone = StatusTone.NEUTRAL) {
    val colors = MaterialTheme.colorScheme
    val (container, foreground) = when (tone) {
        StatusTone.NEUTRAL -> colors.surfaceContainerHighest to colors.onSurfaceVariant
        StatusTone.POSITIVE -> colors.secondaryContainer to colors.onSecondaryContainer
        StatusTone.ATTENTION -> colors.tertiaryContainer to colors.onTertiaryContainer
        StatusTone.ERROR -> colors.errorContainer to colors.onErrorContainer
    }
    Surface(shape = CircleShape, color = container, contentColor = foreground) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
internal fun SectionHeading(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        modifier = modifier.padding(horizontal = 4.dp, vertical = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun TonalIcon(icon: ImageVector, modifier: Modifier = Modifier, prominent: Boolean = false) {
    Surface(
        modifier = modifier,
        shape = if (prominent && LocalExpressiveContent.current) MaterialShapes.Cookie6Sided.toShape()
            else MaterialTheme.shapes.medium,
        color = if (prominent) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.secondaryContainer,
        contentColor = if (prominent) MaterialTheme.colorScheme.onPrimaryContainer
            else MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.padding(12.dp))
    }
}

@Composable
internal fun SupportingText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun MonoText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun LabeledValue(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
        Spacer(Modifier.width(8.dp))
        SupportingText(value, Modifier.weight(1f))
    }
}
