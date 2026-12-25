package top.izuna.yuling

import android.content.Context
import androidx.compose.runtime.*

/** Shared by live and cached scenes; opt-in only, persisted across process restarts. */
internal class DisplaySettings(context: Context) {
    private val store=context.getSharedPreferences("display",Context.MODE_PRIVATE)
    var themeMode by mutableStateOf(store.getString("theme-mode","system")?:"system")
        private set
    fun dark(system: Boolean)=when(themeMode) {"dark"->true;"light"->false;else->system}
    fun setTheme(mode: String) {
        require(mode in setOf("system","light","dark"))
        themeMode=mode;store.edit().putString("theme-mode",mode).apply()
        onFloatingLyricsChanged?.invoke()
    }
    var uiScalePercent by mutableIntStateOf(store.getInt("ui-scale-percent",100).coerceIn(75,160))
        private set
    fun setUiScale(percent: Int) {
        val clamped=percent.coerceIn(75,160)
        if(uiScalePercent==clamped) return
        uiScalePercent=clamped
        store.edit().putInt("ui-scale-percent",clamped).commit()
    }
    /** 设置、账户和播放控制气泡的液态玻璃材质；关闭后只保留原毛玻璃。 */
    var liquidGlassEnabled by mutableStateOf(store.getBoolean("liquid-glass",true))
        private set
    fun setLiquidGlass(enabled: Boolean) {
        if(liquidGlassEnabled==enabled) return
        liquidGlassEnabled=enabled
        store.edit().putBoolean("liquid-glass",enabled).apply()
    }
    /** 光丝浮光：播放条头像外缘那圈光。形态 0 随机 / 1 花 / 2 轨道 / 3 水波 / 4 蝶翼 / 5 电流。 */
    var silkHaloEnabled by mutableStateOf(store.getBoolean("silk-halo",true))
        private set
    fun setSilkHalo(enabled: Boolean) {
        if(silkHaloEnabled==enabled) return
        silkHaloEnabled=enabled
        store.edit().putBoolean("silk-halo",enabled).apply()
    }
    var silkShape by mutableIntStateOf(store.getInt("silk-shape",0).coerceIn(0,5))
        private set
    fun setSilkShapeIndex(shape: Int) {
        val clamped=shape.coerceIn(0,5)
        if(silkShape==clamped) return
        silkShape=clamped
        store.edit().putInt("silk-shape",clamped).apply()
    }
    var silkPalette by mutableIntStateOf(store.getInt("silk-palette",3).coerceIn(0,3))
        private set
    fun setSilkPaletteIndex(index: Int) {
        val clamped=index.coerceIn(0,3)
        if(silkPalette==clamped) return
        silkPalette=clamped
        store.edit().putInt("silk-palette",clamped).apply()
    }
    /** 资料库首页布局：grid = 网格，wall = Rust 动态卡片墙面（原 Bravais 墙面）。 */
    var homeLayout by mutableStateOf(store.getString("home-layout","wall")?: "wall")
        private set
    fun setHomeLayoutMode(mode: String) {
        require(mode in setOf("grid","wall"))
        if(homeLayout==mode) return
        homeLayout=mode
        store.edit().putString("home-layout",mode).apply()
    }
    /** 设备布局：空 = 尚未选择（启动时弹窗）；phone = 手机布局，tablet = 平板布局。 */
    var deviceProfile by mutableStateOf(store.getString("device-profile","")?: "")
        private set
    fun updateDeviceProfile(profile: String) {
        require(profile in setOf("phone","tablet"))
        if(deviceProfile==profile) return
        deviceProfile=profile
        store.edit().putString("device-profile",profile).apply()
    }
    /** 网格首页顶部胶囊页签的显示开关（歌单/推荐/专辑/本地）。 */
    private val homeTabShown = mutableStateMapOf(
        "playlist" to store.getBoolean("home-tab-playlist", true),
        "explore" to store.getBoolean("home-tab-explore", true),
        "albums" to store.getBoolean("home-tab-albums", true),
        "local" to store.getBoolean("home-tab-local", true),
    )
    fun homeTabVisible(id: String): Boolean = homeTabShown[id] ?: true
    fun setHomeTabVisible(id: String, visible: Boolean) {
        if (id !in homeTabShown) return
        if (!visible && homeTabShown.values.count { it } <= 1) return
        if (homeTabShown[id] == visible) return
        homeTabShown[id] = visible
        store.edit().putBoolean("home-tab-$id", visible).apply()
    }
    var hdrEnabled by mutableStateOf(store.getBoolean("hdr-enabled",false))
        private set
    fun setHdr(enabled: Boolean) {
        if(hdrEnabled==enabled) return
        hdrEnabled=enabled
        store.edit().putBoolean("hdr-enabled",enabled).apply()
    }
    var centerMusicBarEnabled by mutableStateOf(store.getBoolean("center-music-bar",false))
        private set
    fun setCenterMusicBar(enabled: Boolean) {
        if(centerMusicBarEnabled==enabled) return
        centerMusicBarEnabled=enabled
        store.edit().putBoolean("center-music-bar",enabled).apply()
    }
    /** 屏幕常亮：开着的时候只要folia-xinxin在前台，屏幕就不会自己熄。 */
    var keepScreenOn by mutableStateOf(store.getBoolean("keep-screen-on",false))
        private set
    fun setStayAwake(enabled: Boolean) {
        if(keepScreenOn==enabled) return
        keepScreenOn=enabled
        store.edit().putBoolean("keep-screen-on",enabled).apply()
    }
    var lyricsTapToHideEnabled by mutableStateOf(store.getBoolean("lyrics-tap-to-hide",true))
        private set
    fun setLyricsTapToHide(enabled: Boolean) {
        if(lyricsTapToHideEnabled==enabled) return
        lyricsTapToHideEnabled=enabled
        store.edit().putBoolean("lyrics-tap-to-hide",enabled).apply()
    }
    var lyricsAutoHideEnabled by mutableStateOf(store.getBoolean("lyrics-auto-hide",true))
        private set
    fun setLyricsAutoHide(enabled: Boolean) {
        if(lyricsAutoHideEnabled==enabled) return
        lyricsAutoHideEnabled=enabled
        store.edit().putBoolean("lyrics-auto-hide",enabled).apply()
    }
    var lyricsAutoHideSeconds by mutableIntStateOf(store.getInt("lyrics-auto-hide-sec",4).coerceIn(2,15))
        private set
    fun setLyricsAutoHideDelay(seconds: Int) {
        val clamped=seconds.coerceIn(2,15)
        if(lyricsAutoHideSeconds==clamped) return
        lyricsAutoHideSeconds=clamped
        store.edit().putInt("lyrics-auto-hide-sec",clamped).apply()
    }
    var onFloatingLyricsChanged: (() -> Unit)? = null
    var floatingLyricsEnabled by mutableStateOf(store.getBoolean("floating-lyrics-enabled",false))
        private set
    fun setFloatingLyrics(enabled: Boolean) {
        if(floatingLyricsEnabled==enabled) return
        floatingLyricsEnabled=enabled
        store.edit().putBoolean("floating-lyrics-enabled",enabled).apply()
        onFloatingLyricsChanged?.invoke()
    }
    var floatingLyricsTwoLines by mutableStateOf(store.getBoolean("floating-lyrics-two-lines",true))
        private set
    fun setFloatingLyricsTwoLinesMode(twoLines: Boolean) {
        if(floatingLyricsTwoLines==twoLines) return
        floatingLyricsTwoLines=twoLines
        store.edit().putBoolean("floating-lyrics-two-lines",twoLines).apply()
        onFloatingLyricsChanged?.invoke()
    }
    var floatingLyricsFontSp by mutableIntStateOf(store.getInt("floating-lyrics-font-sp",19).coerceIn(12,120))
        private set
    fun setFloatingLyricsFontSize(sp: Int) {
        val clamped=sp.coerceIn(12,120)
        if(floatingLyricsFontSp==clamped) return
        floatingLyricsFontSp=clamped
        store.edit().putInt("floating-lyrics-font-sp",clamped).apply()
        onFloatingLyricsChanged?.invoke()
    }
    var floatingLyricsKeepScreenOn by mutableStateOf(store.getBoolean("floating-lyrics-keep-screen-on",false))
        private set
    fun setFloatingLyricsKeepScreen(enabled: Boolean) {
        if(floatingLyricsKeepScreenOn==enabled) return
        floatingLyricsKeepScreenOn=enabled
        store.edit().putBoolean("floating-lyrics-keep-screen-on",enabled).apply()
        onFloatingLyricsChanged?.invoke()
    }
    var floatingLyricsLocked by mutableStateOf(store.getBoolean("floating-lyrics-locked",false))
        private set
    fun setFloatingLyricsLock(locked: Boolean) {
        if(floatingLyricsLocked==locked) return
        floatingLyricsLocked=locked
        store.edit().putBoolean("floating-lyrics-locked",locked).apply()
        onFloatingLyricsChanged?.invoke()
    }
    var floatingLyricsColorIndex by mutableIntStateOf(store.getInt("floating-lyrics-color",0).coerceIn(0,4))
        private set
    fun setFloatingLyricsColor(index: Int) {
        val clamped=index.coerceIn(0,4)
        if(floatingLyricsColorIndex==clamped) return
        floatingLyricsColorIndex=clamped
        store.edit().putInt("floating-lyrics-color",clamped).apply()
        onFloatingLyricsChanged?.invoke()
    }
    fun floatingLyricsCenterX(landscape: Boolean): Int {
        val key=if(landscape) "floating-lyrics-cx-land" else "floating-lyrics-cx-port"
        return store.getInt(key,-1)
    }
    fun floatingLyricsY(landscape: Boolean): Int {
        val key=if(landscape) "floating-lyrics-y-land" else "floating-lyrics-y-port"
        return store.getInt(key,-1)
    }
    fun saveFloatingLyricsPos(landscape: Boolean, centerX: Int, y: Int) {
        val xKey=if(landscape) "floating-lyrics-cx-land" else "floating-lyrics-cx-port"
        val yKey=if(landscape) "floating-lyrics-y-land" else "floating-lyrics-y-port"
        store.edit().putInt(xKey,centerX).putInt(yKey,y).apply()
    }
}
