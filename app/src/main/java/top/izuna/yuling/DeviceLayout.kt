package top.izuna.yuling

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import top.izuna.yuling.spatial.sceneInk

/** 启动时由用户选择并持久化的设备布局，决定液态玻璃配方和面板布局密度。 */
internal enum class DeviceLayout { PHONE, TABLET }

internal val LocalDeviceLayout = staticCompositionLocalOf { DeviceLayout.TABLET }

internal fun deviceLayoutFor(profile: String): DeviceLayout =
    if (profile == "phone") DeviceLayout.PHONE else DeviceLayout.TABLET

/**
 * 首次进入（或升级后尚未选择）时弹出的设备选择。选定后写入 display 偏好，之后可在
 * 设置 → 主页 → 设备布局 随时切换。
 */
@Composable
internal fun DeviceProfileDialog(dark: Boolean, onSelect: (String) -> Unit) {
    val ink = sceneInk(dark)
    val card = MaterialTheme.colorScheme.surfaceContainerHigh
    val accent = MaterialTheme.colorScheme.primary
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
    ) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = .42f)).padding(22.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.widthIn(max = 460.dp).fillMaxWidth()
                    .background(card, RoundedCornerShape(28.dp))
                    .border(1.dp, ink.copy(alpha = .08f), RoundedCornerShape(28.dp))
                    .padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "选择设备布局",
                    color = ink,
                    fontSize = 22.sp,
                    lineHeight = 28.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    "界面密度、液态玻璃和面板布局会按你的选择适配",
                    color = ink.copy(alpha = .62f),
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp),
                )
                Spacer(Modifier.height(18.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DeviceProfileOption(
                        modifier = Modifier.weight(1f),
                        phone = true,
                        dark = dark,
                        ink = ink,
                        accent = accent,
                        onClick = { onSelect("phone") },
                    )
                    DeviceProfileOption(
                        modifier = Modifier.weight(1f),
                        phone = false,
                        dark = dark,
                        ink = ink,
                        accent = accent,
                        onClick = { onSelect("tablet") },
                    )
                }
                Text(
                    "之后可在「设置 → 主页 → 设备布局」修改",
                    color = ink.copy(alpha = .52f),
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 14.dp),
                )
            }
        }
    }
}

@Composable
private fun DeviceProfileOption(
    modifier: Modifier,
    phone: Boolean,
    dark: Boolean,
    ink: Color,
    accent: Color,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier
            .clip(RoundedCornerShape(20.dp))
            .background(ink.copy(alpha = .055f))
            .border(1.dp, ink.copy(alpha = .07f), RoundedCornerShape(20.dp))
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        DevicePreview(phone, ink, accent, Modifier.size(width = 112.dp, height = 84.dp))
        Spacer(Modifier.height(10.dp))
        Text(
            if (phone) "手机" else "平板",
            color = ink,
            fontSize = 17.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            if (phone) "紧凑布局\n更清晰的玻璃" else "宽屏布局\n更通透的玻璃",
            color = ink.copy(alpha = .6f),
            fontSize = 12.sp,
            lineHeight = 17.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun DevicePreview(phone: Boolean, ink: Color, accent: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val outline = ink.copy(alpha = .55f)
        val fill = ink.copy(alpha = .07f)
        val glow = accent.copy(alpha = .20f)
        val stroke = 1.6.dp.toPx()
        if (phone) {
            val pw = w * .38f
            val ph = h * .94f
            val left = (w - pw) * .5f
            val top = (h - ph) * .5f
            drawRoundRect(fill, Offset(left, top), Size(pw, ph), CornerRadius(pw * .16f, pw * .16f))
            drawRoundRect(outline, Offset(left, top), Size(pw, ph), CornerRadius(pw * .16f, pw * .16f), style = Stroke(stroke))
            // notch + compact card preview
            drawRoundRect(outline.copy(alpha = .35f), Offset(left + pw * .32f, top + ph * .045f), Size(pw * .36f, ph * .025f), CornerRadius(ph * .02f, ph * .02f))
            drawRoundRect(glow, Offset(left + pw * .18f, top + ph * .16f), Size(pw * .64f, ph * .19f), CornerRadius(pw * .08f, pw * .08f))
            drawRoundRect(ink.copy(alpha = .22f), Offset(left + pw * .18f, top + ph * .40f), Size(pw * .44f, ph * .035f), CornerRadius(2f, 2f))
            drawRoundRect(ink.copy(alpha = .14f), Offset(left + pw * .18f, top + ph * .47f), Size(pw * .64f, ph * .03f), CornerRadius(2f, 2f))
            drawRoundRect(ink.copy(alpha = .10f), Offset(left + pw * .18f, top + ph * .54f), Size(pw * .54f, ph * .03f), CornerRadius(2f, 2f))
            drawRoundRect(glow, Offset(left + pw * .14f, top + ph * .74f), Size(pw * .72f, ph * .12f), CornerRadius(pw * .06f, pw * .06f))
        } else {
            val tw = w * .92f
            val th = h * .76f
            val left = (w - tw) * .5f
            val top = (h - th) * .5f
            drawRoundRect(fill, Offset(left, top), Size(tw, th), CornerRadius(th * .13f, th * .13f))
            drawRoundRect(outline, Offset(left, top), Size(tw, th), CornerRadius(th * .13f, th * .13f), style = Stroke(stroke))
            // sidebar + wide pane preview
            drawRoundRect(ink.copy(alpha = .12f), Offset(left + tw * .08f, top + th * .16f), Size(tw * .16f, th * .68f), CornerRadius(th * .06f, th * .06f))
            drawRoundRect(glow, Offset(left + tw * .30f, top + th * .16f), Size(tw * .60f, th * .42f), CornerRadius(th * .08f, th * .08f))
            drawRoundRect(ink.copy(alpha = .16f), Offset(left + tw * .30f, top + th * .66f), Size(tw * .34f, th * .06f), CornerRadius(3f, 3f))
            drawRoundRect(ink.copy(alpha = .10f), Offset(left + tw * .68f, top + th * .66f), Size(tw * .22f, th * .06f), CornerRadius(3f, 3f))
        }
    }
}
