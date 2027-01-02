package io.github.offlineglass.hook.adapters.qqmusic

import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Cache the native read contract, never the selected item or the cell controller. */
internal object QqMusicSelection {
    private class Access(val item: Method?, val selected: Method?)
    private val readers = object : ClassValue<Access>() {
        override fun computeValue(type: Class<*>): Access {
            fun read(name: String, vararg parameters: Class<*>) = runCatching {
                type.getMethod(name, *parameters).takeIf {
                    !Modifier.isStatic(it.modifiers) && !it.returnType.isPrimitive
                }
            }.getOrNull()
            val item = read("getItem", Integer.TYPE)
            val selected = read("getSelectedItem")?.takeIf { it.returnType === item?.returnType }
            return Access(item, selected)
        }
    }

    fun item(source: Any, key: Int): Any? = runCatching {
        readers.get(source.javaClass).item?.invoke(source, key)
    }.getOrNull()

    fun <T> index(source: Any, cells: List<T>, key: (T) -> Int?): Int? = runCatching {
        val access = readers.get(source.javaClass)
        val item = access.item ?: return null
        val selected = access.selected?.invoke(source) ?: return null
        var match: Int? = null
        for (index in cells.indices) {
            val id = key(cells[index]) ?: return null
            if (item.invoke(source, id) === selected) {
                if (match != null) return null
                match = index
            }
        }
        match
    }.getOrNull()
}
