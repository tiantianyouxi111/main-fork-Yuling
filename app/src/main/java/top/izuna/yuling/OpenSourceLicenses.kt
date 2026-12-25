// Settings -> About -> 开源许可：AGPL-3.0 全文、修改声明、第三方台账随包分发（AGPL-3.0 §4/§5）。
package top.izuna.yuling

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.izuna.yuling.spatial.sceneInk

/** 许可文档种类，枚举顺序即列表顺序。 */
internal enum class LicenseDoc(val title: String, val asset: String) {
    Notice("修改声明", "licenses/NOTICE.txt"),
    License("GNU AGPL-3.0 全文", "licenses/LICENSE.txt"),
    ThirdParty("第三方组件与素材", "licenses/THIRD_PARTY_NOTICES.txt"),
}

/**
 * 许可正文阅读区。设置页本身在可滚动容器里，所以这里不叠全屏遮罩，
 * 而是就地换成一块有上限高度的滚动文本，避免和外层滚动抢高度约束。
 * 文本最大 34 KB，读一次缓存到 remember(doc)。
 */
@Composable
internal fun LicenseDocumentView(doc: LicenseDoc, dark: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    val ink = sceneInk(dark)
    val accent = MaterialTheme.colorScheme.primary
    var body by remember(doc) { mutableStateOf<String?>(null) }
    var failed by remember(doc) { mutableStateOf(false) }
    LaunchedEffect(doc) {
        val text = withContext(Dispatchers.IO) {
            runCatching { context.assets.open(doc.asset).bufferedReader().use { it.readText() } }.getOrNull()
        }
        if (text != null) body = text else failed = true
    }
    Column(Modifier.fillMaxWidth().semantics { contentDescription = doc.title },
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            WindowText(doc.title, ink, 16, FontWeight.SemiBold, lineHeight = 24,
                modifier = Modifier.weight(1f))
            Box(Modifier.height(32.dp).background(accent.copy(alpha = .12f), RoundedCornerShape(16.dp))
                .clickable(onClick = onClose).padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center) {
                WindowText("返回", accent, 12, FontWeight.Medium, lineHeight = 16)
            }
        }
        Column(Modifier.fillMaxWidth().heightIn(min = 220.dp, max = 380.dp)
            .background(ink.copy(alpha = .04f), RoundedCornerShape(16.dp))
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 10.dp)) {
            WindowText(
                body ?: if (failed) {
                    "许可文本读取失败，请重装应用；完整文本见安装包内 assets/licenses/。"
                } else {
                    "正在读取…"
                },
                ink.copy(alpha = if (body == null) .5f else .84f), 12, lineHeight = 18,
            )
        }
        WindowText(
            "以上文本随安装包一并分发；同一版本的完整源码见 github.com/Jokehjh/Yuling。",
            ink.copy(alpha = .5f), 11, lineHeight = 16,
        )
    }
}
