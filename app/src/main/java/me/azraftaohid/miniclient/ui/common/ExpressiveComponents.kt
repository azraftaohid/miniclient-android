package me.azraftaohid.miniclient.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.azraftaohid.miniclient.ui.theme.UiFontFamily

/** Position of an item inside a virtualized unified sheet (`BrowseScreen`, `LicensesScreen`). */
enum class GroupPosition {
    SINGLE,
    FIRST,
    MIDDLE,
    LAST,
}

fun groupPositionOf(index: Int, count: Int): GroupPosition = when {
    count <= 1 -> GroupPosition.SINGLE
    index <= 0 -> GroupPosition.FIRST
    index >= count - 1 -> GroupPosition.LAST
    else -> GroupPosition.MIDDLE
}

/** Flat bordered surface card used across lists, settings, and grouped actions. */
@Composable
fun ExpressiveCard(
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.large,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = shape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        content = content,
    )
}

/** Clickable overload of [ExpressiveCard]. */
@Composable
fun ExpressiveCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = MaterialTheme.shapes.large,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = shape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        content = content,
    )
}

/**
 * A row that visually joins with adjacent rows into a single rounded container while keeping `LazyColumn`
 * virtualization intact. Draws only the outer perimeter stroke so consecutive items never double-stroke.
 */
@Composable
fun GroupedSheetItem(
    position: GroupPosition,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 24.dp,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant,
    dividerIndentStart: Dp = 0.dp,
    dividerIndentEnd: Dp = 0.dp,
    showTopDivider: Boolean = position == GroupPosition.MIDDLE || position == GroupPosition.LAST,
    content: @Composable () -> Unit,
) {
    val shape = when (position) {
        GroupPosition.SINGLE -> RoundedCornerShape(cornerRadius)
        GroupPosition.FIRST -> RoundedCornerShape(topStart = cornerRadius, topEnd = cornerRadius)
        GroupPosition.MIDDLE -> RectangleShape
        GroupPosition.LAST -> RoundedCornerShape(bottomStart = cornerRadius, bottomEnd = cornerRadius)
    }
    Surface(
        modifier = modifier.drawWithContent {
            drawContent()
            drawGroupBorder(position, cornerRadius, borderColor)
        },
        shape = shape,
        color = containerColor,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column {
            if (showTopDivider) {
                HorizontalDivider(
                    modifier = Modifier.padding(start = dividerIndentStart, end = dividerIndentEnd),
                    thickness = 1.dp,
                    color = borderColor,
                )
            }
            content()
        }
    }
}

private fun ContentDrawScope.drawGroupBorder(
    position: GroupPosition,
    cornerRadius: Dp,
    color: Color,
) {
    val strokePx = 1.dp.toPx()
    if (size.width <= strokePx || size.height <= strokePx) return
    val half = strokePx / 2f
    val stroke = Stroke(width = strokePx)
    when (position) {
        GroupPosition.SINGLE -> {
            val r = cornerRadius.toPx().coerceIn(half, minOf(size.width, size.height) / 2f)
            val arcR = (r - half).coerceAtLeast(0f)
            drawRoundRect(
                color = color,
                topLeft = Offset(half, half),
                size = Size(size.width - strokePx, size.height - strokePx),
                cornerRadius = CornerRadius(arcR, arcR),
                style = stroke,
            )
        }
        GroupPosition.MIDDLE -> {
            drawLine(color, Offset(half, 0f), Offset(half, size.height), strokeWidth = strokePx)
            drawLine(
                color,
                Offset(size.width - half, 0f),
                Offset(size.width - half, size.height),
                strokeWidth = strokePx,
            )
        }
        GroupPosition.FIRST -> {
            val r = cornerRadius.toPx().coerceIn(half, minOf(size.width / 2f, size.height))
            val path = Path().apply {
                moveTo(half, size.height)
                lineTo(half, r)
                arcTo(Rect(half, half, 2 * r - half, 2 * r - half), 180f, 90f, false)
                lineTo(size.width - r, half)
                arcTo(Rect(size.width - 2 * r + half, half, size.width - half, 2 * r - half), 270f, 90f, false)
                lineTo(size.width - half, size.height)
            }
            drawPath(path, color = color, style = stroke)
        }
        GroupPosition.LAST -> {
            val r = cornerRadius.toPx().coerceIn(half, minOf(size.width / 2f, size.height))
            val path = Path().apply {
                moveTo(half, 0f)
                lineTo(half, size.height - r)
                arcTo(
                    Rect(half, size.height - 2 * r + half, 2 * r - half, size.height - half),
                    180f,
                    -90f,
                    false,
                )
                lineTo(size.width - r, size.height - half)
                arcTo(
                    Rect(
                        size.width - 2 * r + half,
                        size.height - 2 * r + half,
                        size.width - half,
                        size.height - half,
                    ),
                    90f,
                    -90f,
                    false,
                )
                lineTo(size.width - half, 0f)
            }
            drawPath(path, color = color, style = stroke)
        }
    }
}

