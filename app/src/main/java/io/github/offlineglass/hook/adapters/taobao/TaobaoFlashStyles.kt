package io.github.offlineglass.hook.adapters.taobao

import java.security.MessageDigest
import java.util.Locale

/** Only change the flash home stylesheet. Never synthesize a coupon click or replace
 * a new program with an older one. WLM string lengths and offsets stay identical. */
internal object TaobaoFlashStyles {
    private const val ORIGINAL = "ea7db7703e4a9d1c8747acdf7ed785788349fc7a619dd7bd42ad956a38700c83"
    private const val LOOKUP = "getLocalResourceURL"
    private const val CSS = "style_main.wcm"
    private val marker = ".urgeBarContainer-".toByteArray()
    private val rule = Regex("""\.([A-Za-z]+)-[\w-]{1,64}\{([^{}]{1,700})}""")
    private val bottom = Regex("""(?<![-\w])bottom:([0-9.]+(?:rem|px)?)(?=;|$)""")
    private fun hash(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
        .joinToString("") { "%02x".format(it) }

    fun candidate(data: ByteArray): Boolean {
        if (data.size !in 1024..12_582_912) return false
        for (i in 0..data.size - marker.size) {
            if (data[i] != marker[0] || data[i + 1] != marker[1]) continue
            var j = 2
            while (j < marker.size && data[i+j] == marker[j]) j++
            if (j == marker.size) return true
        }
        return false
    }

    fun decorate(bytes: ByteArray, reserveVw: Float): ByteArray? {
        if (reserveVw !in 1f..60f || bytes.size !in 1024..12_582_912) return null
        val binary = String(bytes, 0, 4, Charsets.US_ASCII) == "wlmn"
        if (binary) {
            val length = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(8)
            if (length != bytes.size) return null
            // This one verified pair has a precompiled style sheet which wins over inline CSS.
            if (hash(bytes) == ORIGINAL) {
                val paired = TaobaoFlashSource12620.read()
                if (hash(paired) != TaobaoFlashSource12620.HASH) return null
                return decorate(paired, reserveVw)
            }
        }
        val text = bytes.toString(Charsets.ISO_8859_1)
        if ("TBTakeout/et-home/" !in text || "__redpacketFloatbarVisible" !in text) return null
        val anchor = Regex("""\.urgeBarContainer-[\w-]{1,64}\{""").findAll(text)
            .singleOrNull()?.range?.first ?: return null
        val end = text.indexOf('}', text.indexOf(".floatBtnCarts-", anchor).takeIf { it > anchor } ?: return null)
        if (end !in anchor+128..anchor+131072) return null
        val css = text.substring(anchor, end+1)
        if (css.any { it !in ' '..'~' } || css.contains("!important;/*lt*/")) return null
        val reserve = String.format(Locale.US, "%.2fvw", reserveVw)
        val seen = HashSet<String>()
        var ambiguous = false
        val changed = rule.replace(css) { match ->
            val role = match.groupValues[1]
            val style = match.groupValues[2]
            if ("position:fixed" !in style) return@replace match.value
            val normalized = when (role) {
                "bottomSpace" -> if ("safe-area-inset-bottom" in style && "bottom:0;" in style)
                    "display:none!important;/*lt*/" else return@replace match.value
                "urgeBarContainer", "strengthUrgeNewUserCouponContainer", "container" -> {
                    if ("width:100%" !in style || "left:0;" !in style || !bottom.containsMatchIn(style))
                        return@replace match.value
                    if (role == "container") {
                        val after = css.substring(match.range.last+1, minOf(css.length, match.range.last+300))
                        if (!after.startsWith(".icon-") || ".descContainer-" !in after) return@replace match.value
                    }
                    bottom.replace(style, "bottom:$reserve!important").replace("right:0;", "")
                }
                "fluttering", "flutteringCloseBtn" -> bottom.replace(style) {
                    "bottom:calc(${it.groupValues[1]} + $reserve)!important"
                }
                "floatBtnCarts" -> if ("right:" in style && !bottom.containsMatchIn(style))
                    "$style;bottom:$reserve!important" else return@replace match.value
                else -> return@replace match.value
            }
            if (!seen.add(role)) ambiguous = true
            match.value.substringBefore('{') + "{" + normalized + "}"
        }
        if (ambiguous || "urgeBarContainer" !in seen || "bottomSpace" !in seen) return null
        val lookup = text.indexOf(LOOKUP)
        if (lookup <= 0 || lookup != text.lastIndexOf(LOOKUP)) return null
        val sheet = text.indexOf(CSS, lookup)
        if (sheet !in lookup+LOOKUP.length..lookup+512) return null
        val result = if (binary) {
            if (!text.startsWith("&$LOOKUP\u001c$CSS\u0006rel\u0014stylesheet", lookup-1)) return null
            // Keep each atom inside its original byte budget. Shrink only CSS numbers.
            val compact = changed.replace(Regex("""([ :,(])0\.(?=\d)"""), "$1.")
            if (compact.length > css.length) return null
            text.replaceRange(anchor, end+1, compact.padEnd(css.length)).replace(LOOKUP, "_ltNoResourceLookup")
        } else {
            if (text.getOrNull(lookup-1) != '.' || "stylesheet" !in
                text.substring(sheet, minOf(sheet+350, text.length))) return null
            text.replaceRange(anchor, end+1, changed).replace(".$LOOKUP", ".$LOOKUP&&false")
        }
        return result.toByteArray(Charsets.ISO_8859_1)
    }
}
