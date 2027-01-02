package io.github.offlineglass.hook.adapters.mi_wallpaper

import android.app.Application
import android.app.WallpaperManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.Settings
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Only the editor process touches these files, on its serial background executor. Each pair
 * is immutable. A single atomic index publishes both modes after native Apply succeeds. */
internal class WallpaperStore(private val app: Application, private val api: EditorApi) {
    private val context = app.createDeviceProtectedStorageContext()
    private val root = File(context.noBackupFilesDir, "liquidtab-wallpapers").canonicalFile
    private val index = AtomicFile(File(root, "profiles.json"))
    private val name = Regex("pair-[0-9a-f-]{36}")
    private val manager = WallpaperManager.getInstance(app)
    private val auxiliary = listOf("subject", "cropSubject", "mask", "frontBack", "croppedFrontBack")
    private val sources = listOfNotNull(root, File(context.filesDir, "templates"), File(app.filesDir, "templates"),
        context.dataDir.parentFile?.name?.toIntOrNull()?.let { File("/data/system/theme_magic/users/" + it) }
    ).map { it.canonicalFile }

    fun ids() = WallpaperIds(manager.getWallpaperId(WallpaperManager.FLAG_SYSTEM),
        manager.getWallpaperId(WallpaperManager.FLAG_LOCK))

    fun isStatic(): Boolean {
        if (Settings.Secure.getInt(app.contentResolver, "aod_using_super_wallpaper", 0) != 0) return false
        return listOf(WallpaperManager.FLAG_SYSTEM, WallpaperManager.FLAG_LOCK).all {
            val info = manager.getWallpaperInfo(it)
            // HyperOS may split mWhich=3 into two SET_STATIC records on the first
            // separate apply. Its static lock then uses the pictorial renderer.
            val editorLock = it == WallpaperManager.FLAG_LOCK &&
                Settings.System.getString(app.contentResolver, "lock_wallpaper_provider_authority") ==
                    "com.android.thememanager.theme_lock_live_wallpaper" &&
                Settings.Secure.getString(app.contentResolver, "wallpaper_changed_2") == app.packageName
            staticService(info?.packageName, info?.serviceName, editorLock)
        }
    }

    private fun template() = JSONObject(checkNotNull(
        Settings.Secure.getString(app.contentResolver, "constant_template_editor_info")))

    private fun readFile(): JSONObject? {
        val bytes = try { index.readFully() } catch (_: java.io.FileNotFoundException) { return null }
        return JSONObject(String(bytes, Charsets.UTF_8))
    }

    private fun profile(obj: JSONObject) = Profiles(obj.getString("light"), obj.getString("dark"),
        Mode.valueOf(obj.getString("active")), WallpaperIds(obj.getInt("system"), obj.getInt("lock")),
        obj.getBoolean("enabled"), obj.optLong("stamp")).also {
            require(name.matches(it.light) && name.matches(it.dark))
        }

    private fun catalog(obj: JSONObject): WallpaperCatalog {
        require(obj.getInt("schema") == 2)
        fun row(data: JSONObject) = TemplateRow(data.getLong("id"), data.getLong("created"))
        fun entries(key: String) = obj.getJSONArray(key).let { array ->
            List(array.length()) { array.getJSONObject(it) }
        }
        val rows = TemplateRows(row(obj.getJSONObject("current")), entries("history").map(::row).toSet())
        val groups = entries("groups")
        val map = groups.associate { row(it) to profile(it) }
        check(map.size == groups.size)
        return WallpaperCatalog(rows, map)
    }

