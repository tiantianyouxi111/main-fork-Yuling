// Standalone 「歌词设置」 sheet opened from the home music bar's lyrics settings button.
package top.izuna.yuling

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.izuna.yuling.spatial.SceneGlyph
import top.izuna.yuling.spatial.drawSceneGlyph
import top.izuna.yuling.spatial.sceneInk

@Composable
internal fun LyricsSettingsSheet(
    frost: FrostBackdrop?,
    dark: Boolean,
    onDismiss: () -> Unit,
) {
    val ink = sceneInk(dark)
    val settings = FoliaApp.from(LocalContext.current).monetPreferences
    BackHandler(onBack = onDismiss)
    val surfaceBg = if (frost != null) {
        Modifier.frostedBackdrop(frost, dark)
    } else {
        Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)
    }
    val borderStroke = if (dark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.08f)
    Box(
        Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = 0.34f))
            .pointerInput(Unit) { detectTapGestures { onDismiss() } }
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Column(
            Modifier.widthIn(max = 340.dp)
                .fillMaxWidth()
                .fillMaxHeight()
                .clip(RoundedCornerShape(28.dp))
                .then(surfaceBg)
                .border(1.dp, borderStroke, RoundedCornerShape(28.dp))
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WindowText(
                    "歌词设置",
                    ink,
                    22,
                    FontWeight.SemiBold,
                    lineHeight = 28,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(
                    Modifier.size(36.dp)
                        .clip(CircleShape)
                        .background(ink.copy(alpha = 0.07f))
                        .semantics { contentDescription = "关闭歌词设置" }
                        .springPress().clickable(role = Role.Button, onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.size(16.dp)) {
                        scale(size.width / 24f, size.height / 24f, Offset.Zero) {
                            drawSceneGlyph(SceneGlyph.Close, ink.copy(alpha = 0.78f))
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LyricsSettingsContent(settings = settings, onClose = onDismiss)
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}