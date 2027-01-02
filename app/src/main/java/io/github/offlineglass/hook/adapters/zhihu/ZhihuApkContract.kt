package io.github.offlineglass.hook.adapters.zhihu

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.CRC32

/** Discover both interface edges and the native completion in one pass.
 * The cache only selects DEX files. It never supplies executable names. */
internal object ZhihuApkContract {
    private const val LAUNCH = "Lcom/zhihu/android/ad/LaunchAdInterface;"
    private const val REQUEST = "Lcom/zhihu/android/launch/api/call/LaunchApi;"
    private val dexName = Regex("classes[0-9]*\\.dex")
    data class Index(val launch: List<String>, val requests: List<String>, val completion: String?)

    fun implementors(paths: List<String>, contract: String): List<String> =
        scan(paths, null, null, contract).launch

    fun scan(paths: List<String>, owner: Class<*>?, cache: File?): Index =
        scan(paths, owner, cache, LAUNCH)

    private data class Entry(val zip: ZipFile, val entry: ZipEntry)

    private fun scan(paths: List<String>, owner: Class<*>?, cache: File?, launchApi: String): Index {
        val descriptor = owner?.let { "L" + it.name.replace('.', '/') + ";" }
        val opened = ArrayList<ZipFile>()
        val dex = ArrayList<Entry>()
        val identity = StringBuilder("zhihu-dex-1|").append(descriptor)
        try {
            for (path in paths) {
                val file = File(path)
                identity.append('\n').append(path).append(':').append(file.length()).append(':').append(file.lastModified())
                val zip = ZipFile(file)
                opened.add(zip)
                var count = 0
                for (entry in zip.entries().asSequence()) {
                    if (!entry.name.startsWith("classes") || !dexName.matches(entry.name)) continue
                    require(++count <= 64 && entry.size in 112..100_000_000 && entry.crc >= 0)
                    identity.append('|').append(entry.name).append(':').append(entry.size).append(':').append(entry.crc)
                    dex.add(Entry(zip, entry))
                }
            }
            // Compare the entire base/split directory, including previously
            // irrelevant DEXes. A newly added second candidate must be seen.
            val stamp = identity.toString()
            val hint = cache?.let { readHint(it, stamp, dex.size) }
            val found = ArrayList<Int>()
            val launch = linkedSetOf<String>()
            val requests = linkedSetOf<String>()
            val matches = ArrayList<String>()
            val selected = hint ?: dex.indices.toList()
            val bytes = ByteArray(selected.maxOfOrNull { dex[it].entry.size.toInt() } ?: 0)
            for (index in selected) {
                val (zip, entry) = dex[index]
                val size = entry.size.toInt()
                DataInputStream(zip.getInputStream(entry)).use { it.readFully(bytes, 0, size) }
                val b = ByteBuffer.wrap(bytes, 0, size).order(ByteOrder.LITTLE_ENDIAN)
                require(b.getInt(0) == 0x0a786564)
                val a = typeId(b, launchApi)
                val r = typeId(b, REQUEST)
                val o = if (descriptor != null) typeId(b, descriptor) else -1
                if (a < 0 && r < 0 && o < 0) continue
                var relevant = false
                val count = b.getInt(96)
                require(count in 0..200_000)
                val definitions = b.getInt(100)
                for (i in 0 until count) {
                    val at = definitions + i * 32
                    val type = b.getInt(at)
                    if (o >= 0 && type == o) {
                        relevant = true
                        completions(b, at, matches)
                    }
                    val interfaces = b.getInt(at + 12)
                    if (interfaces == 0) continue
                    val n = b.getInt(interfaces)
                    require(n in 0..1024)
                    for (j in 0 until n) {
                        val id = b.getShort(interfaces + 4 + j * 2).toInt() and 65535
                        if (id != a && id != r) continue
                        relevant = true
                        val name = descriptorAt(b, type).removePrefix("L").removeSuffix(";").replace('/', '.')
                        if (id == a) launch.add(name)
                        if (id == r) requests.add(name)
                    }
                }
                if (relevant) found.add(index)
            }
            if (hint == null && cache != null) writeHint(cache, stamp, found)
            return Index(launch.toList(), requests.toList(), matches.distinct().singleOrNull())
        } finally {
            opened.forEach { runCatching { it.close() } }
        }
    }

    private fun descriptorAt(b: ByteBuffer, type: Int): String {
        val str = b.getInt(b.getInt(68) + type * 4)
        var offset = b.getInt(b.getInt(60) + str * 4)
        while (b.get(offset++).toInt() and 128 != 0) { }
        val start = offset
        while (b.get(offset).toInt() != 0) offset++
        return String(b.array(), start, offset - start, Charsets.UTF_8)
    }

