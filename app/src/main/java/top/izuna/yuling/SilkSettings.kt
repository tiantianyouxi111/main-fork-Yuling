package top.izuna.yuling

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.izuna.yuling.spatial.sceneInk

/** 光丝形态：六个形态分两行、一行三个，别挤成一条。 */
@Composable
internal fun SilkShapeRow(value: Int, dark: Boolean, onSelect: (Int) -> Unit) {
    val ink = sceneInk(dark)
    Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        WindowText("光丝形态", ink.copy(alpha = .55f), 12, FontWeight.Medium, lineHeight = 18)
        for (rowStart in SILK_SHAPE_NAMES.indices step 3) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (i in rowStart until minOf(rowStart + 3, SILK_SHAPE_NAMES.size)) {
                    SilkShapeChip(
                        label = SILK_SHAPE_NAMES[i],
                        selected = i == value,
                        ink = ink,
                        modifier = Modifier.weight(1f),
                    ) { onSelect(i) }
                }
                // 最后一行不满时用等宽占位撑住，避免 chip 被拉宽。
                repeat(3 - (minOf(rowStart + 3, SILK_SHAPE_NAMES.size) - rowStart)) {
                    Box(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun SilkShapeChip(label: String, selected: Boolean, ink: Color, modifier: Modifier, onClick: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    val press = remember { MutableInteractionSource() }
    Box(
        modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) accent.copy(alpha = .16f) else ink.copy(alpha = .05f))
            .then(if (selected) Modifier.border(1.dp, accent.copy(alpha = .55f), RoundedCornerShape(50)) else Modifier)
            .semantics {
                contentDescription = "光丝形态，$label"
                this.selected = selected
            }
            .springPress(pressedScale = .96f)
            .clickable(interactionSource = press, indication = null, onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        WindowText(
            label,
            if (selected) accent else ink.copy(alpha = .68f),
            13,
            if (selected) FontWeight.SemiBold else FontWeight.Normal,
            lineHeight = 18,
        )
    }
}

/** 浮光配色：玫瑰 / 鸢尾 / 冰川 / 琥珀，选中的那颗套一圈主色描边。 */
@Composable
internal fun SilkPaletteRow(value: Int, dark: Boolean, onSelect: (Int) -> Unit) {
    val ink = sceneInk(dark)
    val accent = MaterialTheme.colorScheme.primary
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        WindowText("浮光配色", ink.copy(alpha = .55f), 12, FontWeight.Medium, lineHeight = 18)
        Row(
            Modifier.fillMaxWidth().padding(start = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            for (i in SILK_PALETTE_NAMES.indices) {
                val on = i == value
                val press = remember { MutableInteractionSource() }
                Box(
                    Modifier.size(34.dp)
                        .clip(CircleShape)
                        .background(if (on) accent.copy(alpha = .14f) else Color.Transparent)
                        .then(if (on) Modifier.border(1.5.dp, accent, CircleShape) else Modifier)
                        .semantics {
                            contentDescription = "浮光配色，${SILK_PALETTE_NAMES[i]}"
                            selected = on
                        }
                        .springPress(pressedScale = .92f)
                        .clickable(interactionSource = press, indication = null) { onSelect(i) },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.size(22.dp)
                            .clip(CircleShape)
                            .background(Color(SILK_ACCENTS[i])),
                    )
                }
            }
        }
    }
}
