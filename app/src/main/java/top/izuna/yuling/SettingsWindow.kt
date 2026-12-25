package top.izuna.yuling

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import top.izuna.yuling.motion.GlowSlider
import top.izuna.yuling.motion.GlassSwitch
import top.izuna.yuling.motion.MagnetSnapSlider
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import top.izuna.yuling.bridge.FoliaBridge
import top.izuna.yuling.bridge.SessionPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import top.izuna.yuling.spatial.sceneInk
import java.util.Locale
import kotlin.math.roundToInt

/** Settings typography and spacing are independent of the spatial scene's small atlas labels. */
@Composable
internal fun SettingsContents(bridge: FoliaBridge, dark: Boolean, interactive: Boolean, frost: FrostBackdrop? = null, onDismiss: () -> Unit = {}) {
    SettingsBody(bridge,dark,interactive,frost,onDismiss)
}

@Composable
private fun SettingsBody(bridge: FoliaBridge,dark: Boolean,interactive: Boolean, frost: FrostBackdrop?, onDismiss: () -> Unit) {
    val activity = LocalContext.current as? android.app.Activity
    val app=FoliaApp.from(LocalContext.current)
    val settingsScope=rememberCoroutineScope()
    val engine=app.audioEffects
    val settings=engine.settings
    val prefs=settings.value
    var section by remember {mutableStateOf("sound")}
    val sections=remember {listOf("sound" to "声音","playback" to "播放","home" to "主页","appearance" to "外观","stats" to "统计","advanced" to "高级","about" to "关于")}
    var menu by remember {mutableStateOf<String?>(null)}
    LaunchedEffect(interactive) {if(!interactive) menu=null}
    BackHandler(menu!=null){menu=null}
    var quality by remember {mutableStateOf(bridge.audioQuality())}
    val qualities=remember {listOf("standard" to "标准","high" to "高品质","ultra" to "超高品质","lossless" to "无损","hires" to "Hi-Res")}
    var cacheOnlineAudio by remember {mutableStateOf(runCatching { bridge.cacheOnlineAudio() }.getOrDefault(true))}
    var smartTransition by remember {mutableStateOf(runCatching { bridge.smartTransition() }.getOrDefault(true))}
    var cachedSummary by remember { mutableStateOf(top.izuna.yuling.bridge.CachedMusicSnapshot(emptyList(), 0L)) }
    LaunchedEffect(interactive, section) {
        if (!interactive || section != "playback") return@LaunchedEffect
        while (isActive) {
            cachedSummary = withContext(Dispatchers.IO) {
                runCatching { bridge.cachedMusic() }.getOrDefault(cachedSummary)
            }
            kotlinx.coroutines.delay(1500)
        }
    }
    var downloadQuality by remember {mutableStateOf(DownloadPreferences.defaultQuality(app))}
    val downloadQualities=remember {DownloadPreferences.settingsQualityOptions}
    var language by remember {mutableStateOf(bridge.languagePreference())}
    val languages=remember {listOf("system" to "跟随系统","zh-CN" to "简体中文","zh-TW" to "繁體中文","en" to "English","in" to "Bahasa Indonesia","vi" to "Tiếng Việt")}
    val ink=sceneInk(dark)
    val accent=MaterialTheme.colorScheme.primary
    val phone=LocalDeviceLayout.current==DeviceLayout.PHONE
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(if(phone) 8.dp else 12.dp)) {
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(if(phone) 8.dp else 12.dp),verticalAlignment=Alignment.Top) {
        LiquidGlassSectionRail(
            sections = sections,
            selectedId = section,
            dark = dark,
            frost = frost,
            phone = phone,
            onSelect = { id -> if (section != id) { section = id; menu = null } },
        )
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            when(section) {
                "sound" -> WindowGroup(null,dark) {
                    SettingsToggle("低频增压","仅作用于内置扬声器",prefs.enabled,dark) {
                        settings.update(settings.value.copy(enabled=it))
                    }
                    SettingsToggle("智能强度","随系统音量自动调整",prefs.smart,dark) {
                        settings.update(settings.value.copy(smart=it))
                    }
                    // 第 32 期「亮度滑杆」：位置对应 0–30 的强度，右侧直接读强度数值，点太阳回零。
                    Column(Modifier.fillMaxWidth().padding(top=12.dp,bottom=2.dp)) {
                        WindowText("增强强度",sceneInk(dark).copy(alpha=if(prefs.smart) .42f else 1f),14,
                            FontWeight.Medium,lineHeight=22,modifier=Modifier.padding(start=3.dp))
                        GlowSlider(
                            value=prefs.strength/30f,
                            maxValue=30f,
                            defaultValue=20f,
                            enabled=!prefs.smart,
                            readout=if(prefs.smart) "自动" else null,
                            contentDescription="增强强度",
                            modifier=Modifier.padding(top=6.dp),
                            onValueChange={p->settings.update(settings.value.copy(strength=((p*30f)*10f).roundToInt()/10f))},
                        )
                    }
                }
                "playback" -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    WindowGroup(null,dark) {
                        QualitySnapSlider(quality,qualities,dark) {id->
                            if(id!=quality) {bridge.setAudioQuality(id);quality=id}
                        }
                        SettingsDropdown("默认下载音质",downloadQuality,downloadQualities,dark,menu=="dl_quality"&&interactive,
                            onOpen={menu="dl_quality"},onDismiss={menu=null}) {id->
                            if(id!=downloadQuality) {DownloadPreferences.setDefaultQuality(app,id);downloadQuality=id}
                            menu=null
                        }
                    }
                    WindowGroup("播放体验", dark) {
                        SettingsToggle(
                            title = "联网缓存歌曲",
                            detail = "播放过的在线歌曲自动缓存到本机，没有网络时也能听；关闭后不再保存新歌",
                            checked = cacheOnlineAudio,
                            dark = dark,
                        ) { checked ->
                            cacheOnlineAudio = checked
                            settingsScope.launch {
                                val ok = withContext(Dispatchers.IO) {
                                    runCatching { bridge.setCacheOnlineAudio(checked) }.isSuccess
                                }
                                if (!ok) {
                                    cacheOnlineAudio = !checked
                                    android.widget.Toast.makeText(app, "保存联网缓存设置失败", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                        SettingsToggle(
                            title = "智能过渡",
                            detail = "自动跳过歌曲尾部多余的静音，持续无声 1.5 秒后切到下一首",
                            checked = smartTransition,
                            dark = dark,
                        ) { checked ->
                            smartTransition = checked
                            settingsScope.launch {
                                val ok = withContext(Dispatchers.IO) {
                                    runCatching { bridge.setSmartTransition(checked) }.isSuccess
                                }
                                if (!ok) {
                                    smartTransition = !checked
                                    android.widget.Toast.makeText(app, "保存智能过渡设置失败", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                        SettingsActionRow(
                            title = "已缓存歌曲",
                            detail = when {
                                cachedSummary.tracks.isEmpty() -> "暂无缓存，播放过的在线歌曲会自动出现在这里"
                                !cacheOnlineAudio -> "${cachedSummary.tracks.size} 首 · ${formatCacheSize(cachedSummary.totalBytes)} · 联网缓存已关闭"
                                else -> "${cachedSummary.tracks.size} 首 · ${formatCacheSize(cachedSummary.totalBytes)} · 没网也能听"
                            },
                            action = "查看",
                            dark = dark,
                            onClick = { app.cachedMusicSheetOpen = true },
                        )
                    }
                    DownloadManagerCard(bridge = bridge, dark = dark, active = interactive)
                }
                "home" -> WindowGroup(null,dark) {
                    SettingsDeviceProfileSlider(
                        value = app.displaySettings.deviceProfile,
                        dark = dark,
                        frost = frost,
                    ) { mode ->
                        if (mode != app.displaySettings.deviceProfile) {
                            app.displaySettings.updateDeviceProfile(mode)
                            app.appearanceVersion++
                        }
                    }
                    SettingsHomeLayoutSlider(
                        value = app.displaySettings.homeLayout,
                        dark = dark,
                        frost = frost,
                    ) { mode ->
                        if (mode != app.displaySettings.homeLayout) {
                            app.displaySettings.setHomeLayoutMode(mode)
                            app.appearanceVersion++
                        }
                        // 当前曲库来源停在「本地」但本地没有任何歌曲、同时已有登录过的音乐平台时，
                        // 点「网格」不应该只把空本地页铺成网格；自动切回音乐平台的歌单页，
                        // 这样账户来源与资料库界面保持一致（只有音乐平台没有登录时才保留本地空态）。
                        if (mode == "grid" && app.homeTab == "local") {
                            settingsScope.launch {
                                val switched = withContext(Dispatchers.IO) {
                                    runCatching {
                                        if (bridge.tracks().isNotEmpty()) return@runCatching false
                                        val accounts = bridge.signedInAccounts()
                                        if (accounts.isEmpty()) return@runCatching false
                                        val current = bridge.sessionSnapshot()
                                        val target = accounts.firstOrNull { it.provider == current.provider } ?: accounts.first()
                                        current.phase == SessionPhase.SIGNED_IN && current.provider == target.provider ||
                                            bridge.switchProvider(target.provider)
                                    }.getOrDefault(false)
                                }
                                if (switched) {
                                    app.selectHomeTab("playlists")
                                    app.appearanceVersion++
                                }
                            }
                        }
                    }
                    if (app.displaySettings.homeLayout == "grid") SettingsHomeTabToggles(app, dark)
                }
                "appearance" -> WindowGroup(null,dark) {
                    SettingsUiScaleSlider(
                        value = app.displaySettings.uiScalePercent,
                        dark = dark,
                        onCommit = { pct ->
                            if (pct != app.displaySettings.uiScalePercent) {
                                app.displaySettings.setUiScale(pct)
                                activity?.recreate()
                            }
                        },
                    )
                    SettingsToggle(
                        "液态玻璃",
                        "设置、账户和播放控制按钮使用平面液态玻璃：透明毛玻璃、镜面高光与单层边框；关闭后恢复原版高斯毛玻璃（手机模糊更强）",
                        app.displaySettings.liquidGlassEnabled,
                        dark,
                    ) { enabled ->
                        app.displaySettings.setLiquidGlass(enabled)
                        app.appearanceVersion++
                    }
                    SettingsToggle("HDR",null,app.displaySettings.hdrEnabled,dark,app.displaySettings::setHdr)
                    SettingsToggle("屏幕常亮","开着时只要folia-xinxin在前台，屏幕就不会自己熄灭",app.displaySettings.keepScreenOn,dark,app.displaySettings::setStayAwake)
                    SettingsToggle("播放条居中展开","展开时居中，收起为圆钮仍随握持贴边",app.displaySettings.centerMusicBarEnabled,dark,app.displaySettings::setCenterMusicBar)
                    SettingsToggle("点击空白处隐藏控制","歌词页轻点空白区域可手动隐藏或唤出控制栏",app.displaySettings.lyricsTapToHideEnabled,dark,app.displaySettings::setLyricsTapToHide)
                    SettingsToggle("歌词页自动隐藏控制","播放时无操作自动隐藏浮层（横屏莫奈保留封面卡）",app.displaySettings.lyricsAutoHideEnabled,dark,app.displaySettings::setLyricsAutoHide)
                    AnimatedVisibility(
                        visible = app.displaySettings.lyricsAutoHideEnabled,
                        enter = expandVertically(tween(130, easing = FastOutSlowInEasing)) + fadeIn(tween(110)),
                        exit = shrinkVertically(tween(110, easing = FastOutSlowInEasing)) + fadeOut(tween(80)),
                    ) {
                        SettingsDetentSlider(
                            title = "自动隐藏延时",
                            value = app.displaySettings.lyricsAutoHideSeconds.coerceIn(2, 15),
                            min = 2,
                            max = 15,
                            unit = "秒",
                            dark = dark,
                            onValueChange = app.displaySettings::setLyricsAutoHideDelay,
                        )
                    }
                    SettingsToggle(
                        "桌面悬浮歌词",
                        "切到后台或其他应用时悬浮显示歌词",
                        app.displaySettings.floatingLyricsEnabled,
                        dark,
                    ) { enabled ->
                        FloatingLyricsPermission.toggleFromUi(app, app.displaySettings, enabled)
                    }
                    AnimatedVisibility(
                        visible = app.displaySettings.floatingLyricsEnabled,
                        enter = expandVertically(tween(130, easing = FastOutSlowInEasing)) + fadeIn(tween(110)),
                        exit = shrinkVertically(tween(110, easing = FastOutSlowInEasing)) + fadeOut(tween(80)),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SettingsToggle(
                                "悬浮歌词双行显示",
                                "同时展示翻译或下一句预览",
                                app.displaySettings.floatingLyricsTwoLines,
                                dark,
                                app.displaySettings::setFloatingLyricsTwoLinesMode,
                            )
                            SettingsToggle(
                                "悬浮时保持屏幕常亮",
                                "车机或桌面听歌时防止自动熄屏",
                                app.displaySettings.floatingLyricsKeepScreenOn,
                                dark,
                                app.displaySettings::setFloatingLyricsKeepScreen,
                            )
                            SettingsDetentSlider(
                                title = "悬浮歌词字号",
                                value = app.displaySettings.floatingLyricsFontSp.coerceIn(12, 120),
                                displayValue = app.displaySettings.floatingLyricsFontSp,
                                min = 12,
                                max = 120,
                                unit = "sp",
                                dark = dark,
                                onValueChange = app.displaySettings::setFloatingLyricsFontSize,
                            )
                            Column(
                                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                WindowText("悬浮歌词配色", ink, 14, FontWeight.Medium)
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    FloatingLyricsColors.presets.forEachIndexed { idx, (argb, name) ->
                                        val chosen = app.displaySettings.floatingLyricsColorIndex == idx
                                        val dotInteraction = remember(idx) { MutableInteractionSource() }
                                        Box(
                                            Modifier
                                                .size(24.dp)
                                                .background(Color(argb), androidx.compose.foundation.shape.CircleShape)
                                                .border(
                                                    width = if (chosen) 2.dp else 1.dp,
                                                    color = if (chosen) accent else ink.copy(alpha = 0.28f),
                                                    shape = androidx.compose.foundation.shape.CircleShape,
                                                )
                                                .semantics { contentDescription = name; selected = chosen }
                                                .springPress().clickable(interactionSource = dotInteraction, indication = null, role = Role.RadioButton) {
                                                    app.displaySettings.setFloatingLyricsColor(idx)
                                                },
                                        )
                                    }
                                }
                            }
                            if (app.displaySettings.floatingLyricsLocked) {
                                val unlockInteraction = remember { MutableInteractionSource() }
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    WindowText("悬浮歌词当前已锁定", ink.copy(alpha = 0.6f), 12, FontWeight.Normal)
                                    WindowText(
                                        "立即解锁",
                                        accent,
                                        12,
                                        FontWeight.SemiBold,
                                        modifier = Modifier
                                            .springPress().clickable(interactionSource = unlockInteraction, indication = null, role = Role.Button) {
                                                app.displaySettings.setFloatingLyricsLock(false)
                                            }
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                    AppearanceChoices(app.displaySettings)
                    SettingsDropdown("界面语言",language,languages,dark,menu=="language"&&interactive,
                        onOpen={menu="language"},onDismiss={menu=null}) {id->
                        if(id!=language) {bridge.setLanguagePreference(id);language=id;engine.appearanceChanged()}
                        menu=null
                    }
                }
                "stats" -> StatsSettingsSection(dark = dark, interactive = interactive)
                "advanced" -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    WindowGroup("自定义音源", dark) {
                        SettingsActionRow(
                            title = "管理自定义音源",
                            detail = "导入音源脚本、启用或删除，以及是否仅使用自定义音源",
                            action = "打开",
                            dark = dark,
                        ) { app.sourceSheetOpen = true }
                        SettingsActionRow(
                            title = if (app.homeTab == "custom") "自定义音源主页" else "进入自定义音源主页",
                            detail = if (app.homeTab == "custom") "当前主页来源已是自定义音源" else "浏览已启用自定义音源提供的曲库",
                            action = if (app.homeTab == "custom") "当前" else "进入",
                            dark = dark,
                        ) {
                            app.selectHomeTab("custom")
                            onDismiss()
                        }
                    }
                    WindowGroup(null, dark) {
                        SettingsToggle("光丝浮光","播放条头像外缘那圈浮光，形态与配色可换",app.displaySettings.silkHaloEnabled,dark,app.displaySettings::setSilkHalo)
                        AnimatedVisibility(
                            visible = app.displaySettings.silkHaloEnabled,
                            enter = expandVertically(tween(130, easing = FastOutSlowInEasing)) + fadeIn(tween(110)),
                            exit = shrinkVertically(tween(110, easing = FastOutSlowInEasing)) + fadeOut(tween(80)),
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                SilkShapeRow(app.displaySettings.silkShape, dark, app.displaySettings::setSilkShapeIndex)
                                SilkPaletteRow(app.displaySettings.silkPalette, dark, app.displaySettings::setSilkPaletteIndex)
                            }
                        }
                    }
                }
                else -> AboutSettingsSection(
                    dark = dark,
                    interactive = interactive,
                )
            }
        }
    }
    }
}

@Composable
internal fun WindowGroup(title: String?,dark: Boolean,content: @Composable ColumnScope.()->Unit) {
    val ink=sceneInk(dark)
    val phone=LocalDeviceLayout.current==DeviceLayout.PHONE
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(if(phone) 7.dp else 9.dp)) {
        if(!title.isNullOrEmpty()) BasicText(title,Modifier.padding(start=3.dp),style=TextStyle(
            color=ink.copy(alpha=.58f),fontSize=12.sp,lineHeight=18.sp,fontWeight=FontWeight.SemiBold,letterSpacing=1.sp))
        Column(Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha=.045f),RoundedCornerShape(if(phone) 18.dp else 20.dp))
            .padding(horizontal=if(phone) 12.dp else 16.dp,vertical=if(phone) 6.dp else 8.dp),content=content)
    }
}

@Composable
private fun SettingsToggle(title: String,detail: String?,checked: Boolean,dark: Boolean,change: (Boolean)->Unit) {
    val ink=sceneInk(dark)
    val phone=LocalDeviceLayout.current==DeviceLayout.PHONE
    Row(Modifier.fillMaxWidth().heightIn(min=if(phone) 56.dp else 64.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f).padding(vertical=if(phone) 8.dp else 10.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
            WindowText(title,ink,if(phone) 14 else 15,FontWeight.Medium,lineHeight=if(phone) 20 else 22)
            if(detail!=null) WindowText(detail,ink.copy(alpha=.55f),12,lineHeight=18)
        }
        GlassSwitch(checked=checked,onCheckedChange=change,modifier=Modifier.semantics {contentDescription=title})
    }
}

@Composable
private fun SettingsActionRow(title: String, detail: String?, action: String, dark: Boolean, onClick: () -> Unit) {
    val ink=sceneInk(dark)
    val accent=MaterialTheme.colorScheme.primary
    val phone=LocalDeviceLayout.current==DeviceLayout.PHONE
    val interaction=remember {MutableInteractionSource()}
    Row(Modifier.fillMaxWidth().heightIn(min=if(phone) 56.dp else 64.dp)
        .semantics(mergeDescendants=true) {contentDescription="$title，$action"}
        .springPress().clickable(interactionSource=interaction,indication=null,role=Role.Button,onClick=onClick),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f).padding(vertical=10.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
            WindowText(title,ink,15,FontWeight.Medium,lineHeight=22)
            if(detail!=null) WindowText(detail,ink.copy(alpha=.55f),12,lineHeight=18)
        }
        WindowText(action,accent,13,FontWeight.SemiBold,lineHeight=19)
    }
}

