package net.coreprotect.fabric.testsupport;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import net.coreprotect.fabric.CoreProtectFabric;
import net.minecraft.registry.RegistryWrapper;

/**
 * Shared plumbing for the unit tests.
 *
 * <p>The tests run under Fabric Loader JUnit (still no client and no dedicated server): Loader
 * applies the access wideners vanilla registry code depends on, and
 * {@code Bootstrap.initialize()} then registers the vanilla content headless.
 *
 * <p>A few tests reach into package-private/private helpers ({@code likeEscape}, {@code initSchema},
 * ...). Those are the contracts that carry the bug fixes this suite guards, so they are exercised
 * directly instead of through a server that cannot be started in a test.
 */
public final class TestSupport {

    private static Boolean bootstrapped;
    private static RegistryWrapper.WrapperLookup lookup;

    private TestSupport() {
    }

    /** Initialises the vanilla registries; the first call takes a moment, later calls are free. */
    public static synchronized void bootstrap() {
        if (Boolean.TRUE.equals(bootstrapped)) return;
        try {
            // Bootstrap.initialize() only registers the content; the game version it reads on the
            // way (e.g. from SaveVersion) is normally set by the launcher before it. In dev the
            // jar carries no /version.json, so createGameVersion() falls back to a development
            // version - which is exactly what a unit test wants.
            net.minecraft.SharedConstants.createGameVersion();
            net.minecraft.Bootstrap.initialize();
            bootstrapped = Boolean.TRUE;
        } catch (Throwable t) {
            throw new IllegalStateException("The Minecraft registries could not be initialised", t);
        }
    }

    /** The wrapper lookup {@code ItemStackCodec} needs; built once because it is expensive. */
    public static synchronized RegistryWrapper.WrapperLookup registries() {
        bootstrap();
        if (lookup == null) {
            lookup = net.minecraft.registry.BuiltinRegistries.createWrapperLookup();
        }
        return lookup;
    }

    /**
     * Installs a bare {@link CoreProtectFabric} as the static instance so code paths that read
     * {@code CoreProtectFabric.instance().config()} work. The instance is never started, so no
     * server, config file or {@code FabricLoader} is involved.
     */
    public static synchronized CoreProtectFabric installInstance() {
        CoreProtectFabric current = CoreProtectFabric.instance();
        if (current == null) {
            current = new CoreProtectFabric();
            setStatic(CoreProtectFabric.class, "instance", current);
        }
        return current;
    }

    // ------------------------------------------------------------------
    // Reflection helpers
    // ------------------------------------------------------------------

    public static Field field(Class<?> type, String name) {
        Class<?> current = type;
        while (current != null) {
            try {
                Field found = current.getDeclaredField(name);
                found.setAccessible(true);
                return found;
            } catch (NoSuchFieldException e) {
                current = current.getSuperclass();
            }
        }
        throw new AssertionError("No field " + name + " on " + type.getName());
    }

    public static Object get(Object target, String name) {
        try {
            return field(target.getClass(), name).get(target);
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        }
    }

    public static void set(Object target, String name, Object value) {
        try {
            field(target.getClass(), name).set(target, value);
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        }
    }

    public static void setStatic(Class<?> owner, String name, Object value) {
        try {
            field(owner, name).set(null, value);
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        }
    }

    public static Method method(Class<?> owner, String name, Class<?>... types) {
        Class<?> current = owner;
        while (current != null) {
            try {
                Method found = current.getDeclaredMethod(name, types);
                found.setAccessible(true);
                return found;
            } catch (NoSuchMethodException e) {
                current = current.getSuperclass();
            }
        }
        throw new AssertionError("No method " + name + " on " + owner.getName());
    }

    /** Calls an instance method, unwrapping the reflective exception wrapper. */
    public static Object call(Object target, String name, Class<?>[] types, Object... args) {
        try {
            return method(target.getClass(), name, types).invoke(target, args);
        } catch (InvocationTargetException e) {
            throw propagate(e.getCause());
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        }
    }

    /** Calls a static method, unwrapping the reflective exception wrapper. */
    public static Object callStatic(Class<?> owner, String name, Class<?>[] types, Object... args) {
        try {
            return method(owner, name, types).invoke(null, args);
        } catch (InvocationTargetException e) {
            throw propagate(e.getCause());
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        }
    }

    private static RuntimeException propagate(Throwable cause) {
        if (cause instanceof RuntimeException runtime) return runtime;
        if (cause instanceof Error error) throw error;
        return new RuntimeException(cause);
    }
}
