package com.localshare.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * Small iOS-style building blocks: inset grouped sections, buttons, a segmented control and the
 * "pairing pass" that holds the QR code. Everything uses foundation + Material 3 only.
 */

val GroupRadius = 12.dp
val GroupPadding = 16.dp

/** Shape for a cell inside an inset grouped section: only the first/last cell gets rounded corners. */
fun groupShape(isFirst: Boolean, isLast: Boolean): Shape = RoundedCornerShape(
    topStart = if (isFirst) GroupRadius else 0.dp,
    topEnd = if (isFirst) GroupRadius else 0.dp,
    bottomStart = if (isLast) GroupRadius else 0.dp,
    bottomEnd = if (isLast) GroupRadius else 0.dp,
)

/** Uppercase footnote header above a group, with an optional trailing action (Clear, etc.). */
@Composable
fun GroupHeader(title: String, action: @Composable () -> Unit = {}) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = GroupPadding, end = 4.dp, top = 26.dp, bottom = 4.dp)
            .heightIn(min = 32.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(
            title.uppercase(),
            modifier = Modifier
                .weight(1f)
                .padding(bottom = 4.dp)
                .semantics { heading() },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        action()
    }
}

/** Footnote under a group explaining what it does. */
@Composable
fun GroupFooter(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(
        text,
        modifier = Modifier.padding(start = GroupPadding, end = GroupPadding, top = 8.dp),
        style = MaterialTheme.typography.bodySmall,
        color = color,
    )
}

/** One rounded cell (or a whole group when [shape] is fully rounded). */
@Composable
fun GroupCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(GroupRadius),
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(content = content)
    }
}

/** Hairline between cells, inset from the leading edge like iOS lists. */
@Composable
fun GroupDivider(startInset: Dp = GroupPadding) {
    HorizontalDivider(
        modifier = Modifier.padding(start = startInset),
        thickness = 0.5.dp,
        color = LocalAirColors.current.separator,
    )
}

/** Filled accent button: the one main action in a section. */
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val air = LocalAirColors.current
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 50.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = air.accentFill, contentColor = air.onAccentFill),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) { Text(text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center) }
}

/** Tinted button (iOS "tinted" style): secondary actions next to a primary one. */
@Composable
fun TintedButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 50.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.primary,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) { Text(text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center) }
}

/** Full-width text row inside a group, e.g. "Stop sharing" in red. */
@Composable
fun RowButton(
    text: String,
    onClick: () -> Unit,
    color: Color = MaterialTheme.colorScheme.primary,
    alignment: Alignment.Horizontal = Alignment.CenterHorizontally,
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
        shape = RoundedCornerShape(0.dp),
        contentPadding = PaddingValues(horizontal = GroupPadding),
    ) {
        Text(
            text,
            modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodyLarge,
            color = color,
            textAlign = if (alignment == Alignment.Start) TextAlign.Start else TextAlign.Center,
        )
    }
}

/** iOS-style segmented control: a gray track with a raised thumb on the selected segment. */
@Composable
fun SegmentedControl(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val air = LocalAirColors.current
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(air.grayFill)
            .selectableGroup(),
    ) {
        options.forEachIndexed { index, label ->
            val isSelected = index == selected
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .selectable(selected = isSelected, role = Role.Tab, onClick = { onSelect(index) })
                    .padding(3.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (isSelected) {
                    Surface(
                        modifier = Modifier.matchParentSize(),
                        shape = RoundedCornerShape(8.dp),
                        color = air.segmentThumb,
                        shadowElevation = 1.dp,
                    ) {}
                }
                Text(
                    label,
                    modifier = Modifier.padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Small capsule with a status dot. The text always states the status; the dot is only a cue. */
@Composable
fun StatusPill(text: String, dotColor: Color) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(dotColor))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
    }
}

// The pass is always white (QR codes scan best dark-on-light), so its text colors are fixed.
val PassInk = Color(0xFF000000)
val PassSecondary = Color(0xFF6C6C70) // 5.23:1 on white
val PassTint = Color(0xFF0066CC) // 5.57:1 on white
private val PassPerforation = Color(0xFFC6C6C8)

/**
 * Signature element: the QR code on a white card with a dashed perforation and notches,
 * like a boarding pass handed to the other device. [details] goes below the perforation.
 */
@Composable
fun PairingPass(
    top: @Composable ColumnScope.() -> Unit,
    details: @Composable ColumnScope.() -> Unit,
) {
    val notch = MaterialTheme.colorScheme.background
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        shadowElevation = 2.dp,
    ) {
        Column {
            Column(
                Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                content = top,
            )
            Row(Modifier.fillMaxWidth().height(22.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(22.dp).offset(x = (-11).dp).clip(CircleShape).background(notch))
                Canvas(Modifier.weight(1f).height(1.dp)) {
                    drawLine(
                        color = PassPerforation,
                        start = Offset(0f, size.height / 2),
                        end = Offset(size.width, size.height / 2),
                        strokeWidth = size.height,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f),
                    )
                }
                Box(Modifier.size(22.dp).offset(x = 11.dp).clip(CircleShape).background(notch))
            }
            Column(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                content = details,
            )
        }
    }
}

/** Round glyph used as a leading mark (warning "!", avatar initial). Meaning is also in adjacent text. */
@Composable
fun RoundMark(text: String, background: Color, foreground: Color, size: Dp = 28.dp) {
    Box(
        Modifier.size(size).clip(CircleShape).background(background),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = foreground, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
    }
}