@Composable
internal fun SettingsDropdownRow(title: String,value: String,options: List<Pair<String,String>>,dark: Boolean,
    expanded: Boolean,onOpen: ()->Unit,onDismiss: ()->Unit,onSelect: (String)->Unit) {
    SettingsDropdown(title,value,options,dark,expanded,onOpen,onDismiss,onSelect)
}

/** 在线音质：五档磁吸滑块（33 期原版），档位与 bridge 的音质 id 一一对应。 */
@Composable
private fun QualitySnapSlider(value: String,options: List<Pair<String,String>>,dark: Boolean,onSelect: (String)->Unit) {
    val ink=sceneInk(dark)
    val idx=options.indexOfFirst {it.first==value}.coerceAtLeast(0)
    Column(Modifier.fillMaxWidth().padding(top=12.dp,bottom=2.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            WindowText("在线播放音质",ink,15,FontWeight.Medium,lineHeight=22,modifier=Modifier.weight(1f))
            WindowText(options.getOrNull(idx)?.second?:value,ink.copy(alpha=.58f),13,lineHeight=19)
        }
        MagnetSnapSlider(
            index=idx,
            labels=options.map {it.second},
            labelColor=if(dark) Color(0xB3DCE4F8) else ink.copy(alpha=.55f),
            activeLabelColor=if(dark) Color.White else ink,
            contentDescription="在线播放音质",
            modifier=Modifier.padding(top=6.dp,bottom=4.dp),
            onSelect={i-> options.getOrNull(i)?.first?.let(onSelect) },
        )
    }
}

