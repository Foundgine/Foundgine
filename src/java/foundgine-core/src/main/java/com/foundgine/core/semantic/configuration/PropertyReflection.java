package com.foundgine.core.semantic.configuration;

import java.lang.invoke.MethodHandleInfo;
import java.lang.invoke.SerializedLambda;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Objects;

/**
 * Reads member names and types out of property references. Uses the serialized form of the
 * method reference; the lambda is never invoked. This is reflective, so GraalVM native-image
 * builds need reflection/serialization configuration for configuration classes until
 * compile-time discovery (annotation processing) is added.
 */
public final class PropertyReflection {
    private PropertyReflection() {}

    public static MemberRef resolve(PropertyRef<?, ?> reference) {
        Objects.requireNonNull(reference, "property");

        SerializedLambda lambda = serialize(reference);
        int kind = lambda.getImplMethodKind();
        String methodName = lambda.getImplMethodName();

        boolean getterShaped =
                (kind == MethodHandleInfo.REF_invokeVirtual
                                || kind == MethodHandleInfo.REF_invokeInterface)
                        && lambda.getImplMethodSignature().startsWith("()")
                        && !methodName.startsWith("lambda$");
        if (!getterShaped) {
            throw new IllegalArgumentException(
                    "Property selectors must be getter method references such as Customer::getName"
                            + " (or a record accessor such as Customer::name); got "
                            + lambda.getImplClass()
                            + "."
                            + methodName
                            + ".");
        }

        Class<?> owner = load(lambda.getImplClass(), reference.getClass().getClassLoader());
        Method method = find(owner, methodName);
        return new MemberRef(
                propertyName(methodName), method.getReturnType(), method.getGenericReturnType());
    }

    public static boolean isCollection(Class<?> type) {
        return type.isArray() || Iterable.class.isAssignableFrom(type);
    }

    /** Element type of a collection navigation, or null when it cannot be determined. */
    public static Class<?> elementType(MemberRef member) {
        if (member.type().isArray()) return member.type().getComponentType();
        if (member.genericType() instanceof ParameterizedType parameterized) {
            Type[] arguments = parameterized.getActualTypeArguments();
            if (arguments.length == 1 && arguments[0] instanceof Class<?> element) return element;
        }
        return null;
    }

    public static Class<?> box(Class<?> type) {
        if (!type.isPrimitive()) return type;
        if (type == int.class) return Integer.class;
        if (type == long.class) return Long.class;
        if (type == boolean.class) return Boolean.class;
        if (type == double.class) return Double.class;
        if (type == float.class) return Float.class;
        if (type == short.class) return Short.class;
        if (type == byte.class) return Byte.class;
        if (type == char.class) return Character.class;
        return type;
    }

    public static String propertyName(String methodName) {
        String stripped = methodName;
        if (methodName.length() > 3
                && methodName.startsWith("get")
                && Character.isUpperCase(methodName.charAt(3))) {
            stripped = methodName.substring(3);
        } else if (methodName.length() > 2
                && methodName.startsWith("is")
                && Character.isUpperCase(methodName.charAt(2))) {
            stripped = methodName.substring(2);
        } else {
            return methodName; // record accessor: already the component name
        }
        return decapitalize(stripped);
    }

    /** Same rule as {@code java.beans.Introspector.decapitalize}: keeps acronyms such as "URL". */
    public static String decapitalize(String name) {
        if (name == null || name.isEmpty()) return name;
        if (name.length() > 1 && Character.isUpperCase(name.charAt(0)) && Character.isUpperCase(name.charAt(1))) {
            return name;
        }
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }

    /**
     * The readable properties of a type, found by reflection: record components, or public no-argument {@code getX()}
     * / {@code isX()} methods (the same shapes {@link #resolve} accepts). Record components come in declaration
     * order. For other classes, properties backed by a declared field of the same name come first in field
     * declaration order (superclass first), then the rest by name, so the order is stable.
     */
    static java.util.List<MemberRef> readableProperties(Class<?> type) {
        java.util.Map<String, MemberRef> found = new java.util.LinkedHashMap<>();
        if (type.isRecord()) {
            for (java.lang.reflect.RecordComponent component : type.getRecordComponents())
                found.put(
                        component.getName(),
                        new MemberRef(
                                component.getName(),
                                component.getType(),
                                component.getAccessor().getGenericReturnType()));
            return new java.util.ArrayList<>(found.values());
        }

        java.util.Map<String, MemberRef> byName = new java.util.TreeMap<>();
        for (Method method : type.getMethods()) {
            if (java.lang.reflect.Modifier.isStatic(method.getModifiers())
                    || method.getParameterCount() != 0
                    || method.getDeclaringClass() == Object.class
                    || method.getReturnType() == void.class
                    || method.isSynthetic()
                    || method.isBridge()) continue;
            String methodName = method.getName();
            boolean isGetter =
                    methodName.length() > 3
                            && methodName.startsWith("get")
                            && Character.isUpperCase(methodName.charAt(3));
            boolean isBoolean =
                    methodName.length() > 2
                            && methodName.startsWith("is")
                            && Character.isUpperCase(methodName.charAt(2))
                            && (method.getReturnType() == boolean.class || method.getReturnType() == Boolean.class);
            if (!isGetter && !isBoolean) continue;
            byName.putIfAbsent(
                    propertyName(methodName),
                    new MemberRef(propertyName(methodName), method.getReturnType(), method.getGenericReturnType()));
        }

        java.util.List<Class<?>> hierarchy = new java.util.ArrayList<>();
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) hierarchy.add(0, c);
        for (Class<?> c : hierarchy)
            for (java.lang.reflect.Field field : c.getDeclaredFields()) {
                MemberRef member = byName.remove(field.getName());
                if (member != null) found.put(member.name(), member);
            }
        for (MemberRef member : byName.values()) found.put(member.name(), member);
        return new java.util.ArrayList<>(found.values());
    }

    private static SerializedLambda serialize(PropertyRef<?, ?> reference) {
        try {
            Method writeReplace = reference.getClass().getDeclaredMethod("writeReplace");
            writeReplace.setAccessible(true);
            return (SerializedLambda) writeReplace.invoke(reference);
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalArgumentException(
                    "Property selectors must be method references such as Customer::getName.", e);
        }
    }

    private static Class<?> load(String internalName, ClassLoader loader) {
        String name = internalName.replace('/', '.');
        try {
            return Class.forName(name, false, loader != null ? loader : ClassLoader.getSystemClassLoader());
        } catch (ClassNotFoundException e) {
            throw new IllegalArgumentException("Cannot load " + name + " for a property reference.", e);
        }
    }

    private static Method find(Class<?> owner, String name) {
        try {
            return owner.getMethod(name);
        } catch (NoSuchMethodException publicMiss) {
            for (Class<?> c = owner; c != null; c = c.getSuperclass()) {
                try {
                    return c.getDeclaredMethod(name);
                } catch (NoSuchMethodException ignored) {
                    // keep walking up
                }
            }
            throw new IllegalArgumentException(
                    "No no-argument method " + name + " on " + owner.getName() + ".", publicMiss);
        }
    }
}