    private fun commit(value: WallpaperCatalog, orphan: JSONObject? = null) {
        fun row(key: TemplateRow) = JSONObject().put("id", key.id).put("created", key.created)
        val obj = JSONObject().put("schema", 2).put("current", row(value.rows.current))
            .put("history", org.json.JSONArray(value.rows.history.map(::row)))
            .put("groups", org.json.JSONArray(value.groups.map { (key, p) ->
                row(key).put("light", p.light).put("dark", p.dark).put("active", p.active.name)
                    .put("system", p.ids.system).put("lock", p.ids.lock)
                    .put("enabled", p.enabled).put("stamp", p.stamp)
            }))
        if (orphan != null) obj.put("unresolved", orphan)
        check(catalog(obj) == value)
        val stream = index.startWrite()
        try {
            stream.write(obj.toString().toByteArray(Charsets.UTF_8))
            index.finishWrite(stream)
        } catch (error: Throwable) {
            index.failWrite(stream)
            throw error
        }
    }

    private fun ownsTemplate(saved: Profiles, legacy: Boolean): Boolean {
        val current = template()
        val same = saved.stamp > 0 && current.optLong("updateTemplate") == saved.stamp
        fun path(slot: String): File? {
            val data = current.optJSONObject(slot)?.optJSONObject("wallpaperInfo") ?: return null
            if (data.optString("resourceType") != "image") return null
            return File(data.optString("source"))
        }
        val dir = path("lockscreenInfo")?.parentFile
        val pair = dir != null && dir.parentFile == root && name.matches(dir.name) &&
            (dir.name == saved[saved.active] || legacy && File(dir, "papers.json").isFile) &&
            path("lockscreenInfo") == File(dir, "lock") && path("homeInfo") == File(dir, "home")
        return same || pair
    }

    // Commit an archive handoff even if the new template has no pair yet.
    // Reading a preset must never implicitly adopt the previously used group.
    fun reconcile(): WallpaperCatalog? {
        val raw = readFile() ?: return null
        check(!api.isFlushing())
        val rows = api.rows()
        if (raw.has("schema")) {
            val old = catalog(raw)
            val next = old.refresh(rows)
            if (next != old) commit(next, raw.optJSONObject("unresolved"))
            return next
        }
        val old = profile(raw)
        val owner = old.ids.matches(ids()) || ownsTemplate(old, !raw.has("stamp"))
        if (!owner) return null
        val saved = if (!raw.has("stamp") && !old.enabled && ownsTemplate(old, true))
            old.copy(enabled = true) else old
        return WallpaperCatalog(rows, mapOf(rows.current to saved)).also { commit(it) }
    }

    fun forEditor(source: Long): Profiles? {
        val catalog = reconcile() ?: return null
        val key = catalog.rows.editor(source) ?: return null
        return catalog.groups[key]
    }

    fun profiles(): Profiles? = readFile()?.let { obj ->
        if (!obj.has("schema")) profile(obj) else catalog(obj).let { it.groups[it.rows.current] }
    }

    // A boot may temporarily expose invalid IDs or a different renderer.
    // Never persist an opt-out for this; only the explicit user action pauses.
    fun reconcileIds(): Pair<TemplateRow, Profiles>? {
        val catalog = reconcile() ?: return null
        val key = catalog.rows.current
        val saved = catalog.groups[key] ?: return null
        val now = ids()
        if (!saved.enabled || now.system <= 0) return null
        if (saved.ids.matches(now)) return key to saved
        val writers = listOf("wallpaper_changed_1", "wallpaper_changed_2").map {
            Settings.Secure.getString(app.contentResolver, it)
        }
        val ours = writers.all { it == app.packageName }
        if (!isStatic() || api.isFlushing()) return null
        // A native history selection has a fresh stamp. A restart may clear
        // the writer records, but the same two sources or stamp must survive.
        val same = ownsTemplate(saved, false)
        val owner = ours || (same && writers.all { it.isNullOrEmpty() || it == app.packageName })
        if (!canRebindIds(saved.enabled, false, owner, same, false, knownRow = true)) return null
        check(now.matches(ids()))
        return key to saved.copy(ids = now).also { write(it, key) }
    }