/** 资料库界面：网格 / Bravais 墙面 分段胶囊切换（对齐 Folia 设置页样式），切换后主页立即重建。 */
@Composable
private fun SettingsDeviceProfileSlider(value: String,dark: Boolean,frost: FrostBackdrop?,onSelect: (String)->Unit) {
    val ink=sceneInk(dark)
    val options=listOf("phone" to "手机","tablet" to "平板")
    Row(
        Modifier.fillMaxWidth().padding(vertical=8.dp),
        verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.weight(1f),
            verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(5.dp),
        ) {
            WindowText("设备布局",ink,15,FontWeight.Medium,lineHeight=22,maxLines=1,softWrap=false)
            SettingsInfoDot(ink.copy(alpha=.42f))
        }
        LiquidGlassSegmentedControl(
            options = options,
            selected = value,
            dark = dark,
            frost = frost,
            controlDescription = "设备布局",
            onSelect = { if (it != value) onSelect(it) },
            width = 104.dp,
        )
    }
}

@Composable
private fun SettingsHomeLayoutSlider(value: String,dark: Boolean,frost: FrostBackdrop?,onSelect: (String)->Unit) {
    val ink=sceneInk(dark)
    val options=listOf("grid" to "网格","wall" to "Bravais 墙面")
    Row(
        Modifier.fillMaxWidth().padding(vertical=8.dp),
        verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.weight(1f),
            verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(5.dp),
        ) {
            WindowText("资料库界面",ink,15,FontWeight.Medium,lineHeight=22,maxLines=1,softWrap=false)
            SettingsInfoDot(ink.copy(alpha=.42f))
        }
        LiquidGlassSegmentedControl(
            options = options,
            selected = value,
            dark = dark,
            frost = frost,
            controlDescription = "资料库界面",
            onSelect = onSelect,
            width = 144.dp,
            weights = listOf(1f, 1.75f),
        )
    }
}

