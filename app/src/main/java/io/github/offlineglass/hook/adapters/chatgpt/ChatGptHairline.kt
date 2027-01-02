@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package io.github.offlineglass.hook.adapters.chatgpt

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RuntimeShader
import io.github.neoruaa.glasmio.glass.render.optics.NativeControlUniformRoundedField

/**
 * Settings uses an exterior Glasmio hairline. The native Compose layer records
 * exactly its own size, so put the same directional band inside its face.
 * Reuse the library's continuous field without changing process-wide shaders.
 */
internal class ChatGptHairline {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shader = runCatching {
        RuntimeShader(NativeControlUniformRoundedField + """
            uniform float rimDensity;
            half4 main(float2 p) {
                float3 f = glassField(p, 0.0);
                float aa = max(abs(f.y) + abs(f.z), 0.0001);
                float width = mix(0.25, 0.48, clamp(abs(f.y), 0.0, 1.0)) * rimDensity;
                float outer = clamp(0.5 - f.x / aa, 0.0, 1.0);
                float inner = clamp(0.5 - (f.x + width) / aa, 0.0, 1.0);
                return half4(0.0, 0.0, 0.0, (outer - inner) / max(outer, 0.000001));
            }
        """)
    }.getOrNull()

    fun resize(w: Float, h: Float, radius: Float, density: Float) {
        val rim = shader
        rim?.setFloatUniform("size", w, h)
        rim?.setFloatUniform("cornerRadii", radius, radius, radius, radius)
        rim?.setFloatUniform("rimDensity", density)
        paint.shader = rim
        // Bound the shader to a narrow strip. The actual coverage comes from
        // the distance field, including the transitions into straight edges.
        paint.strokeWidth = if (rim != null) 5f * density else .60f * density
    }

    fun draw(canvas: Canvas, contour: Path, dark: Boolean): String {
        paint.alpha = if (dark) 78 else 70
        canvas.drawPath(contour, paint)
        return if (shader != null) "glasmio angular-inset" else "glasmio uniform-inset"
    }
}