/** Visually compact circular icon button (default 36 dp) backed by a full 48 x 48 dp layout touch slot. */
@Composable
fun TonalCircleIconButton(
    onClick: () -> Unit,
    contentDescription: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    borderColor: Color? = null,
    visualSize: Dp = 36.dp,
    iconSize: Dp = 18.dp,
) {
    val resolvedContainer = if (enabled) containerColor else containerColor.copy(alpha = 0.45f)
    val resolvedContent = if (enabled) contentColor else contentColor.copy(alpha = 0.38f)
    val resolvedBorder = borderColor?.let {
        BorderStroke(1.dp, if (enabled) it else it.copy(alpha = 0.38f))
    }
    Box(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(CircleShape)
            .semantics { this.contentDescription = contentDescription }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.size(visualSize),
            shape = CircleShape,
            color = resolvedContainer,
            contentColor = resolvedContent,
            border = resolvedBorder,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(iconSize))
            }
        }
    }
}

/** Compact pill button (default 34 dp inner visual height, >= 48 x 48 dp layout touch slot). */
@Composable
fun CompactPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentDescription: String? = null,
    containerColor: Color = MaterialTheme.colorScheme.primary,
    contentColor: Color = MaterialTheme.colorScheme.onPrimary,
    borderColor: Color? = null,
    minVisualHeight: Dp = 34.dp,
    textStyle: TextStyle = MaterialTheme.typography.labelLarge,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
) {
    val resolvedContainer = if (enabled) containerColor else containerColor.copy(alpha = 0.38f)
    val resolvedContent = if (enabled) contentColor else contentColor.copy(alpha = 0.5f)
    val resolvedBorder = borderColor?.let {
        BorderStroke(1.dp, if (enabled) it else it.copy(alpha = 0.38f))
    }
    Box(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(CircleShape)
            .semantics(mergeDescendants = true) {
                contentDescription?.let { this.contentDescription = it }
            }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.heightIn(min = minVisualHeight),
            shape = CircleShape,
            color = resolvedContainer,
            contentColor = resolvedContent,
            border = resolvedBorder,
        ) {
            Box(
                modifier = Modifier.padding(contentPadding),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = text,
                    style = textStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Two- or multi-segment pill selector with >= 48 dp touch height per segment. */
@Composable
fun SegmentedPillRow(
    options: List<Pair<String, String>>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    tagPrefix: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 4.dp).selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEachIndexed { index, (key, label) ->
                val selected = index == selectedIndex
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(CircleShape)
                        .selectable(
                            selected = selected,
                            role = Role.Tab,
                            onClick = { onSelect(index) },
                        )
                        .testTag("${tagPrefix}_$key")
                        .padding(vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 36.dp),
                        shape = CircleShape,
                        color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                        contentColor = if (selected) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Compact non-interactive badge for protocol trust, users, licenses, and endpoint modes. */
@Composable
fun StatusPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    borderColor: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    isMono: Boolean = false,
    contentDescription: String? = null,
) {
    val descriptionModifier = if (contentDescription != null) {
        Modifier.semantics(mergeDescendants = true) { this.contentDescription = contentDescription }
    } else {
        Modifier
    }
    Surface(
        modifier = modifier.then(descriptionModifier),
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(13.dp))
            }
            Text(
                text = text,
                style = if (isMono) {
                    MaterialTheme.typography.labelSmall
                } else {
                    MaterialTheme.typography.labelSmall.copy(
                        fontFamily = UiFontFamily,
                        fontWeight = FontWeight.Medium,
                    )
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Filled pill primary action button (`>= 48 dp` height). */
@Composable
fun PrimaryPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    containerColor: Color = MaterialTheme.colorScheme.primary,
    contentColor: Color = MaterialTheme.colorScheme.onPrimary,
) {
    Button(
        onClick = onClick,
        modifier = modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text)
    }
}

/** Bordered tonal pill secondary action button (`>= 48 dp` height). */
@Composable
fun TonalPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    borderColor: Color = MaterialTheme.colorScheme.outline,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
        border = BorderStroke(1.dp, if (enabled) borderColor else borderColor.copy(alpha = 0.38f)),
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text)
    }
}