@Composable
private fun SettingsInfoDot(color: Color) {
    Canvas(Modifier.size(15.dp)) {
        val stroke=1.2.dp.toPx()
        val cx=size.width*.5f
        val cy=size.height*.5f
        drawCircle(color,radius=size.minDimension*.42f,center=Offset(cx,cy),style=Stroke(stroke))
        drawCircle(color,radius=stroke*.78f,center=Offset(cx,size.height*.31f))
        drawLine(color,Offset(cx,size.height*.47f),Offset(cx,size.height*.69f),stroke*1.2f,StrokeCap.Round)
    }
}

/** 顶部胶囊入口：控制网格首页页签显示，至少保留一个。 */
@Composable
private fun SettingsHomeTabToggles(app: FoliaApp, dark: Boolean) {
    val ink=sceneInk(dark)
    val accent=MaterialTheme.colorScheme.primary
    val tabs=listOf("playlist" to "歌单","explore" to "推荐","albums" to "专辑","local" to "本地")
    val shown=tabs.count { app.displaySettings.homeTabVisible(it.first) }
    Column(Modifier.fillMaxWidth().padding(top=8.dp,bottom=4.dp)) {
        WindowText("顶部胶囊入口",ink,15,FontWeight.Medium,lineHeight=22)
        WindowText("控制网格首页顶部显示哪些页签",ink.copy(alpha=.55f),12,lineHeight=18,modifier=Modifier.padding(top=2.dp))
        Column(Modifier.padding(top=10.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            tabs.chunked(2).forEach { rowTabs ->
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    rowTabs.forEach { (id,label) ->
                        val checked=app.displaySettings.homeTabVisible(id)
                        // 未勾选的项随时可以勾上；只有最后一个已勾选项不能取消。
                        val enabled=!checked || shown>1
                        val interaction=remember(id) {MutableInteractionSource()}
                        Row(
                            Modifier.weight(1f).height(38.dp)
                                .background(if(checked) accent.copy(alpha=.16f) else ink.copy(alpha=.05f),RoundedCornerShape(12.dp))
                                .then(if(checked) Modifier.border(1.dp,accent.copy(alpha=.55f),RoundedCornerShape(12.dp)) else Modifier)
                                .clickable(interactionSource=interaction,indication=null,enabled=enabled) {
                                    val next=!checked
                                    app.displaySettings.setHomeTabVisible(id,next)
                                    // 这里只控制页签入口是否显示，不改变当前曲库来源/当前页签。
                                    app.appearanceVersion++
                                }
                                .padding(horizontal=10.dp),
                            verticalAlignment=Alignment.CenterVertically,
                            horizontalArrangement=Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                Modifier.size(18.dp).background(if(checked) accent else ink.copy(alpha=.14f),RoundedCornerShape(5.dp)),
                                contentAlignment=Alignment.Center,
                            ) {
                                if(checked) WindowText("✓",MaterialTheme.colorScheme.background,12,FontWeight.Bold,lineHeight=12)
                            }
                            WindowText(label,if(enabled) ink.copy(alpha=if(checked) 1f else .78f) else ink.copy(alpha=.35f),13,
                                if(checked) FontWeight.SemiBold else FontWeight.Medium,lineHeight=19)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsDropdown(title: String,value: String,options: List<Pair<String,String>>,dark: Boolean,
    expanded: Boolean,onOpen: ()->Unit,onDismiss: ()->Unit,onSelect: (String)->Unit) {
    val ink=sceneInk(dark)
    val accent=MaterialTheme.colorScheme.primary
    val selected=options.firstOrNull {it.first==value}?.second?:value
    val interaction=remember {MutableInteractionSource()}
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(150, easing = FastOutSlowInEasing),
        label = "dropdownChevron",
    )
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min=64.dp).semantics(mergeDescendants=true) {
            contentDescription="$title，当前$selected";stateDescription=if(expanded) "已展开" else "已收起"
        }.springPress().clickable(interactionSource=interaction,indication=null,role=Role.DropdownList) {
            if(expanded) onDismiss() else onOpen()
        },verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f).padding(vertical=10.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                WindowText(title,ink,15,FontWeight.Medium,lineHeight=22)
                WindowText(selected,ink.copy(alpha=.58f),13,lineHeight=19)
            }
            Canvas(Modifier.size(44.dp).graphicsLayer { rotationZ = chevronRotation }) {
                val cx=size.width/2;val cy=size.height/2
                drawLine(ink.copy(alpha=.6f),Offset(cx-4.dp.toPx(),cy-2.dp.toPx()),Offset(cx,cy+2.dp.toPx()),1.7.dp.toPx(),StrokeCap.Round)
                drawLine(ink.copy(alpha=.6f),Offset(cx,cy+2.dp.toPx()),Offset(cx+4.dp.toPx(),cy-2.dp.toPx()),1.7.dp.toPx(),StrokeCap.Round)
            }
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(120, easing = FastOutSlowInEasing)) + fadeIn(tween(100)),
            exit = shrinkVertically(tween(100, easing = FastOutSlowInEasing)) + fadeOut(tween(80)),
        ) {
            Column(Modifier.fillMaxWidth().padding(bottom=8.dp)) {
                options.forEach {(id,label)->
                    val source=remember(id){MutableInteractionSource()}
                    Row(Modifier.fillMaxWidth().heightIn(min=48.dp)
                        .background(if(id==value) accent.copy(alpha=.10f) else Color.Transparent,RoundedCornerShape(12.dp))
                        .semantics {this.selected=id==value}
                        .springPress().clickable(interactionSource=source,indication=null,role=Role.RadioButton){onSelect(id)}
                        .padding(horizontal=12.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
                        WindowText(label,if(id==value) accent else ink,14,if(id==value) FontWeight.SemiBold else FontWeight.Normal,lineHeight=21,modifier=Modifier.weight(1f))
                        if(id==value) Canvas(Modifier.size(18.dp)) {
                            drawLine(accent,Offset(size.width*.18f,size.height*.5f),Offset(size.width*.42f,size.height*.72f),1.8.dp.toPx(),StrokeCap.Round)
                            drawLine(accent,Offset(size.width*.42f,size.height*.72f),Offset(size.width*.84f,size.height*.25f),1.8.dp.toPx(),StrokeCap.Round)
                        }
                    }
                }
            }
        }
    }
}

/** Tactile segmented bar with per-step detent dots and haptic ticks on each crossed step. */
@Composable
private fun SettingsDetentSlider(
    title: String,
    value: Int,
    min: Int,
    max: Int,
    unit: String,
    dark: Boolean,
    displayValue: Int = value,
    onValueChange: (Int) -> Unit,
) {
    val ink = sceneInk(dark)
    val accent = MaterialTheme.colorScheme.primary
    val view = LocalView.current
    val span = (max - min).coerceAtLeast(1)
    var dragging by remember { mutableStateOf(false) }
    val currentValue by rememberUpdatedState(value.coerceIn(min, max))
    val currentChange by rememberUpdatedState(onValueChange)
    val fraction by animateFloatAsState(
        targetValue = (currentValue - min).toFloat() / span.toFloat(),
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMedium),
        label = "detentSliderPos",
    )
    val thumbScale by animateFloatAsState(
        targetValue = if (dragging) 1.18f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMedium),
        label = "detentThumbScale",
    )
    fun tickHaptic() {
        val code = if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_TICK
            else HapticFeedbackConstants.CLOCK_TICK
        view.performHapticFeedback(code)
    }
    fun updateFromX(x: Float, width: Float, pad: Float) {
        val usable = (width - pad * 2f).coerceAtLeast(1f)
        val raw = ((x - pad) / usable).coerceIn(0f, 1f)
        val next = (min + (raw * span).roundToInt()).coerceIn(min, max)
        if (next != currentValue) {
            tickHaptic()
            currentChange(next)
        }
    }
    Column(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 10.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            WindowText(title, ink, 14, FontWeight.Medium, lineHeight = 20)
            WindowText("$displayValue $unit", accent, 14, FontWeight.SemiBold, lineHeight = 20)
        }
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(34.dp)
                .semantics { contentDescription = "$title，当前 $currentValue $unit" }
                .pointerInput(min, max) {
                    detectTapGestures { offset ->
                        updateFromX(offset.x, size.width.toFloat(), 12.dp.toPx())
                    }
                }
                .pointerInput(min, max) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            dragging = true
                            updateFromX(offset.x, size.width.toFloat(), 12.dp.toPx())
                        },
                        onDragEnd = { dragging = false },
                        onDragCancel = { dragging = false },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            updateFromX(change.position.x, size.width.toFloat(), 12.dp.toPx())
                        },
                    )
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val pad = 12.dp.toPx()
                val cy = size.height / 2f
                val trackW = (size.width - pad * 2f).coerceAtLeast(1f)
                val thumbX = pad + trackW * fraction
                val trackH = 6.dp.toPx()
                // Base track
                drawLine(
                    color = ink.copy(alpha = 0.14f),
                    start = Offset(pad, cy),
                    end = Offset(pad + trackW, cy),
                    strokeWidth = trackH,
                    cap = StrokeCap.Round,
                )
                // Active filled track
                drawLine(
                    color = accent.copy(alpha = 0.85f),
                    start = Offset(pad, cy),
                    end = Offset(thumbX, cy),
                    strokeWidth = trackH,
                    cap = StrokeCap.Round,
                )
                // Discrete per-step detent dots only for short discrete ranges
                if (span <= 16) {
                    val dotRadius = 2.dp.toPx()
                    for (step in 0..span) {
                        val f = step.toFloat() / span.toFloat()
                        val x = pad + trackW * f
                        val passed = x <= thumbX + 1f
                        drawCircle(
                            color = if (passed) Color.White.copy(alpha = 0.85f) else ink.copy(alpha = 0.36f),
                            radius = dotRadius,
                            center = Offset(x, cy),
                        )
                    }
                }
                // Tactile thumb
                val r = 9.5.dp.toPx() * thumbScale
                drawCircle(
                    color = Color.Black.copy(alpha = if (dark) 0.32f else 0.14f),
                    radius = r + 1.5.dp.toPx(),
                    center = Offset(thumbX, cy + 1.dp.toPx()),
                )
                drawCircle(
                    color = Color.White,
                    radius = r,
                    center = Offset(thumbX, cy),
                )
                drawCircle(
                    color = accent,
                    radius = r * 0.45f,
                    center = Offset(thumbX, cy),
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            WindowText("$min $unit", ink.copy(alpha = 0.48f), 11, lineHeight = 16)
            WindowText("$max $unit", ink.copy(alpha = 0.48f), 11, lineHeight = 16)
        }
    }
}

