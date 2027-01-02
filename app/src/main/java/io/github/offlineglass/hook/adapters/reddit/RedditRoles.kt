package io.github.offlineglass.hook.adapters.reddit

import android.app.Activity
import android.app.BroadcastOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.view.View
import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge
import java.lang.reflect.Modifier

/** Tie Post to the same bottom-bar models that supplied Compose's visible labels. */
internal object RedditRoles {
    private data class Role(val name: String, val resources: List<Int>)
    private var models = emptyList<Role>()
    private var lastModels: List<Role>? = null
    private var lastLabels: List<String>? = null
    var positions: IntArray? = null
        private set
    val createIndex get() = if (nativeIndex(RedditPages.CREATE) >= 0 && positions != null) RedditPages.CREATE else -1
    val slots get() = positions?.size ?: lastLabels?.size ?: 0
    fun nativeIndex(slot: Int) = positions?.getOrNull(slot) ?: slot
    fun slot(native: Int) = if (native < 0) -1 else positions?.indexOf(native) ?: native
    var titles: List<String>? = null
        private set
    private var pages: List<String>? = null
    private var reported: List<String>? = null
    val synced get() = pages != null && reported == pages
    private var reporting = false
    private var retryAt = 0L

    fun install(screen: Class<*>) {
        val factory = RedditReflection.method(screen) {
            it.declaringClass == screen && it.parameterCount == 2 &&
                List::class.java.isAssignableFrom(it.returnType) && it.returnType == it.parameterTypes[0] &&
                it.parameterTypes[1].name == "com.reddit.launch.usecase.BottomNavTabListUseCaseParams"
        } ?: error("bottom model factory unavailable")
        XposedBridge.hookMethod(factory, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if ((param.args[1] as? Enum<*>)?.name != "BOTTOM_BAR") return
                val rows = param.args[0] as? List<*> ?: return
                models = runCatching {
                    check(rows.size in 3..6)
                    rows.map { row ->
                        val fields = row!!.javaClass.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
                        val role = fields.single { it.type.name == "com.reddit.launch.bottomnav.BottomNavTab" }
                            .apply { isAccessible = true }.get(row) as Enum<*>
                        val ids = fields.filter { it.type == Integer.TYPE }.map { it.isAccessible = true; it.getInt(row) }
                        check(ids.size in 1..4)
                        Role(role.name, ids)
                    }
                }.getOrDefault(emptyList())
            }
        })
    }

    fun sync(owner: View, labels: List<String>?) {
        if (labels == null || labels.distinct().size != labels.size) {
            positions = null
            lastLabels = null
            titles = null
            pages = null
            return
        }
        val changed = lastLabels != labels || lastModels != models
        if (changed) {
            lastLabels = labels
            lastModels = models
            val byTitle = models.map { role ->
                val strings = role.resources.mapNotNull { runCatching { owner.resources.getString(it).trim() }.getOrNull() }
                RedditPages.uniqueIndex(labels, strings)
            }
            positions = if (byTitle.sorted() == labels.indices.toList())
                RedditPages.resolve(labels.indices.map { models[byTitle.indexOf(it)].name }) else null
            titles = positions?.map { labels.getOrNull(it).orEmpty() } ?: labels
            pages = positions?.mapIndexed { i, native ->
                when {
                    native < 0 -> ""
                    i == RedditPages.CREATE -> "创建"
                    else -> labels[native]
                }
            }
        }
        val pending = pages ?: return
        if (synced || reporting || (!changed && android.os.SystemClock.uptimeMillis() < retryAt)) return
        reporting = true
        retryAt = android.os.SystemClock.uptimeMillis() + 30_000
        val ctx = owner.context.applicationContext
        val request = Intent(ConfigContract.ACTION_CONFIG_REQUEST)
            .setClassName("io.github.offlineglass", "io.github.offlineglass.config.ConfigRequestReceiver")
            .putExtra(ConfigContract.EXTRA_REQUEST_PACKAGE, ctx.packageName)
            .putStringArrayListExtra(ConfigContract.KEY_NAVIGATION_LABELS, ArrayList(pending))
        runCatching {
            ctx.sendOrderedBroadcast(request, null, BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle(),
                object : BroadcastReceiver() {
                    override fun onReceive(context: Context?, intent: Intent?) {
                        reporting = false
                        if (resultCode == Activity.RESULT_OK) reported = pending
                    }
                }, null, Activity.RESULT_CANCELED, null, null)
        }.onFailure { reporting = false }
    }
}
