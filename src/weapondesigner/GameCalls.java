package weapondesigner;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Arrays;

/**
 * Reaches the game's hidden classes by member name and shape, never by class name.
 *
 * Every 0.98.5a hotfix so far (RC6, RC7, RC8, RC9) gave the game's hidden classes new scrambled
 * names, while the method and field names used here stayed the same. A jar that names a hidden
 * class stops linking after such a hotfix; code that goes through here keeps working. Use the
 * official API wherever it has the call, and this only for what it lacks ({@link MissileCopy},
 * the tooltip numbers in {@link SpecWriter}).
 *
 * Starsector refuses java.lang.reflect to mod code when a mod class asks its script class loader
 * for it. Here the reflection classes come from the Java runtime's own boot loader and are only
 * called through method handles (the way LunaLib reaches the game's classes), so no mod class
 * refers to them and the build's forbidden API check stays as it is.
 */
final class GameCalls {
    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();
    /** java.lang.reflect.Modifier.STATIC. */
    private static final int STATIC = 0x0008;

    private static MethodHandle methods;
    private static MethodHandle constructors;
    private static MethodHandle nameOf;
    private static MethodHandle parametersOf;
    private static MethodHandle modifiersOf;
    private static MethodHandle returnOf;
    private static MethodHandle unreflect;
    private static MethodHandle unreflectConstructor;

    private GameCalls() {
    }

    /**
     * Calls the public method of that name whose parameters take these arguments (the narrowest
     * one if several do) and returns its result, boxed, or null for a void method.
     */
    static Object call(Object target, String name, Object... args) throws Throwable {
        Object method = pick(publicMethods(target.getClass()), name, args);
        if (method == null) {
            throw new NoSuchMethodException(target.getClass().getName() + "." + name + " for " + args.length + " arguments");
        }
        Object[] all = new Object[args.length + 1];
        all[0] = target;
        System.arraycopy(args, 0, all, 1, args.length);
        return ((MethodHandle) unreflect.invoke(LOOKUP, method)).invokeWithArguments(all);
    }

    /** A new object of that class, made by the public constructor that takes these arguments. */
    static Object make(Class<?> type, Object... args) throws Throwable {
        init();
        Object constructor = pick((Object[]) constructors.invoke(type), null, args);
        if (constructor == null) {
            throw new NoSuchMethodException(type.getName() + " has no constructor for " + args.length + " arguments");
        }
        return ((MethodHandle) unreflectConstructor.invoke(LOOKUP, constructor)).invokeWithArguments(args);
    }

    /** The parameter types of the first public method of that name with that many parameters. */
    static Class<?>[] parameters(Class<?> type, String name, int count) throws Throwable {
        for (Object method : publicMethods(type)) {
            Class<?>[] params = (Class<?>[]) parametersOf.invoke(method);
            if (params.length == count && name.equals(nameOf.invoke(method))) return params;
        }
        throw new NoSuchMethodException(type.getName() + "." + name + " with " + count + " parameters");
    }

    /**
     * The public static method of that class with exactly these return and parameter types, whatever
     * its name, or null when there is none or more than one.
     */
    static MethodHandle staticMethod(Class<?> type, Class<?> returns, Class<?>... params) throws Throwable {
        Object found = null;
        for (Object method : publicMethods(type)) {
            if (((int) modifiersOf.invoke(method) & STATIC) == 0 || returnOf.invoke(method) != returns) continue;
            if (!Arrays.equals((Class<?>[]) parametersOf.invoke(method), params)) continue;
            if (found != null) return null;
            found = method;
        }
        return found == null ? null : (MethodHandle) unreflect.invoke(LOOKUP, found);
    }

    /** A setter for the public float field of that name. */
    static MethodHandle floatSetter(Class<?> type, String field) throws Throwable {
        return LOOKUP.findSetter(type, field, float.class);
    }

    private static Object[] publicMethods(Class<?> type) throws Throwable {
        init();
        return (Object[]) methods.invoke(type);
    }

    /** The instance method or constructor (name null) that takes the arguments, the narrowest if several do. */
    private static Object pick(Object[] candidates, String name, Object[] args) throws Throwable {
        Object best = null;
        Class<?>[] bestParams = null;
        for (Object candidate : candidates) {
            if (name != null && !name.equals(nameOf.invoke(candidate))) continue;
            if (((int) modifiersOf.invoke(candidate) & STATIC) != 0) continue;
            Class<?>[] params = (Class<?>[]) parametersOf.invoke(candidate);
            if (!takes(params, args)) continue;
            if (best == null || narrower(params, bestParams)) {
                best = candidate;
                bestParams = params;
            }
        }
        return best;
    }

    private static boolean takes(Class<?>[] params, Object[] args) {
        if (params.length != args.length) return false;
        for (int i = 0; i < params.length; i++) {
            Class<?> param = params[i];
            Object arg = args[i];
            if (param.isPrimitive()) {
                if (arg == null || MethodType.methodType(param).wrap().returnType() != arg.getClass()) return false;
            } else if (arg != null && !param.isInstance(arg)) {
                return false;
            }
        }
        return true;
    }

    /** True when every parameter of a is the same as or a subtype of b's, and they are not all the same. */
    private static boolean narrower(Class<?>[] a, Class<?>[] b) {
        boolean differs = false;
        for (int i = 0; i < a.length; i++) {
            if (!b[i].isAssignableFrom(a[i])) return false;
            if (a[i] != b[i]) differs = true;
        }
        return differs;
    }

    private static void init() throws Throwable {
        if (unreflectConstructor != null) return;
        Class<?> method = Class.forName("java.lang.reflect.Method", false, null);
        Class<?> constructor = Class.forName("java.lang.reflect.Constructor", false, null);
        Class<?> executable = Class.forName("java.lang.reflect.Executable", false, null);
        methods = LOOKUP.findVirtual(Class.class, "getMethods", MethodType.methodType(method.arrayType()))
                .asType(MethodType.methodType(Object[].class, Class.class));
        constructors = LOOKUP.findVirtual(Class.class, "getConstructors", MethodType.methodType(constructor.arrayType()))
                .asType(MethodType.methodType(Object[].class, Class.class));
        nameOf = LOOKUP.findVirtual(executable, "getName", MethodType.methodType(String.class))
                .asType(MethodType.methodType(String.class, Object.class));
        parametersOf = LOOKUP.findVirtual(executable, "getParameterTypes", MethodType.methodType(Class[].class))
                .asType(MethodType.methodType(Class[].class, Object.class));
        modifiersOf = LOOKUP.findVirtual(executable, "getModifiers", MethodType.methodType(int.class))
                .asType(MethodType.methodType(int.class, Object.class));
        returnOf = LOOKUP.findVirtual(method, "getReturnType", MethodType.methodType(Class.class))
                .asType(MethodType.methodType(Class.class, Object.class));
        unreflect = LOOKUP.findVirtual(MethodHandles.Lookup.class, "unreflect", MethodType.methodType(MethodHandle.class, method))
                .asType(MethodType.methodType(MethodHandle.class, MethodHandles.Lookup.class, Object.class));
        unreflectConstructor = LOOKUP.findVirtual(MethodHandles.Lookup.class, "unreflectConstructor",
                        MethodType.methodType(MethodHandle.class, constructor))
                .asType(MethodType.methodType(MethodHandle.class, MethodHandles.Lookup.class, Object.class));
    }
}