// Release-committed UI density scale slider (75%..160%) with capsule fill and vertical handle.
@Composable
private fun SettingsUiScaleSlider(
    value: Int,
    dark: Boolean,
    onCommit: (Int) -> Unit,
) {
    val minPct = 75
    val maxPct = 160
    val span = (maxPct - minPct).toFloat()
    val ink = sceneInk(dark)
    val accent = MaterialTheme.colorScheme.primary
    val view = LocalView.current
    var draft by remember(value) { mutableIntStateOf(value.coerceIn(minPct, maxPct)) }
    val currentCommit by rememberUpdatedState(onCommit)
    val fraction = ((draft - minPct) / span).coerceIn(0f, 1f)

    fun hapticTick() {
        val code = if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_TICK
            else HapticFeedbackConstants.CLOCK_TICK
        view.performHapticFeedback(code)
    }

    fun percentFromX(x: Float, width: Float, pad: Float): Int {
        val usable = (width - pad * 2f).coerceAtLeast(1f)
        val raw = ((x - pad) / usable).coerceIn(0f, 1f)
        val pct = (minPct + (raw * span).roundToInt()).coerceIn(minPct, maxPct)
        // Soft snap to 100% within ±2% so finding default scale feels effortless.
        return if (kotlin.math.abs(pct - 100) <= 2) 100 else pct
    }

    Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            WindowText("界面缩放", ink, 15, FontWeight.Medium, lineHeight = 22)
            val resetInteraction = remember { MutableInteractionSource() }
            WindowText(
                text = "$draft%",
                color = if (draft == 100) ink else accent,
                size = 20,
                weight = FontWeight.SemiBold,
                lineHeight = 26,
                modifier = Modifier
                    .semantics { contentDescription = "当前界面缩放 $draft%，轻点恢复 100%" }
                    .springPress().clickable(interactionSource = resetInteraction, indication = null, enabled = draft != 100, role = Role.Button) {
                        hapticTick()
                        draft = 100
                        currentCommit(100)
                    },
            )
        }
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(34.dp)
                .semantics { contentDescription = "界面缩放滑块，当前 $draft%" }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val next = percentFromX(offset.x, size.width.toFloat(), 6.dp.toPx())
                        if (next != draft) {
                            hapticTick()
                            draft = next
                        }
                        currentCommit(next)
                    }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            val next = percentFromX(offset.x, size.width.toFloat(), 6.dp.toPx())
                            if (next != draft) {
                                hapticTick()
                                draft = next
                            }
                        },
                        onDragEnd = { currentCommit(draft) },
                        onDragCancel = { currentCommit(draft) },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            val next = percentFromX(change.position.x, size.width.toFloat(), 6.dp.toPx())
                            if (next != draft) {
                                if (next == 100 || next / 5 != draft / 5) hapticTick()
                                draft = next
                            }
                        },
                    )
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val pad = 6.dp.toPx()
                val cy = size.height / 2f
                val trackH = 12.dp.toPx()
                val trackW = (size.width - pad * 2f).coerceAtLeast(1f)
                val handleX = pad + trackW * fraction
                val fillEnd = (handleX - 4.dp.toPx()).coerceAtLeast(pad)
                // Base capsule track
                drawLine(
                    color = ink.copy(alpha = 0.12f),
                    start = Offset(pad, cy),
                    end = Offset(pad + trackW, cy),
                    strokeWidth = trackH,
                    cap = StrokeCap.Round,
                )
                // Active filled capsule
                if (fillEnd > pad) {
                    drawLine(
                        color = accent,
                        start = Offset(pad, cy),
                        end = Offset(fillEnd, cy),
                        strokeWidth = trackH,
                        cap = StrokeCap.Round,
                    )
                }
                // Subtle 100% reference tick
                val defaultX = pad + trackW * ((100 - minPct) / span)
                if (kotlin.math.abs(defaultX - handleX) > 6.dp.toPx()) {
                    drawCircle(
                        color = if (defaultX < fillEnd) Color.White.copy(alpha = 0.55f) else ink.copy(alpha = 0.28f),
                        radius = 2.dp.toPx(),
                        center = Offset(defaultX, cy),
                    )
                }
                // Vertical minimalist handle matching reference style
                drawLine(
                    color = accent,
                    start = Offset(handleX, cy - 12.dp.toPx()),
                    end = Offset(handleX, cy + 12.dp.toPx()),
                    strokeWidth = 2.4.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            WindowText("紧凑", ink.copy(alpha = 0.48f), 11, lineHeight = 16)
            WindowText("放大", ink.copy(alpha = 0.48f), 11, lineHeight = 16)
        }
        Spacer(Modifier.height(4.dp))
        WindowText("松开滑块后按新比例重新加载界面，轻点百分比可恢复 100%", ink.copy(alpha = 0.48f), 11, lineHeight = 16)
    }
}

