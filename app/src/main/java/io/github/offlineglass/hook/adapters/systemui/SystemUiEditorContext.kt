package io.github.offlineglass.hook.adapters.systemui

import android.app.Application
import android.content.ComponentCallbacks
import android.content.Context
import android.content.ContextWrapper

/**
 * A plugin window can have a resource-only ContextImpl with no Application.
 * Compose registers on the view context itself, not just applicationContext.
 * Keep display and UI services on the window, but route both sides of every
 * callback subscription to the Application captured at SystemUI startup.
 */
internal class SystemUiEditorContext(window: Context, private val host: Application) : ContextWrapper(window) {
    override fun getApplicationContext(): Context = host
    override fun registerComponentCallbacks(callback: ComponentCallbacks) = host.registerComponentCallbacks(callback)
    override fun unregisterComponentCallbacks(callback: ComponentCallbacks) = host.unregisterComponentCallbacks(callback)
}
