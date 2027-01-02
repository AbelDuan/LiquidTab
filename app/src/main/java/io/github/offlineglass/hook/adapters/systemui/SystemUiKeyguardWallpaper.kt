package io.github.offlineglass.hook.adapters.systemui

import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.UserManager
import android.view.Display
import android.view.View
import io.github.offlineglass.hook.HookConfigReader
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.reflect.Modifier
import java.util.concurrent.Callable

/** A wallpaper-only input. Screen captures must never be cached across unlocks. */
internal object SystemUiKeyguardWallpaper {
    private const val LOCK = WallpaperManager.FLAG_LOCK
    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var enabled = false
    private var epoch = 0
    private var loading = false
    private var source = "none"
    private var preview: Preview? = null
    class Preview(val image: Bitmap, val rotation: Int, val scale: Float, val source: String)

    // The native callback is also sent when the Xiaomi wallpaper service is
    // ready after SystemUI starts. Resolve its owner by the manager field.
    fun install(loader: ClassLoader) {
        val owner = Class.forName("com.android.keyguard.wallpaper.MiuiKeyguardWallPaperManager", false, loader)
        val callback = owner.getDeclaredField("wallpaperCallback")
        require(!Modifier.isStatic(callback.modifiers) && android.os.IInterface::class.java.isAssignableFrom(callback.type))
        val changed = SystemUiMemberContract.unique(callback.type, "onWallpaperChanged", Void.TYPE,
            WallpaperColors::class.java, String::class.java, Integer.TYPE)
        XposedBridge.hookMethod(changed, object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                if (!p.hasThrowable() && p.args[2] == LOCK) main.post { invalidate() }
            }
        })
    }

    fun connect(context: Context) { app = context.applicationContext ?: context }

    fun configure(active: Boolean) {
        if (enabled == active) return
        enabled = active
        invalidate()
    }

    fun invalidate() {
        epoch++
        preview = null
        source = "none"
        main.removeCallbacks(load)
        SystemUiGlass.discardLockInput()
        if (enabled) main.post(load)
    }

    fun forView(view: View): Preview? {
        val entry = preview ?: return null
        val display = view.display ?: return null
        return entry.takeIf { display.displayId == Display.DEFAULT_DISPLAY && display.rotation == it.rotation }
    }

    fun status() = "wallpaper=$source epoch=$epoch loading=$loading"

    private val load = Runnable { prepare() }
    private fun prepare() {
        val context = app ?: return
        if (!enabled || loading || preview != null) return
        val ticket = epoch
        loading = true
        HookConfigReader.onStartupWorker {
            val result = runCatching { read(context) }
            main.post {
                loading = false
                if (!enabled || ticket != epoch) {
                    if (enabled) main.post(load)
                    return@post
                }
                preview = result.getOrNull()
                source = preview?.source ?: result.exceptionOrNull()?.javaClass?.simpleName ?: "unavailable"
                if (preview != null) SystemUiGlass.lockWallpaperReady()
            }
        }
    }

    // Use the service's lock-only descriptor. The convenience drawable API
    // silently falls back to the home wallpaper when this descriptor is null.
    private fun lockFile(loader: ClassLoader): ParcelFileDescriptor? {
        val type = Class.forName("com.miui.miwallpaper.MiuiWallpaperManager", false, loader)
        val singleton = type.getDeclaredField("sInstance")
        val service = type.getDeclaredField("mService")
        require(singleton.type == type && Modifier.isStatic(singleton.modifiers) &&
            !Modifier.isStatic(service.modifiers) && service.type.isInterface &&
            android.os.IInterface::class.java.isAssignableFrom(service.type))
        val manager = singleton.get(null) ?: return null
        val remote = service.get(manager) ?: return null
        val open = SystemUiMemberContract.unique(remote.javaClass, "getMiuiWallpaperPreview",
            ParcelFileDescriptor::class.java, Integer.TYPE)
        require(!Modifier.isStatic(open.modifiers))
        return open.invoke(remote, LOCK) as? ParcelFileDescriptor
    }

    private fun read(context: Context): Preview? {
        if (context.getSystemService(UserManager::class.java)?.isUserForeground != true) return null
        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
        val size = Point().also { display.getRealSize(it) }
        val rotation = display.rotation
        if (size.x <= 0 || size.y <= 0) return null
        val scale = minOf(.5f, 1536f / maxOf(size.x, size.y))
        val w = (size.x * scale).toInt().coerceAtLeast(1)
        val h = (size.y * scale).toInt().coerceAtLeast(1)
        fun decode(file: ParcelFileDescriptor?, origin: String) = file?.use {
            val input = ImageDecoder.createSource(Callable {
                AssetFileDescriptor(ParcelFileDescriptor.dup(it.fileDescriptor), 0, AssetFileDescriptor.UNKNOWN_LENGTH)
            })
            val bitmap = ImageDecoder.decodeBitmap(input) { decoder, info, _ ->
                val crop = SystemUiKeyguardCapture.centerCrop(info.size.width, info.size.height, w, h)
                    ?: error("Unsupported wallpaper bounds")
                decoder.allocator = ImageDecoder.ALLOCATOR_HARDWARE
                decoder.setTargetSize(crop[0], crop[1])
                decoder.crop = Rect(crop[2], crop[3], crop[2] + w, crop[3] + h)
            }
            Preview(bitmap, rotation, scale, origin)
        }
        return runCatching { decode(lockFile(context.classLoader), "miui-lock") }.getOrNull()
            ?: decode(context.getSystemService(WallpaperManager::class.java)?.getWallpaperFile(LOCK), "android-lock")
    }
}
