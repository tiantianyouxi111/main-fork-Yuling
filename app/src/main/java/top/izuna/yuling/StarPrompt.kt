package top.izuna.yuling

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import top.izuna.yuling.spatial.sceneInk

/** 首次启动 Star 引导的一次性标记：关闭、返回键或前往仓库后即视为已展示。 */
internal object StarPromptStore {
    private const val PREFS = "folia_star_prompt"
    private const val KEY_SHOWN = "shown"

    fun shouldShow(context: Context): Boolean =
        !context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_SHOWN, false)

    fun markShown(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SHOWN, true).apply()
    }
}

/**
 * 首次进入 App 时展示一次的点 Star 引导。
 * 等设备布局弹窗处理完（enabled 变为 true）后再出现，避免两个 Dialog 同时叠在屏幕上。
 */
@Composable
internal fun StarPromptHost(dark: Boolean, enabled: Boolean) {
    val context = LocalContext.current
    var visible by rememberSaveable { mutableStateOf(false) }
    var handled by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(enabled) {
        if (!handled && enabled && StarPromptStore.shouldShow(context)) {
            visible = true
            handled = true
        }
    }

    if (visible) {
        val dismiss = {
            visible = false
            StarPromptStore.markShown(context)
        }
        StarPromptDialog(
            dark = dark,
            onDismiss = dismiss,
            onOpenRepository = {
                dismiss()
                ProjectLinks.openRepository(context)
            },
        )
    }
}

@Composable
internal fun StarPromptDialog(
    dark: Boolean,
    onDismiss: () -> Unit,
    onOpenRepository: () -> Unit,
) {
    val ink = sceneInk(dark)
    val card = MaterialTheme.colorScheme.surfaceContainerHigh
    val accent = MaterialTheme.colorScheme.primary
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = .42f)).padding(22.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.widthIn(max = 420.dp).fillMaxWidth()
                    .background(card, RoundedCornerShape(28.dp))
                    .border(1.dp, ink.copy(alpha = .08f), RoundedCornerShape(28.dp))
                    .padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.size(58.dp).background(accent.copy(alpha = .12f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("★", color = accent, fontSize = 30.sp, lineHeight = 34.sp)
                }
                Text(
                    "喜欢 folia-xinxin 吗？",
                    color = ink,
                    fontSize = 20.sp,
                    lineHeight = 26.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 14.dp),
                )
                Text(
                    "您觉得app不错的话，可以点击下方，去我的仓库点个star，谢谢喵！",
                    color = ink.copy(alpha = .66f),
                    fontSize = 14.sp,
                    lineHeight = 22.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Spacer(Modifier.height(18.dp))
                val primaryInteraction = remember { MutableInteractionSource() }
                Box(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(accent)
                        .springPress()
                        .clickable(
                            interactionSource = primaryInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = onOpenRepository,
                        )
                        .semantics { contentDescription = "去 GitHub 仓库点 Star" }
                        .padding(vertical = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "★ 去仓库点 Star",
                        color = Color.White,
                        fontSize = 16.sp,
                        lineHeight = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.height(6.dp))
                val closeInteraction = remember { MutableInteractionSource() }
                Box(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .springPress()
                        .clickable(
                            interactionSource = closeInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = onDismiss,
                        )
                        .semantics { contentDescription = "关闭" }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "关闭",
                        color = ink.copy(alpha = .62f),
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}