@Composable
private fun SettingsAdjustment(title: String,display: String,value: Float,range: Float,enabled: Boolean,
    dark: Boolean,start: String,end: String,change: (Float)->Unit) {
    val ink=sceneInk(dark)
    val opacity=if(enabled) 1f else .42f
    Column(Modifier.fillMaxWidth().padding(top=13.dp,bottom=9.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
            WindowText(title,ink.copy(alpha=opacity),14,FontWeight.Medium,lineHeight=22,modifier=Modifier.weight(1f))
            WindowText(display,ink.copy(alpha=opacity),20,FontWeight.Medium,lineHeight=26)
        }
        Slider(value=value*range,onValueChange={change(it/range)},valueRange=0f..range,enabled=enabled,
            modifier=Modifier.fillMaxWidth().semantics {contentDescription=title})
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            WindowText(start,ink.copy(alpha=.45f*opacity),11,lineHeight=16)
            WindowText(end,ink.copy(alpha=.45f*opacity),11,lineHeight=16)
        }
    }
}

@Composable
internal fun WindowText(text: String,color: Color,size: Int,weight: FontWeight=FontWeight.Normal,
    lineHeight: Int=size+6,modifier: Modifier=Modifier,
    maxLines: Int=Int.MAX_VALUE,softWrap: Boolean=true,overflow: TextOverflow=TextOverflow.Clip) {
    BasicText(text,modifier,style=TextStyle(color=color,fontFamily=FontFamily.Default,fontSize=size.sp,
        lineHeight=lineHeight.sp,fontWeight=weight,letterSpacing=0.sp,fontFeatureSettings="tnum"),
        maxLines=maxLines,softWrap=softWrap,overflow=overflow)
}
