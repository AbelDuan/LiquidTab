package io.github.offlineglass.hook.adapters.reddit;

import java.lang.reflect.*;
import java.util.*;

/** Animatable -> AnimationState (value, two frame timestamps, running flag).
 * The current APK uses this same state for native bar placement and alpha.
 * Handles are instance-bound and never reused across BottomNavScreen rebuilds.
 */
public final class RedditExpansion {
    private final Object state;
    private final Method getter;
    private RedditExpansion(Object state, Method getter) { this.state=state;this.getter=getter; }
    public float value() throws ReflectiveOperationException {
        Object raw=getter.invoke(state);
        if(!(raw instanceof Float))throw new IllegalStateException("native expansion is not Float");
        float f=(Float)raw;
        if(!Float.isFinite(f) || f<0 || f>1)throw new IllegalStateException("native expansion outside [0,1]");
        return f;
    }
    public static RedditExpansion stateIn(Object animator) throws ReflectiveOperationException {
        List<RedditExpansion> found=new ArrayList<>();
        for(Field field:animator.getClass().getFields()) {
            if(Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive())continue;
            Object value=field.get(animator);
            if(value==null)continue;
            Field[] fields=value.getClass().getFields();
            long timestamps=Arrays.stream(fields).filter(f->!Modifier.isStatic(f.getModifiers()) && f.getType()==long.class).count();
            long running=Arrays.stream(fields).filter(f->!Modifier.isStatic(f.getModifiers()) && f.getType()==boolean.class).count();
            if(timestamps!=2 || running!=1)continue;
            Method getter=RedditReflection.method(value.getClass(),m->m.getName().equals("getValue") && m.getParameterCount()==0);
            if(getter==null)continue;
            RedditExpansion result=new RedditExpansion(value,getter);
            result.value();found.add(result);
        }
        return found.size()==1?found.get(0):null;
    }
    private static boolean composeAnimation(Object value) {
        return value != null && value.getClass().getName().startsWith("androidx.compose.animation.core.");
    }

    // During a tab transition Reddit freezes the animator and queues the latest
    // requested fraction. Both references may be erased to Object. Check live
    // values too: the same merged holder class also stores unrelated flows.
    private static Object animationInController(Object controller) throws IllegalAccessException {
        Field[] fields = controller.getClass().getDeclaredFields();
        if (fields.length > 12) return null;
        Field animator = null, pending = null;
        int flags = 0;
        for (Field field : fields) {
            int modifiers = field.getModifiers();
            if (Modifier.isStatic(modifiers)) continue;
            if (field.getType().isPrimitive()) {
                if (field.getType() == boolean.class && !Modifier.isFinal(modifiers)) flags++;
                continue;
            }
            if (Modifier.isFinal(modifiers)) {
                if (animator != null) return null;
                animator = field;
            } else {
                if (pending != null || !field.getType().isAssignableFrom(Float.class)) return null;
                pending = field;
            }
        }
        if (flags != 1 || pending == null || animator == null) return null;
        animator.setAccessible(true);
        Object value = animator.get(controller);
        if (!composeAnimation(value)) return null;
        pending.setAccessible(true);
        Object queued = pending.get(controller);
        return queued == null || queued instanceof Float ? value : null;
    }

    public static RedditExpansion bind(Object screen) throws ReflectiveOperationException {
        Field[] fields = screen.getClass().getDeclaredFields();
        if (fields.length > 192) return null;
        RedditExpansion match = null;
        for (Field field : fields) {
            int modifiers = field.getModifiers();
            if (Modifier.isStatic(modifiers) || !Modifier.isFinal(modifiers) || field.getType().isPrimitive()) continue;
            field.setAccessible(true);
            Object value = field.get(screen);
            if (value == null) continue;
            Object animator = composeAnimation(value) ? value : animationInController(value);
            if (animator == null) continue;
            RedditExpansion candidate = stateIn(animator);
            if (candidate == null) continue;
            if (match != null && match.state != candidate.state) return null;
            match = candidate;
        }
        return match;
    }
}