    fun write(state: Profiles, expected: TemplateRow) {
        val live = reconcile() ?: WallpaperCatalog(api.rows(), emptyMap())
        check(expected == live.rows.current)
        val raw = readFile()
        val orphan = if (raw?.has("schema") == false) raw else raw?.optJSONObject("unresolved")
        val saved = state.copy(stamp = template().optLong("updateTemplate"))
        commit(live.copy(groups = live.groups + (expected to saved)), orphan)
    }

    fun pause(source: Long) {
        val live = reconcile() ?: return
        val key = live.rows.editor(source) ?: return
        val saved = live.groups[key] ?: return
        commit(live.copy(groups = live.groups + (key to saved.copy(enabled = false))),
            readFile()?.optJSONObject("unresolved"))
    }

    private fun directory(id: String): File {
        require(name.matches(id))
        return File(root, id).also { require(it.canonicalFile == it) }
    }

    private fun local(path: String): File? {
        if (!path.startsWith('/')) return null
        val file = runCatching { File(path).canonicalFile }.getOrNull() ?: return null
        return file.takeIf { f -> sources.any { f.startsWith(it) } && f.isFile && f.length() > 0L }
    }

    private fun verify(file: File) {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, opts)
        check(opts.outWidth > 0 && opts.outHeight > 0)
    }

    fun stage(pair: Papers): String {
        val id = "pair-" + UUID.randomUUID()
        val dir = directory(id)
        check(dir.mkdirs())
        fun capture(info: Any, key: String): JSONObject {
            val data = JSONObject(api.serialize(info))
            check(data.getString("resourceType") == "image")
            val dest = File(dir, key)
            val source = local(data.optString("source"))
            if (source != null) {
                source.copyTo(dest)
            } else {
                // A freshly picked image can still live solely in the native preview.
                val bitmap = checkNotNull(api.picture(info))
                check(!bitmap.isRecycled)
                dest.outputStream().buffered().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            }
            verify(dest)
            data.put("source", dest.path)
            data.put("originResourcePath", dest.path)
            for (field in auxiliary) {
                val extra = local(data.optString(field))
                if (extra == null) data.remove(field)
                else {
                    // The editor chooses direct decoding vs. mask composition by filename.
                    val name = if (field == "subject" && !extra.name.endsWith("subject")) "subject_mask" else field
                    data.put(field, extra.copyTo(File(dir, key + "-" + name)).path)
                }
            }
            return data
        }
        val obj = JSONObject().put("lock", capture(pair.lock, "lock"))
            .put("home", capture(pair.home, "home")).put("follow", pair.follow)
        File(dir, "papers.json").writeText(obj.toString())
        return id
    }

    fun load(id: String, preview: Boolean): Papers {
        val dir = directory(id)
        val data = JSONObject(File(dir, "papers.json").readText())
        fun read(key: String): Any {
            val obj = data.getJSONObject(key)
            val image = File(dir, key)
            check(image.path == obj.getString("source") && image == image.canonicalFile)
            verify(image)
            return api.deserialize(obj.toString(), key == "lock", preview)
        }
        return Papers(read("lock"), read("home"), data.getInt("follow"))
    }

    // Never remove a source referenced by the native template, even while auto-follow is off.
    fun collect(inUse: Set<String> = emptySet()) {
        if (!root.isDirectory || api.isFlushing()) return
        val saved = readFile()?.let { raw ->
            val all = if (raw.has("schema")) catalog(raw).referenced() else emptySet()
            val orphan = if (raw.has("schema")) raw.optJSONObject("unresolved") else raw
            if (orphan == null) all else profile(orphan).let { all + it.light + it.dark }
        }.orEmpty()
        val current = api.serialize(api.readCurrent())
        for (dir in root.listFiles().orEmpty()) {
            if (!name.matches(dir.name) || dir.name in inUse || dir != dir.canonicalFile || !dir.isDirectory ||
                dir.name in saved || current.contains(dir.name)) continue
            dir.listFiles()?.forEach { if (it.isFile && it.canonicalFile.parentFile == dir) it.delete() }
            dir.delete()
        }
    }
}
