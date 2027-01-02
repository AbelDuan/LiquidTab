package io.github.offlineglass.hook.adapters.mi_wallpaper

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.view.View
import java.lang.reflect.Modifier

internal const val EDITOR = "com.miui.keyguard.editor."
internal data class Papers(val lock: Any, val home: Any, val follow: Int)
internal class StaticOnly : Exception()

/** Resolve the editor contract once in its own loader. No version table or field ordering. */
internal class EditorApi(private val app: Application) {
    fun type(name: String): Class<*> = app.classLoader.loadClass(EDITOR + name)
    private fun companion(name: String) = type(name).getField("Companion").get(null)!!
    private val config = type("data.bean.CommonConfig")
    private val info = type("data.bean.WallpaperInfo")
    private val role = type("data.template.WallpaperInfoType")
    private val setRole = info.getMethod("setInfoType", role)
    private val lockRole = role.getField("LOCK_WALLPAPER").get(null)
    private val homeRole = role.getField("HOME_WALLPAPER").get(null)
    private val resource = info.getMethod("getResourceType")
    private val bitmap = info.getMethod("getCurrentWallpaper")
    private val getLock = config.getMethod("getLockscreenInfo")
    private val getHome = config.getMethod("getHomeInfo")
    private val lockPaper = getLock.returnType.getMethod("getWallpaperInfo")
    private val homePaper = getHome.returnType.getMethod("getWallpaperInfo")
    private val setLock = getLock.returnType.getMethod("setWallpaperInfo", info)
    private val setHome = getHome.returnType.getMethod("setWallpaperInfo", info)
    private val follow = getHome.returnType.getMethod("getFollowStatus")
    private val setFollow = getHome.returnType.getMethod("setFollowStatus", Integer.TYPE)
    private val gson = type("utils.GsonSingletonKt").getMethod("getGSON_SINGLETON").invoke(null)!!
    private val encode = gson.javaClass.getMethod("toJson", Any::class.java)
    private val decode = gson.javaClass.getMethod("fromJson", String::class.java, Class::class.java)
    private val apiClass = type("data.template.TemplateApi")
    private val api by lazy {
        val factory = companion("data.template.TemplateApi")
        factory.javaClass.getMethod("getInstance", Context::class.java).invoke(factory, app)!!
    }
    private val flush = companion("data.template.TemplateApiImpl")
    private val waiting = flush.javaClass.getMethod("isWaitingFlush")
    private val load = apiClass.getMethod("loadTemplateWallpaper", info, Boolean::class.javaPrimitiveType)
    private val read = apiClass.getMethod("readTemplateInfo")
    private val save = apiClass.getMethod("updateCurrentTemplate", config, String::class.java,
        Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
    private val controller = companion("edit.wallpaper.WallpaperController")
    private val pick = controller.javaClass.getMethod("getPickWallpaperColorInfo",
        String::class.java, Int::class.javaObjectType, Int::class.javaObjectType)
    private val apply = apiClass.getMethod("reapplyCurrentWallpaper", info, info, pick.returnType)
    private val theme = type("utils.ThemeUtil").getField("INSTANCE").get(null)!!
    private val ensure = theme.javaClass.getMethod("ensureWallpaperDirReady")
    private val clock = getLock.returnType.getMethod("getClockInfo")
    private val signature = getLock.returnType.getMethod("getSignatureInfo")
    private val templateId = clock.returnType.getMethod("getTemplateId")
    private val style = clock.returnType.getMethod("getStyle")
    private val alignment = signature.returnType.getMethod("getAlignment")

    fun isFlushing() = waiting.invoke(flush) == true

    // Read one Room snapshot on the editor worker. Unlike updateTemplate,
    // applying a different light/dark image does not change these records.
    private val history by lazy { History() }
    private inner class History {
        private val factory = companion("data.db.EditorDatabase")
        private val database = factory.javaClass.getMethod("getInstance", Context::class.java)
        private val getter = database.returnType.getMethod("getTemplateHistoryDao")
        private val dao = getter.invoke(database.invoke(factory, app))
        private val readAll = getter.returnType.getMethod("queryAll")
        private val row = type("data.bean.TemplateHistoryConfig")
        private val current = row.getMethod("isCurrent")
        private val id = row.getMethod("getId")
        private val created = row.getMethod("getLastModifiedTime")
        fun snapshot(): TemplateRows {
            val rows = readAll.invoke(dao) as List<*>
            check(rows.size in 1..128)
            val keys = rows.map {
                check(row.isInstance(it))
                TemplateRow(id.invoke(it) as Long, created.invoke(it) as Long) to (current.invoke(it) as Int)
            }
            check(keys.all { it.second in 0..1 })
            val active = keys.single { it.second == 1 }.first
            return TemplateRows(active, keys.filter { it.second == 0 }.map { it.first }.toSet())
        }
    }
    fun rows() = history.snapshot()
    fun readCurrent(): Any {
        check(!isFlushing())
        val raw = read.invoke(api) as String
        return checkNotNull(decode.invoke(gson, raw, config))
    }
    fun serialize(value: Any) = encode.invoke(gson, value) as String
    fun picture(value: Any) = bitmap.invoke(value) as? Bitmap
    private val subjectLoader by lazy {
        runCatching {
            api.javaClass.getMethod("loadHistoryTemplateSubjectCompat", info) to
                info.getMethod("setSubjectBitmap", Bitmap::class.java)
        }.getOrNull()
    }

    fun deserialize(raw: String, lock: Boolean, preview: Boolean): Any {
        val value = checkNotNull(decode.invoke(gson, raw, info))
        if (resource.invoke(value) != "image") throw StaticOnly()
        setRole.invoke(value, if (lock) lockRole else homeRole)
        if (preview) {
            load.invoke(api, value, false)
            check(picture(value)?.isRecycled == false)
            if (lock) subjectLoader?.let { (compose, set) ->
                runCatching { compose.invoke(api, value)?.let { set.invoke(value, it) } }
                    .onFailure { report("Optional subject preview", it) }
            }
        }
        return value
    }

    // A dynamic wallpaper is normal during a layout pass. Do not construct
    // exceptions or materialize a pair just to decide selector visibility.
    private inline fun <T : Any> withStaticPapers(current: Any, read: (Any, Any, Int) -> T): T? {
        val home = getHome.invoke(current)
        val lockInfo = lockPaper.invoke(getLock.invoke(current)) ?: return null
        val homeInfo = homePaper.invoke(home) ?: return null
        if (!staticPair(resource.invoke(lockInfo) as? String, resource.invoke(homeInfo) as? String, false))
            return null
        return read(lockInfo, homeInfo, follow.invoke(home) as Int)
    }

    fun papers(current: Any): Papers = withStaticPapers(current, ::Papers) ?: throw StaticOnly()

    private fun replace(current: Any, papers: Papers) {
        val home = getHome.invoke(current)
        setLock.invoke(getLock.invoke(current), papers.lock)
        setHome.invoke(home, papers.home)
        setFollow.invoke(home, papers.follow)
    }

    // Same color sampling and wallpaper pipeline used by SettingsTemplatesProviderManager.
    // Must be off the UI thread. Never replay a historical clock or widget configuration.
    fun reapply(current: Any, papers: Papers) {
        val lock = getLock.invoke(current)
        val face = clock.invoke(lock)
        val sign = signature.invoke(lock)
        val color = pick.invoke(controller, face?.let { templateId.invoke(it) },
            face?.let { style.invoke(it) }, sign?.let { alignment.invoke(it) })
        ensure.invoke(theme)
        apply.invoke(api, papers.lock, papers.home, checkNotNull(color))
    }

    fun publish(current: Any, papers: Papers) {
        check(!isFlushing())
        replace(current, papers)
        save.invoke(api, current, "LiquidTabWallpaper", false, true)
        val stored = papers(readCurrent())
        check(source.invoke(stored.lock) == source.invoke(papers.lock) &&
            source.invoke(stored.home) == source.invoke(papers.home))
    }

    private val source = info.getMethod("getSource")
    val activity = type("EditorActivity")
    private val themeLaunch by lazy { activity.getMethod("callingFromTheme") }
    fun fromPersonalization(owner: Activity): Boolean =
        themeLaunch.invoke(owner) == true ||
            owner.launchedFromPackage == io.github.offlineglass.config.WallpaperSwitches.THEME
    // The background service needs neither fragment discovery nor the editor view model.
    private val views by lazy { EditorViews() }
    private inner class EditorViews {
        val fragment = type("edit.EditFragment")
        val arguments = fragment.getMethod("getArguments")
        private val baseView = type("edit.base.BaseTemplateView")
        private val homeView = type("edit.base.HomeTemplateView")
        private fun viewField(role: Class<*>) = checkNotNull(uniqueRole(fragment.declaredFields.asList()) {
            !Modifier.isStatic(it.modifiers) && it.type == role
        }).apply { isAccessible = true }
        val lockField = viewField(baseView)
        val homeField = viewField(homeView)
        val navigation = activity.getMethod("getCurrentNavigationActionListener")
        val template = baseView.getMethod("getTemplateConfig")
        val position = baseView.getMethod("saveWallpaperPositionInfoBeforeConfigChange")
        val homeDraft = homeView.getMethod("applyTemplateInfo")
        val viewModels = companion("viewmodel.EditFragmentViewModel")
        val model = viewModels.javaClass.getMethod("getViewModel", fragment)
        val homeControls = model.returnType.getMethod("initHomeButtonStatus", config, Boolean::class.javaPrimitiveType)
        val lockControls = model.returnType.getMethod("reloadTemplateConfigForWallpaperFilter", config,
            Boolean::class.javaPrimitiveType)
        val bindLock = baseView.getMethod("loadTemplate", config, Boolean::class.javaPrimitiveType)
        val bindHome = homeView.getMethod("loadTemplate", config)
    }

    fun binding(owner: Activity, previous: Binding? = null): Binding? = with(views) {
        val page = navigation.invoke(owner)?.takeIf(fragment::isInstance) ?: return null
        val lock = lockField.get(page) as? View ?: return null
        val home = homeField.get(page) as? View ?: return null
        val current = template.invoke(lock) ?: return null
        if (template.invoke(home) !== current || !lock.isAttachedToWindow || !home.isAttachedToWindow ||
            lock.rootView !== owner.window.decorView || home.rootView !== lock.rootView) return null
        val source = (arguments.invoke(page) as? android.os.Bundle)?.getLong("argTemplateSource", -2L) ?: -2L
        if (previous != null && previous.owns(page, lock, home, current, source)) previous
        else Binding(page, lock, home, current, source)
    }

    inner class Binding(private val page: Any, private val lock: View, private val home: View,
                        private val current: Any, val source: Long) {
        private val anchors = arrayOf(page, lock, home, current)
        fun owns(page: Any, lock: View, home: View, current: Any, source: Long) =
            this.source == source && this.page === page && this.lock === lock &&
                this.home === home && this.current === current
        fun static() = withStaticPapers(current) { _, _, _ -> true } == true
        fun matches(fresh: Binding?) = this === fresh || (fresh != null && source == fresh.source &&
            sameBinding(anchors, fresh.anchors))
        fun capture(): Papers {
            papers(current)
            views.position.invoke(lock)
            views.position.invoke(home)
            // Xiaomi keeps follow/blur in the view model until it prepares the draft.
            // This copies those values into HomeConfig without entering the Apply transaction.
            views.homeDraft.invoke(home)
            return papers(current)
        }
        private fun show(pair: Papers) = with(views) {
            val state = checkNotNull(model.invoke(viewModels, page))
            replace(current, pair)
            // onlySet=true updates existing observers without generating another edit.
            homeControls.invoke(state, current, true)
            lockControls.invoke(state, current, true)
            bindLock.invoke(lock, current, true)
            bindHome.invoke(home, current)
        }
        fun preview(old: Papers, next: Papers) {
            val now = papers(current)
            check(now.lock === old.lock && now.home === old.home)
            try { show(next) } catch (error: Throwable) {
                runCatching { show(old) }
                throw error
            }
        }
    }
}
