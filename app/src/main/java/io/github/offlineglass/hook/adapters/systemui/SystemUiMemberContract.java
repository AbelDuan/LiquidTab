package io.github.offlineglass.hook.adapters.systemui;

import java.lang.reflect.Method;
import java.util.IdentityHashMap;

/** Semantic boundary plus assignable types; internal widget subtype names are irrelevant. */
public final class SystemUiMemberContract {
    private SystemUiMemberContract() {}

    // View and RenderNode each expose hundreds of members. Reuse the platform's
    // reflection copies only during one binding pass, never across plugin loads.
    private static final ThreadLocal<IdentityHashMap<Class<?>, Method[]>> binding = new ThreadLocal<>();

    static void duringBinding(Runnable action) {
        if (binding.get() != null) {
            action.run();
            return;
        }
        binding.set(new IdentityHashMap<>());
        try {
            action.run();
        } finally {
            binding.remove();
        }
    }

    private static Method[] methods(Class<?> owner) {
        IdentityHashMap<Class<?>, Method[]> pass = binding.get();
        if (pass == null) return owner.getDeclaredMethods();
        Method[] result = pass.get(owner);
        if (result == null) {
            result = owner.getDeclaredMethods();
            pass.put(owner, result);
        }
        return result;
    }
    /** The listener may be moved or stripped of InnerClasses metadata by the OEM. */
    public static Class<?> artworkListener(Class<?> manager, Class<?> drawable) {
        Method add = unique(manager, "addArtListener", void.class, Object.class);
        Class<?> listener = add.getParameterTypes()[0];
        if (!listener.isInterface()) throw new IllegalStateException("Invalid artwork listener");
        Method remove = unique(manager, "removeArtListener", void.class, listener);
        Method loaded = unique(listener, "onMediaDataLoaded", void.class, String.class, drawable);
        if (remove.getParameterTypes()[0] != listener || loaded.getParameterTypes()[1] != drawable
                || java.lang.reflect.Modifier.isStatic(add.getModifiers())
                || java.lang.reflect.Modifier.isStatic(remove.getModifiers())
                || java.lang.reflect.Modifier.isStatic(loaded.getModifiers()))
            throw new IllegalStateException("Mismatched artwork subscription");
        return listener;
    }

    public static Method unique(Class<?> owner, String semantic, Class<?> result, Class<?>... parameters) {
        Method found = null;
        for (Method method : methods(owner)) {
            if (!method.getName().equals(semantic) || !result.isAssignableFrom(method.getReturnType())) continue;
            Class<?>[] actual = method.getParameterTypes();
            if (actual.length != parameters.length) continue;
            boolean match = true;
            for (int i = 0; i < actual.length; i++) match &= parameters[i].isAssignableFrom(actual[i]);
            if (!match) continue;
            if (found != null) throw new IllegalStateException("Ambiguous semantic contract: " + semantic);
            found = method;
        }
        if (found == null) throw new IllegalStateException("Missing semantic contract: " + semantic);
        return found;
    }
}
