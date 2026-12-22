package top.izuna.yuling

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/**
 * 歌词舞台池：糖果 / 烟花的 WebView 建一次就不再拆。
 *
 * 以前每次进播放页都新建 WebView、退出就 destroy：内核要重载、页面要重新解析、着色器要重新编译，
 * 表现出来就是「点进糖果要等半天，还要先看一屏预热」。现在页面离开只是把舞台搬回窗口角落的
 * 1×1 宿主里（仍然 attached 在窗口上，GL 资源不会被回收），下次进来直接搬回页面 ——
 * 真正的建台子只发生在整个 App 的第一次（启动后空闲时预热）。
 */
internal object LyricStagePool {
    const val CANDY = "candy"
    const val HANABI = "hanabi"

    /**
     * 一次挂载对池化舞台的租约。舞台是全进程单实例：两个页面先后挂载时，
     * 后挂载的一方拿到新租约，旧页面之后才发生的 onRelease 不得把新宿主正在用的舞台
     * detach / 藏回角落（否则新宿主黑屏，或旧页面的回调继续推状态给舞台）。
     */
    class StageLease internal constructor(val key: String, val view: View, internal val id: Long)

    private var host: FrameLayout? = null
    private var hostActivity: Activity? = null
    private val stages = LinkedHashMap<String, View>()
    private val leases = HashMap<String, Long>()
    private var leaseSerial = 0L

    private fun activityOf(context: Context): Activity? {
        var cursor: Context = context
        while (cursor is ContextWrapper) {
            if (cursor is Activity) return cursor
            cursor = cursor.baseContext
        }
        return null
    }

    /** 舞台的藏身处：挂在当前 Activity 的窗口上，1×1、透明、不挡触摸。 */
    private fun ensureHost(context: Context): FrameLayout? {
        val activity = activityOf(context) ?: return null
        val current = host
        if (current != null && hostActivity === activity) return current
        val next = FrameLayout(activity).apply {
            alpha = 0f
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        // 挂不上窗口（Activity 正在销毁、窗口已 detach）就直接放弃这次：
        // 记下来当藏身处的话，舞台会被塞进一个不在窗口树里的容器，
        // WebView 既拿不到可见性事件也不上屏，看起来就跟「卡住/不画」一样。
        val attached = runCatching { activity.addContentView(next, ViewGroup.LayoutParams(1, 1)) }.isSuccess
        if (!attached) return null
        host = next
        hostActivity = activity
        // 换了窗口（理论上只有重建 Activity 才会发生）：把还活着的舞台搬回新窗户里。
        stages.values.toList().forEach { view ->
            (view.parent as? ViewGroup)?.removeView(view)
            runCatching { next.addView(view, ViewGroup.LayoutParams(1, 1)) }
        }
        return next
    }

    /** 页面要显示舞台：从池里取（第一次才真建），并先从旧父容器上摘下来。 */
    fun obtain(context: Context, key: String, create: () -> View): StageLease {
        ensureHost(context)
        val view = stages.getOrPut(key) { create() }
        (view.parent as? ViewGroup)?.removeView(view)
        val id = ++leaseSerial
        leases[key] = id
        return StageLease(key, view, id)
    }

    fun isCurrent(lease: StageLease): Boolean = leases[lease.key] == lease.id

    /**
     * 页面离开了：只有仍持有当前租约时才收尾（停播报状态 + 藏回角落）；
     * 租约已被后来的宿主取代时什么都不做。
     */
    fun release(lease: StageLease, detach: () -> Unit) {
        if (!isCurrent(lease)) return
        leases.remove(lease.key)
        detach()
        stash(lease.key, lease.view)
    }

    /** 页面离开了：舞台挂回角落，不销毁。 */
    private fun stash(key: String, view: View) {
        (view.parent as? ViewGroup)?.removeView(view)
        // 没有藏身处（Activity 正在销毁、addContentView 失败过）时不能就这么走人：
        // 这时 view 已经离开页面，又没人收留，就成了游离对象 —— 还在池里，但不在任何窗口树里，
        // WebView 拿不到可见性与尺寸事件，下次 obtain 搬回页面就是一块不画的死画布（用户看到黑屏），
        // 而且 context 是 Activity，Activity 一销毁就整块泄漏。宁可真拆，下次重新建。
        val holder = host
        val placed = holder != null && runCatching { holder.addView(view, ViewGroup.LayoutParams(1, 1)) }.isSuccess
        if (!placed) {
            stages.remove(key)
            when (view) {
                is CandyLyricsView -> view.release()
                is HanabiLyricsView -> view.release()
            }
        }
    }

    /** 启动后空闲时预热：还没建过就把台子搭起来，页面自己加载、起引擎、编着色器。 */
    fun prewarm(context: Context, key: String, create: () -> View) {
        if (stages.containsKey(key)) return
        val holder = ensureHost(context) ?: return
        if (stages.containsKey(key)) return
        // 预热是后台自己跑的，WebView 创建失败（内核异常、内存不足）不能把整个 App 拖崩。
        val view = runCatching { create() }.getOrNull() ?: return
        stages[key] = view
        runCatching { holder.addView(view, ViewGroup.LayoutParams(1, 1)) }
    }

    fun has(key: String) = stages.containsKey(key)

    fun drop(key: String) {
        leases.remove(key)
        val view = stages.remove(key) ?: return
        (view.parent as? ViewGroup)?.removeView(view)
        when (view) {
            is CandyLyricsView -> view.release()
            is HanabiLyricsView -> view.release()
        }
    }

    /** Activity 真销毁时才真拆：不然 WebView 会跟着窗口一起泄漏。 */
    fun releaseAll(activity: Activity) {
        // host 已经被拆掉（hostActivity 为 null）时也要继续往下清：早期版本里 stash 没能安置的舞台
        // 会留在 stages 里没有父容器，如果这里因为 hostActivity 是 null 就 return，它们永远不会被释放。
        if (hostActivity != null && hostActivity !== activity) return
        stages.values.toList().forEach { view ->
            (view.parent as? ViewGroup)?.removeView(view)
            when (view) {
                is CandyLyricsView -> view.release()
                is HanabiLyricsView -> view.release()
            }
        }
        stages.clear()
        leases.clear()
        host?.let { (it.parent as? ViewGroup)?.removeView(it) }
        host = null
        hostActivity = null
    }
}
