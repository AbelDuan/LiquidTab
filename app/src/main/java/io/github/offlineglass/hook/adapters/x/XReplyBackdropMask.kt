package io.github.offlineglass.hook.adapters.x

import android.content.Context
import io.github.offlineglass.hook.compat.XC_MethodHook
import io.github.offlineglass.hook.compat.XposedBridge

/** The outer hazeAlpha footer is distinct from the capsule's Haze material. */
internal object XReplyBackdropMask {
    var removed=0L
        private set
    fun install(context: Context,bindings: XBindingResolver.Bindings) {
        val scope=requireNotNull(bindings.methods["replyMaskScope"])
        val factory=requireNotNull(bindings.methods["replyMaskFactory"])
        val stateType=factory.parameterTypes[1]
        val stateIndex=scope.parameterTypes.indices.single { it.let { index -> scope.parameterTypes[index]==stateType } }
        val params=factory.parameterTypes
        val composer=params.indexOfFirst { it.name=="androidx.compose.runtime.Composer" }
        require(composer in 8..14 && params.size-composer in 3..5 && factory.returnType==params[0] &&
            params[composer-1].name=="kotlin.jvm.functions.Function1" &&
            params.drop(composer+1).all { it==Int::class.javaPrimitiveType })
        val effectIndex=composer-1
        data class Frame(val parameter: XC_MethodHook.MethodHookParam,val state: Any?)
        val owner=bindings.methods["replyMaskOwner"]
        val ownerStates=ThreadLocal.withInitial { ArrayDeque<Frame>() }
        if(owner!=null) {
            val ownerStateIndex=owner.parameterTypes.indices.single { owner.parameterTypes[it]==stateType }
            hook(owner,object: XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    ownerStates.get()?.addLast(Frame(p,p.args[ownerStateIndex]))
                }
                override fun afterHookedMethod(p: MethodHookParam) {
                    val frames=ownerStates.get() ?: return
                    if(frames.lastOrNull()?.parameter===p) frames.removeLast()
                }
            })
        }
        val stack=ThreadLocal.withInitial { ArrayDeque<Frame>() }
        hook(scope,object: XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) {
                val state=p.args[stateIndex] ?: return
                if(owner!=null && ownerStates.get()?.lastOrNull()?.state!==state) return
                stack.get()?.addLast(Frame(p,state))
            }
            override fun afterHookedMethod(p: MethodHookParam) {
                val frames=stack.get() ?: return
                if(frames.lastOrNull()?.parameter===p) frames.removeLast()
            }
        })
        hook(factory,object: XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) {
                val frame=stack.get()?.lastOrNull() ?: return
                if(frame.state==null || p.args[1]!==frame.state) return
                // Exact outer-mask call shape. Nested capsule/autocomplete calls
                // use explicit blur/noise values and must keep their Haze sources.
                val noise=p.args[6]
                if(p.args[4]!=0f || p.args[5]!=false || (noise!=0f && noise!=.05f) || p.args[effectIndex]==null) return
                val config=XReplyComposerGlass.snapshot(context)
                if(!config.enabled || !config.backdropCapture) return
                p.setResult(p.args[0])
                removed++
            }
        })
    }
    private fun hook(method: java.lang.reflect.Method,callback: XC_MethodHook) {
        XposedBridge::class.java.getMethod("hookMethod",java.lang.reflect.Member::class.java,XC_MethodHook::class.java)
            .invoke(null,method,callback)
    }
}
