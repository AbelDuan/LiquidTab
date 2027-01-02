package io.github.offlineglass.hook.adapters.mi_gallery

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.UserManager
import android.util.Log
import io.github.offlineglass.config.LocalSettings
import io.github.offlineglass.targets.XiaomiSystemTargets
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// BOOT_COMPLETED is delivered after credential unlock. No activity or
// Gallery launch is needed to restore the user's existing enabled state.
class GalleryStartupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED && intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val pending = goAsync()
        GalleryRootController.synchronize(context) { pending.finish() }
    }
}

/** Manager-owned entry: the existing Gallery switch remains authoritative. */
internal object GalleryRootController {
    private val executor = Executors.newSingleThreadExecutor()
    private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"
    // Owned by the serial worker. Boot, upgrade and explicit enable always bypass resume coalescing.
    private var lastSuccess: Long? = null
    private var stagedApk: String? = null

    fun synchronize(context: Context, fromResume: Boolean = false, finished: () -> Unit = {}) {
        val app = context.applicationContext
        executor.execute {
            try {
                // Boot and package replacement can arrive before the manager
                // has populated its HyperOS inventory. Check this user here.
                if (!XiaomiSystemTargets.xiaomiRom) return@execute
                if (app.getSystemService(UserManager::class.java)?.isUserUnlocked != true) return@execute
                if (!LocalSettings.configFor(app, "com.miui.gallery").enabled) return@execute
                try {
                    app.packageManager.getApplicationInfo(XiaomiSystemTargets.LAUNCHER_PACKAGE, 0)
                    if (!app.packageManager.getApplicationInfo("com.miui.gallery",0).enabled) return@execute
                } catch (_: PackageManager.NameNotFoundException) { return@execute }
                val staging = File(app.cacheDir, "mi_gallery_bridge").apply { mkdirs() }
                val apk = File(app.applicationInfo.sourceDir)
                val stamp = "${apk.lastModified()}-${apk.length()}"
                val assets = listOf("loader", "libliquidtab_gallery.so")
                val ready = stagedApk == stamp && assets.all { File(staging, it).length() > 0 }
                if (ready && fromResume && lastSuccess?.let {
                    android.os.SystemClock.elapsedRealtime() - it in 0L until 30_000L
                } == true) return@execute
                lastSuccess = null
                if (!ready) {
                    stagedApk = null
                    for (name in assets) {
                        app.assets.open("mi_gallery_bridge/$name").use { input ->
                            File(staging, name).outputStream().use(input::copyTo)
                        }
                    }
                    stagedApk = stamp
                }
                val root = "/data/local/tmp/liquidtab-gallery"
                val dollar = '$'
                val script = """
                    set -e
                    mkdir -p $root
                    test ! -L $root/manager-version
                    test ! -L $root/host.log
                    p=${dollar}(pidof liquidtab-gallery-host || true)
                    old=${dollar}(cat $root/manager-version 2>/dev/null || true)
                    if [ -n "${dollar}p" ] && [ "${dollar}old" = ${quote(stamp)} ]; then exit 0; fi
                    for pid in ${dollar}p; do
                      name=${dollar}(tr '\000' '\n' < /proc/${dollar}pid/cmdline | head -n 1)
                      if [ "${dollar}name" = liquidtab-gallery-host ]; then kill "${dollar}pid"; fi
                    done
                    for attempt in 1 2 3 4 5 6 7 8 9 10; do
                      if ! pidof liquidtab-gallery-host > /dev/null; then break; fi
                      sleep 0.1
                    done
                    cp ${quote(File(staging, "loader").absolutePath)} $root/loader.new
                    cp ${quote(File(staging, "libliquidtab_gallery.so").absolutePath)} $root/library.new
                    chown 0:0 $root/loader.new $root/library.new
                    chmod 755 $root $root/loader.new
                    chmod 644 $root/library.new
                    chcon u:object_r:system_lib_file:s0 $root/library.new
                    if [ ! -e $root/footer-v6.bin ] && [ ! -L $root/footer-v6.bin ]; then
                      (umask 077; set -C; : > $root/footer-v6.bin)
                      dd if=/dev/zero of=$root/footer-v6.bin bs=864 count=1
                    fi
                    test -f $root/footer-v6.bin
                    test ! -L $root/footer-v6.bin
                    test "${dollar}(stat -c '%u:%h:%s' $root/footer-v6.bin)" = '0:1:864'
                    chmod 644 $root/footer-v6.bin
                    chcon u:object_r:system_lib_file:s0 $root/footer-v6.bin
                    # Optional, root-owned scratch space for the original
                    # engine's compressed and expanded metadata only.
                    if [ ! -e "$root/engine-data" ] && [ ! -L "$root/engine-data" ]; then
                      (umask 077; set -C; : > "$root/engine-data") || true
                    fi
                    if [ -f "$root/engine-data" ] && [ ! -L "$root/engine-data" ] &&
                       [ "$(stat -c '%u:%h' "$root/engine-data")" = '0:1' ]; then
                      chmod 644 "$root/engine-data" && chcon u:object_r:system_lib_file:s0 "$root/engine-data" || true
                    fi
                    mv -f $root/loader.new $root/loader
                    mv -f $root/library.new $root/libliquidtab_gallery.so
                    echo ${quote(stamp)} > $root/manager-version
                    CLASSPATH=${quote(apk.absolutePath)} nohup /system/bin/app_process /system/bin io.github.offlineglass.hook.adapters.mi_gallery.GalleryRootHost > $root/host.log 2>&1 < /dev/null &
                    # Keep queued syncs behind the short process-name gap.
                    child=${dollar}!
                    for attempt in 1 2 3 4 5 6 7 8 9 10; do
                      if pidof liquidtab-gallery-host > /dev/null; then break; fi
                      if ! kill -0 "${dollar}child" 2>/dev/null; then break; fi
                      sleep 0.05
                    done
                """.trimIndent()
                val process = ProcessBuilder("su", "-c", script).redirectErrorStream(true)
                    .redirectOutput(File(staging, "launcher.log")).start()
                if (!process.waitFor(8, TimeUnit.SECONDS)) {
                    process.destroy()
                    error("Gallery bridge launch timed out")
                }
                check(process.exitValue()==0) { "Gallery bridge launcher exit=${process.exitValue()}" }
                lastSuccess = android.os.SystemClock.elapsedRealtime()
                Log.i("GalleryRootController", "Gallery host synchronized $stamp")
            } catch (error: Exception) {
                Log.e("GalleryRootController", "Gallery bridge launch failed", error)
            } finally { finished() }
        }
    }
}