    // Standard DEX type_ids are ordered by descriptor. Resolve each target
    // once and use integer comparisons inside the class/interface loops.
    private fun typeId(b: ByteBuffer, descriptor: String): Int {
        val count = b.getInt(64)
        require(count in 0..65536)
        if (count <= 32) return (0 until count).firstOrNull { descriptorAt(b, it) == descriptor } ?: -1
        var lo = 0
        var hi = count - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val c = descriptorAt(b, mid).compareTo(descriptor)
            if (c == 0) return mid
            if (c < 0) lo = mid + 1 else hi = mid - 1
        }
        return -1
    }

    private fun readHint(file: File, stamp: String, count: Int): List<Int>? = runCatching {
        if (!file.isFile || file.length() !in 1..131072) return null
        DataInputStream(file.inputStream().buffered()).use { input ->
            if (input.readUTF() != stamp) return null
            val n = input.readInt()
            if (n !in 0..count) return null
            val ids = List(n) { input.readInt().also { require(it in 0 until count) } }
            if (ids != ids.distinct().sorted() || input.readLong() != checksum(stamp, ids) ||
                input.read() != -1) return null
            ids
        }
    }.getOrNull()

    private fun checksum(stamp: String, ids: List<Int>) = CRC32().apply {
        update(stamp.toByteArray())
        update(ids.joinToString(",").toByteArray())
    }.value

    private fun writeHint(file: File, stamp: String, ids: List<Int>) {
        runCatching {
            val tmp = File.createTempFile("lt-zhihu-", ".tmp", file.parentFile)
            try {
                DataOutputStream(tmp.outputStream().buffered()).use { out ->
                    out.writeUTF(stamp)
                    out.writeInt(ids.size)
                    ids.forEach(out::writeInt)
                    out.writeLong(checksum(stamp, ids))
                }
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING)
            } finally {
                if (tmp.exists()) tmp.delete()
            }
        }
    }

    private fun completions(b: ByteBuffer, at: Int, matches: MutableList<String>) {
        fun u2(p: Int) = b.getShort(p).toInt() and 65535
        fun leb(cursor: IntArray): Int {
            var value = 0
            for (shift in 0..28 step 7) {
                val next = b.get(cursor[0]++).toInt() and 255
                value = value or ((next and 127) shl shift)
                if (next < 128) return value
            }
            error("Malformed DEX integer")
        }
        fun string(index: Int): String {
            val cursor = intArrayOf(b.getInt(b.getInt(60) + index * 4))
            leb(cursor)
            val start = cursor[0]
            var end = start
            while (b.get(end).toInt() != 0) end++
            return String(b.array(), start, end - start, Charsets.UTF_8)
        }
        val data = b.getInt(at + 24)
        if (data == 0) return
        val cursor = intArrayOf(data)
        val fields = leb(cursor) + leb(cursor)
        val direct = leb(cursor)
        val virtual = leb(cursor)
        require(fields in 0..4096 && direct in 0..4096 && virtual in 0..4096)
        repeat(fields) { leb(cursor); leb(cursor) }
        for (size in listOf(direct, virtual)) {
            var index = 0
            repeat(size) {
                index += leb(cursor)
                leb(cursor)
                val code = leb(cursor)
                val method = b.getInt(92) + index * 8
                val proto = b.getInt(76) + u2(method + 2) * 12
                if (code != 0 && b.getInt(proto + 8) == 0 &&
                    string(b.getInt(b.getInt(68) + b.getInt(proto + 4) * 4)) == "V") {
                    val units = b.getInt(code + 12)
                    require(units in 0..65536)
                    var p = 0
                    while (p < units) {
                        val ip = code + 16 + p * 2
                        val word = u2(ip)
                        val op = word and 255
                        val width = when {
                            word == 0x100 -> 4 + u2(ip + 2) * 2
                            word == 0x200 -> 2 + u2(ip + 2) * 4
                            word == 0x300 -> 4 + (u2(ip + 2) * b.getInt(ip + 4) + 1) / 2
                            op == 0x18 -> 5
                            op in 0xfa..0xfb -> 4
                            op in setOf(3,6,9,0x14,0x17,0x1b,0x24,0x25,0x26,0x2a,0x2b,0x2c,0xfc,0xfd) || op in 0x6e..0x72 || op in 0x74..0x78 -> 3
                            op in setOf(2,5,8,0x13,0x15,0x16,0x19,0x1a,0x1c,0x1f,0x20,0x22,0x23,0x29,0xfe,0xff) || op in 0x2d..0x3d || op in 0x44..0x6d || op in 0x90..0xaf || op in 0xd0..0xe2 -> 2
                            else -> 1
                        }
                        require(width in 1..(units - p))
                        if (op in 0x1a..0x1b && string(if (op == 0x1a) u2(ip + 2) else b.getInt(ip + 2)).startsWith("onPop, ")) {
                            matches += string(b.getInt(method + 4))
                            break
                        }
                        p += width
                    }
                }
            }
        }
    }
}
