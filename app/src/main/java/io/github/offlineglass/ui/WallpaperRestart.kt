package io.github.offlineglass.ui

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import io.github.offlineglass.config.WallpaperSwitches
import io.github.offlineglass.targets.TargetSpec
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private val pending = AtomicBoolean()
private var lastRendererRestart = -30_000L
private val editorService = ComponentName(WallpaperSwitches.AOD, "com.miui.keyguard.editor.KeyguardEditorService")
private val personalization = ComponentName(WallpaperSwitches.THEME,
    "com.android.thememanager.settings.personalize.activity.PersonalizeActivity")

internal fun requestWallpaperRestart(context: Context, target: TargetSpec) {
    if (target.packageName !in WallpaperSwitches.packages || !pending.compareAndSet(false, true)) return
    val app = context.applicationContext
    val main = Handler(Looper.getMainLooper())
    fun finish(message: String) {
        pending.set(false)
        Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
    }
    Thread({
        val error = runCatching { reloadWallpaperPackage(app, target) }
            .getOrElse { "无法重载${target.displayName}，请检查 Root 授权和应用状态" }
        main.post {
            when {
                error != null -> finish(error)
                target.packageName == WallpaperSwitches.AOD -> reconnectEditor(app, main, ::finish)
                target.packageName == WallpaperSwitches.THEME -> {
                    val launched = runCatching {
                        app.startActivity(Intent().setComponent(personalization).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.isSuccess
                    finish(if (launched) "已重新打开系统个性化" else "请从设置重新打开系统个性化")
                }
                else -> finish("小米壁纸服务已重启")
            }
        }
    }, "LiquidTab-WallpaperReload").start()
}

private fun reloadWallpaperPackage(context: Context, target: TargetSpec): String? {
    val pkg = target.packageName
    val pm = context.packageManager
    val info = pm.getApplicationInfo(pkg, 0)
    val label = target.displayName
    if (info.packageName != pkg || info.flags and
        (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) return "无法确认系统应用$label"
    val user = info.uid / 100_000
    val process = if (pkg == WallpaperSwitches.AOD) WallpaperSwitches.EDITOR_PROCESS else pkg
    val command = when (pkg) {
        WallpaperSwitches.SERVICE -> {
            val wallpaper = WallpaperManager.getInstance(context).wallpaperInfo
            if (wallpaper != null && (wallpaper.packageName != pkg ||
                    wallpaper.serviceName != "$pkg.wallpaperservice.ImageWallpaper")) return "当前未使用小米静态壁纸"
            if (SystemClock.elapsedRealtime() - lastRendererRestart < 15_000L) return "请稍后再重启壁纸服务"
            // Force-stop can clear the user's selected wallpaper. Android rebinds a stopped
            // image renderer itself. Require a new PID before reporting success.
            """
                [ -n "${'$'}old" ] || exit 24
                dumpsys wallpaper | grep -Fq 'ComponentInfo{$pkg/$pkg.wallpaperservice.ImageWallpaper}' || exit 24
                am stop-app --user $user $pkg || exit 23
                for i in 1 2 3 4 5 6 7 8 9 10; do
                    sleep 0.5
                    current=${'$'}(lookup)
                    [ -n "${'$'}current" ] && [ "${'$'}current" != "${'$'}old" ] && exit 0
                done
                exit 25
            """
        }
        WallpaperSwitches.AOD -> {
            val component = pm.getServiceInfo(editorService, 0)
            if (!component.exported || component.processName != process) return "未找到壁纸编辑服务"
            // Never send a signal to a shared system UID. Let ActivityManager reclaim
            // only a cached editor. Refuse to interrupt another AOD process or an edit.
            """
                [ -n "${'$'}old" ] || exit 0
                dumpsys activity activities | grep -E 'Hist .*com[.]miui[.]aod/' >/dev/null && exit 26
                ps -A -o UID,NAME | awk '$1 == ${info.uid} && ($2 == "$pkg" || index($2,"$pkg:")==1) && $2 != "$process" { print $2 }' | grep -q . && exit 26
                am kill --user $user $pkg || exit 23
                sleep 0.5
                [ "${'$'}(lookup)" != "${'$'}old" ] || exit 26
            """
        }
        WallpaperSwitches.THEME -> {
            val page = pm.getActivityInfo(personalization, 0)
            if (!page.exported || page.packageName != pkg) return "未找到系统个性化页面"
            """
                [ -n "${'$'}old" ] || exit 0
                dumpsys activity activities | grep -E 'Hist .*com[.]miui[.]aod/' >/dev/null && exit 26
                am stop-app --user $user $pkg || exit 23
                sleep 0.4
                [ "${'$'}(lookup)" != "${'$'}old" ] || exit 23
            """
        }
        else -> return "未识别的壁纸应用"
    }
    val script = """
        [ "${'$'}(id -u)" = 0 ] || exit 21
        lookup() { ps -A -o UID,PID,NAME | awk '$1 == ${info.uid} && $3 == "$process" { print $2 }'; }
        old=${'$'}(lookup)
        case "${'$'}old" in *[!0-9]*) exit 22 ;; esac
        $command
    """.trimIndent()
    val job = ProcessBuilder("su", "-c", script).redirectErrorStream(true).redirectOutput(File("/dev/null")).start()
    try {
        if (!job.waitFor(35, TimeUnit.SECONDS)) return "等待 Root 授权超时，请重试"
        val result = job.exitValue()
        if (pkg == WallpaperSwitches.SERVICE && (result == 0 || result == 25))
            lastRendererRestart = SystemClock.elapsedRealtime()
        return when (result) {
            0 -> null
            22 -> "无法确认$label 的进程"
            23 -> "${label}重启请求失败"
            24 -> "当前未使用小米静态壁纸"
            25 -> "尚未确认壁纸服务重新启动"
            26 -> "请退出壁纸编辑器，稍后重试"
            else -> "请在 Root 管理器中允许 LiquidTab 使用 Root 后重试"
        }
    } finally { job.destroy() }
}

private fun reconnectEditor(app: Context, main: Handler, finish: (String) -> Unit) {
    var done = false
    val connection = object : ServiceConnection {
        fun complete(success: Boolean) {
            if (done) return
            done = true
            runCatching { app.unbindService(this) }
            finish(if (success) "壁纸编辑服务已重新连接" else "未能连接壁纸编辑服务")
        }
        override fun onServiceConnected(name: ComponentName, service: IBinder) = complete(name == editorService)
        override fun onServiceDisconnected(name: ComponentName) = complete(false)
    }
    val bound = runCatching {
        app.bindService(Intent().setComponent(editorService), connection, Context.BIND_AUTO_CREATE)
    }.getOrDefault(false)
    if (!bound) connection.complete(false) else main.postDelayed({ connection.complete(false) }, 5000L)
}
