// LX custom source sheet: import a source script by link, enable/disable/delete, and custom-only routing.
package top.izuna.yuling

import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.izuna.yuling.bridge.CustomSourceInfo
import top.izuna.yuling.bridge.CustomSourcesSnapshot
import top.izuna.yuling.bridge.FoliaBridge
import top.izuna.yuling.motion.GlassSwitch
import top.izuna.yuling.spatial.SceneGlyph
import top.izuna.yuling.spatial.SceneLoading
import top.izuna.yuling.spatial.drawSceneGlyph
import top.izuna.yuling.spatial.sceneInk

@Composable
internal fun CustomSourcesSheet(
    bridge: FoliaBridge,
    frost: FrostBackdrop?,
    dark: Boolean,
    onDismiss: () -> Unit,
) {
    val ink = sceneInk(dark)
    val accent = MaterialTheme.colorScheme.primary
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var snapshot by remember {
        mutableStateOf(
            CustomSourcesSnapshot(ready = false, importing = false, errorKey = "", customOnly = false, sources = emptyList())
        )
    }
    var url by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf<String?>(null) }
    var acting by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(bridge) {
        while (isActive) {
            snapshot = withContext(Dispatchers.IO) {
                runCatching { bridge.customSources() }.getOrDefault(snapshot)
            }
            delay(250)
        }
    }
    LaunchedEffect(confirmDelete) {
        val pending = confirmDelete ?: return@LaunchedEffect
        delay(3_000)
        if (confirmDelete == pending) confirmDelete = null
    }

    val apply: (() -> CustomSourcesSnapshot) -> Unit = { block ->
        scope.launch {
            acting = true
            notice = null
            val next = withContext(Dispatchers.IO) { runCatching(block).getOrNull() }
            if (next != null) snapshot = next
            acting = false
        }
    }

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
            .padding(horizontal = 16.dp, vertical = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 440.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .then(surfaceBg)
                .border(1.dp, borderStroke, RoundedCornerShape(28.dp))
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WindowText(
                    bridge.t("options.customSources"),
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
                        .semantics { contentDescription = "关闭自定义音源面板" }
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

            Column(
                Modifier.weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                WindowGroup(bridge.t("options.sourceImportUrl"), dark) {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(ink.copy(alpha = 0.06f))
                                .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            BasicTextField(
                                value = url,
                                onValueChange = { url = it; if (notice != null) notice = null },
                                enabled = !snapshot.importing,
                                singleLine = true,
                                cursorBrush = SolidColor(accent),
                                textStyle = TextStyle(
                                    color = ink,
                                    fontSize = 14.sp,
                                    lineHeight = 20.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                modifier = Modifier.weight(1f).semantics {
                                    contentDescription = bridge.t("options.sourcePasteUrl")
                                },
                                decorationBox = { inner ->
                                    Box {
                                        if (url.isEmpty()) {
                                            WindowText(
                                                bridge.t("options.sourceUrlPlaceholder"),
                                                ink.copy(alpha = 0.4f),
                                                14,
                                                lineHeight = 20,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        inner()
                                    }
                                },
                            )
                            if (url.isNotEmpty() && !snapshot.importing) {
                                Box(
                                    Modifier.size(22.dp)
                                        .clip(CircleShape)
                                        .background(ink.copy(alpha = 0.10f))
                                        .semantics { contentDescription = "清空链接" }
                                        .springPress().clickable(role = Role.Button) { url = ""; notice = null },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Canvas(Modifier.size(11.dp)) {
                                        scale(size.width / 24f, size.height / 24f, Offset.Zero) {
                                            drawSceneGlyph(SceneGlyph.Close, ink.copy(alpha = 0.7f))
                                        }
                                    }
                                }
                            }
                        }

                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SourcePill(
                                label = bridge.t("options.sourcePasteUrl"),
                                textColor = accent,
                                bgColor = accent.copy(alpha = 0.13f),
                                enabled = !snapshot.importing,
                                modifier = Modifier.weight(1f),
                            ) {
                                val text = readClipboardLink(context)
                                if (text.isNullOrEmpty()) {
                                    notice = bridge.t("options.sourceClipboardEmpty")
                                } else {
                                    url = text
                                    notice = null
                                }
                            }
                            val importing = snapshot.importing
                            val canImport = !importing && snapshot.ready && url.isNotBlank()
                            SourcePill(
                                label = if (importing) bridge.t("options.sourceWorking") else bridge.t("options.sourceImportButton"),
                                textColor = if (canImport || importing) Color.White else ink.copy(alpha = 0.45f),
                                bgColor = if (canImport || importing) accent else ink.copy(alpha = 0.08f),
                                enabled = canImport,
                                modifier = Modifier.weight(1f),
                            ) {
                                val link = url.trim()
                                notice = null
                                snapshot = snapshot.copy(importing = true, errorKey = "")
                                bridge.beginImportCustomSource(link)
                            }
                        }

                        WindowText(bridge.t("options.sourceUrlHint"), ink.copy(alpha = 0.56f), 12, lineHeight = 17)
                        WindowText(bridge.t("options.sourceImportHint"), ink.copy(alpha = 0.56f), 12, lineHeight = 17)

                        val failure = notice ?: snapshot.errorKey.takeIf { it.isNotBlank() }?.let { bridge.t(it) }
                        if (!failure.isNullOrBlank()) {
                            WindowText(failure, MaterialTheme.colorScheme.error, 12, lineHeight = 17)
                        }
                    }
                }

                WindowGroup(bridge.t("options.customSources"), dark) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        when {
                            !snapshot.ready -> Row(
                                Modifier.fillMaxWidth().padding(vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                SceneLoading(dark)
                                WindowText(bridge.t("options.sourceWorking"), ink.copy(alpha = 0.6f), 13, lineHeight = 19)
                            }
                            snapshot.sources.isEmpty() -> WindowText(
                                bridge.t("options.sourceEmpty"),
                                ink.copy(alpha = 0.56f),
                                13,
                                lineHeight = 19,
                                modifier = Modifier.padding(vertical = 12.dp),
                            )
                            else -> snapshot.sources.forEachIndexed { index, source ->
                                if (index > 0) {
                                    Box(
                                        Modifier.fillMaxWidth().height(1.dp)
                                            .background(ink.copy(alpha = 0.07f))
                                    )
                                }
                                SourceRow(
                                    bridge = bridge,
                                    source = source,
                                    ink = ink,
                                    accent = accent,
                                    enabled = !acting && !snapshot.importing,
                                    confirmingDelete = confirmDelete == source.id,
                                    onToggle = { checked ->
                                        apply { bridge.setCustomSourceEnabled(source.id, checked) }
                                    },
                                    onDelete = {
                                        if (confirmDelete != source.id) {
                                            confirmDelete = source.id
                                        } else {
                                            confirmDelete = null
                                            apply { bridge.removeCustomSource(source.id) }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }

                WindowGroup(null, dark) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 64.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(
                            Modifier.weight(1f).padding(vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            WindowText(bridge.t("options.sourceCustomOnly"), ink, 15, FontWeight.Medium, lineHeight = 22)
                            WindowText(
                                bridge.t("options.sourceCustomOnlyHint"),
                                ink.copy(alpha = 0.55f),
                                12,
                                lineHeight = 18,
                            )
                        }
                        GlassSwitch(
                            checked = snapshot.customOnly,
                            onCheckedChange = { checked ->
                                if (!acting) apply { bridge.setCustomSourceOnly(checked) }
                            },
                            enabled = !acting && snapshot.ready,
                            modifier = Modifier.semantics { contentDescription = bridge.t("options.sourceCustomOnly") },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceRow(
    bridge: FoliaBridge,
    source: CustomSourceInfo,
    ink: Color,
    accent: Color,
    enabled: Boolean,
    confirmingDelete: Boolean,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            WindowText(
                source.name.ifBlank { "未命名音源" },
                if (source.enabled) accent else ink,
                15,
                FontWeight.Medium,
                lineHeight = 22,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            val details = bridge.t("options.sourceDetails")
                .replace("{{version}}", source.version.ifBlank { "-" })
                .replace("{{author}}", source.author.ifBlank { "-" })
                .replace("{{platforms}}", source.platforms.joinToString(" / ").ifBlank { "-" })
            WindowText(details, ink.copy(alpha = 0.58f), 12, lineHeight = 17)
            if (source.description.isNotBlank()) {
                WindowText(
                    source.description,
                    ink.copy(alpha = 0.5f),
                    12,
                    lineHeight = 17,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                Modifier.padding(top = 3.dp)
                    .clip(CircleShape)
                    .semantics { contentDescription = "删除${source.name}" }
                    .springPress().clickable(enabled = enabled, role = Role.Button, onClick = onDelete)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                WindowText(
                    if (confirmingDelete) "再次点击确认删除" else bridge.t("options.sourceDelete"),
                    if (confirmingDelete) MaterialTheme.colorScheme.error else ink.copy(alpha = 0.62f),
                    12,
                    lineHeight = 17,
                )
            }
        }
        GlassSwitch(
            checked = source.enabled,
            onCheckedChange = onToggle,
            enabled = enabled,
            modifier = Modifier.semantics {
                contentDescription = "${if (source.enabled) bridge.t("options.sourceDisable") else bridge.t("options.sourceEnable")} ${source.name}"
            },
        )
    }
}

@Composable
private fun SourcePill(
    label: String,
    textColor: Color,
    bgColor: Color,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier.heightIn(min = 40.dp)
            .clip(CircleShape)
            .background(bgColor)
            .springPress().clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        WindowText(
            label,
            textColor,
            14,
            FontWeight.SemiBold,
            lineHeight = 20,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// Reads the first text item of the clipboard; blank or non-text clips return null.
private fun readClipboardLink(context: Context): String? {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    val clip = clipboard.primaryClip ?: return null
    if (clip.itemCount <= 0) return null
    val text = runCatching { clip.getItemAt(0).coerceToText(context)?.toString() }.getOrNull()
    return text?.trim()?.takeIf { it.isNotEmpty() }
}