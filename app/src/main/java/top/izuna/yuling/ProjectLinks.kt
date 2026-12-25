package top.izuna.yuling

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

/** 项目仓库链接：设置 → 关于 和首次启动的 Star 引导共用同一地址。 */
internal object ProjectLinks {
    const val REPOSITORY = "https://github.com/tiantianyouxi111/main-fork-Yuling"

    fun openRepository(context: Context) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(REPOSITORY)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context.applicationContext, "没有找到可打开网页的浏览器", Toast.LENGTH_SHORT).show()
        }
    }
}