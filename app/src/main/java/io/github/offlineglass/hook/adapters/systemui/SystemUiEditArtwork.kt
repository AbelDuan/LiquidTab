package io.github.offlineglass.hook.adapters.systemui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AnimatedVectorDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import io.github.offlineglass.config.ControlCenterBlueprint
import java.util.function.Supplier

internal data class SystemUiEditChip(val color: Int, val label: String, val detail: String, val active: Boolean)

/** Optional snapshots for off-screen tiles. Never attach a tile or retain its
 * state, callbacks, service or live drawable beyond the native edit interval. */
internal class SystemUiEditArtwork(record: Class<*>) {
    private val tile = record.getMethod("getTile")
    private val query = record.getMethod("getTileInfo")
    private val state = tile.returnType.getMethod("getState")
    private val queryState = query.returnType.getMethod("getState").apply {
        require(returnType == state.returnType)
    }
    private val label = state.returnType.getField("label").apply { require(type == CharSequence::class.java) }
    private val icon = state.returnType.getField("icon")
    private val supplier = runCatching { state.returnType.getField("iconSupplier") }.getOrNull()
    private val drawable = icon.type.getMethod("getDrawable", Context::class.java).apply {
        require(Drawable::class.java.isAssignableFrom(returnType))
    }
    private val status by lazy(LazyThreadSafetyMode.NONE) {
        runCatching { state.returnType.getField("state").takeIf { it.type == Int::class.javaPrimitiveType } }.getOrNull()
    }
    private val secondary by lazy(LazyThreadSafetyMode.NONE) {
        runCatching { state.returnType.getField("secondaryLabel").takeIf { it.type == CharSequence::class.java } }.getOrNull()
    }
    private val colors by lazy(LazyThreadSafetyMode.NONE) {
        record.classLoader?.let { SystemUiStackArtwork.Colors(it, state.returnType) }
    }

    /** One read per member on entry. No icon suppliers, tile callbacks or view bindings. */
    fun readChips(context: Context, app: Context, records: Map<String, Any>): Map<String, SystemUiEditChip> {
        if (records.size !in 1..(SystemUiEditorPage.MAX_ADDED + 2)) return emptyMap()
        val field = status ?: return emptyMap()
        val palette by lazy(LazyThreadSafetyMode.NONE) { colors?.Reader(context, app) }
        val chips = LinkedHashMap<String, SystemUiEditChip>(records.size)
        for ((key, record) in records) {
            runCatching {
                // QSRecord can carry both a live tile and an older customization query.
                val raw = tile.invoke(record)?.let { state.invoke(it) }
                    ?: query.invoke(record)?.let { queryState.invoke(it) } ?: return@runCatching
                val value = field.getInt(raw)
                if (value !in 0..2) return@runCatching
                val title = label.get(raw)?.toString()?.take(200).orEmpty()
                val detail = secondary?.get(raw)?.toString()?.take(200)?.takeIf { it.isNotBlank() }
                    ?: when (value) { 2 -> "已开启"; 1 -> "已关闭"; else -> "不可用" }
                val active = value == 2
                val color = if (active) {
                    runCatching { palette?.activeColor(key, raw) }.getOrNull() ?: 0xff3383f5.toInt()
                } else 0x38ffffff
                chips[key] = SystemUiEditChip(color, title, detail, active)
            }
        }
        return chips
    }

    fun read(context: Context, record: Any): ControlCenterBlueprint.TileIcon? {
        val value = query.invoke(record)?.let { queryState.invoke(it) }
            ?: tile.invoke(record)?.let { state.invoke(it) } ?: return null
        val title = label.get(value)?.toString()?.take(200).orEmpty()
        val image = runCatching {
            val source = (supplier?.get(value) as? Supplier<*>)?.get() ?: icon.get(value)
            val original = source?.let { drawable.invoke(it, context) as? Drawable }
            original?.constantState?.newDrawable(context.resources)?.mutate()
        }.getOrNull()
        val bitmap = image?.let { glyph ->
            runCatching {
                Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).also {
                    glyph.setBounds(0, 0, it.width, it.height)
                    glyph.draw(Canvas(it))
                }
            }.getOrNull()
        }
        return ControlCenterBlueprint.TileIcon(title, null, bitmap, image is AnimatedVectorDrawable,
            image is BitmapDrawable)
    }
}
