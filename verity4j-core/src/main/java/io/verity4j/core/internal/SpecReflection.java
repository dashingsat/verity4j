package io.verity4j.core.internal;

import io.verity4j.core.annotation.Absorbing;
import io.verity4j.core.annotation.AlwaysEventually;
import io.verity4j.core.annotation.Eventually;
import io.verity4j.core.annotation.EventuallyAlways;
import io.verity4j.core.annotation.Goal;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.Invariant;
import io.verity4j.core.annotation.LeadsTo;
import io.verity4j.core.annotation.StatePredicate;
import io.verity4j.core.annotation.StepInvariant;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.engine.ExecutionTrace;
import java.lang.annotation.Annotation;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Shared deterministic reflection parser and {@link MethodHandle}-backed invocation helper for
 * {@code @VerifiedWorkflow} specs, used by both {@code JavaModelChecker} and
 * {@code PropertyExplorer}.
 */
public final class SpecReflection {

    private static final ConcurrentHashMap<Method, MethodInvoker> INVOKER_CACHE =
            new ConcurrentHashMap<>();

    private static final MethodType OBJECT_1 = MethodType.methodType(Object.class, Object.class);
    private static final MethodType OBJECT_2 = MethodType.methodType(Object.class, Object.class, Object.class);
    private static final MethodType OBJECT_3 =
            MethodType.methodType(Object.class, Object.class, Object.class, Object.class);
    private static final MethodType OBJECT_4 =
            MethodType.methodType(Object.class, Object.class, Object.class, Object.class, Object.class);
    private static final MethodType OBJECT_5 = MethodType.methodType(
            Object.class, Object.class, Object.class, Object.class, Object.class, Object.class);
    private static final MethodType BOOLEAN_2 = MethodType.methodType(boolean.class, Object.class, Object.class);
    private static final MethodType BOOLEAN_3 =
            MethodType.methodType(boolean.class, Object.class, Object.class, Object.class);
    private static final MethodType BOOLEAN_4 =
            MethodType.methodType(boolean.class, Object.class, Object.class, Object.class, Object.class);
    private static final MethodType SPREADER_TYPE =
            MethodType.methodType(Object.class, Object.class, Object[].class);

    /**
     * Thread-safe, cached {@link MethodHandle} invoker avoiding {@code java.lang.reflect.Method.invoke}
     * and varargs array allocation on hot-path workflow invocations.
     */
    public static final class MethodInvoker {
        private final String methodName;
        private final int paramCount;
        private final MethodHandle genericHandle;
        private final MethodHandle booleanHandle;
        private final MethodHandle spreaderHandle;

        private MethodInvoker(Method method) {
            this.methodName = method.getName();
            this.paramCount = method.getParameterCount();
            MethodHandle raw = unreflectRaw(method);

            MethodType genericType = switch (paramCount) {
                case 0 -> OBJECT_1;
                case 1 -> OBJECT_2;
                case 2 -> OBJECT_3;
                case 3 -> OBJECT_4;
                case 4 -> OBJECT_5;
                default -> null;
            };
            this.genericHandle = genericType != null ? raw.asType(genericType) : null;

            if (method.getReturnType() == boolean.class) {
                MethodType boolType = switch (paramCount) {
                    case 1 -> BOOLEAN_2;
                    case 2 -> BOOLEAN_3;
                    case 3 -> BOOLEAN_4;
                    default -> null;
                };
                this.booleanHandle = boolType != null ? raw.asType(boolType) : null;
            } else {
                this.booleanHandle = null;
            }

            this.spreaderHandle = raw.asSpreader(Object[].class, paramCount).asType(SPREADER_TYPE);
        }

        public Object invoke0(Object target) {
            try {
                if (genericHandle != null && paramCount == 0) {
                    return genericHandle.invokeExact(target);
                }
                return spreaderHandle.invokeExact(target, new Object[0]);
            } catch (RuntimeException re) {
                throw re;
            } catch (Error err) {
                throw err;
            } catch (Throwable t) {
                throw wrapChecked(t);
            }
        }

        public Object invoke1(Object target, Object a0) {
            try {
                if (genericHandle != null && paramCount == 1) {
                    return genericHandle.invokeExact(target, a0);
                }
                return spreaderHandle.invokeExact(target, new Object[] {a0});
            } catch (RuntimeException re) {
                throw re;
            } catch (Error err) {
                throw err;
            } catch (Throwable t) {
                throw wrapChecked(t);
            }
        }

        public Object invoke2(Object target, Object a0, Object a1) {
            try {
                if (genericHandle != null && paramCount == 2) {
                    return genericHandle.invokeExact(target, a0, a1);
                }
                return spreaderHandle.invokeExact(target, new Object[] {a0, a1});
            } catch (RuntimeException re) {
                throw re;
            } catch (Error err) {
                throw err;
            } catch (Throwable t) {
                throw wrapChecked(t);
            }
        }

        public Object invoke3(Object target, Object a0, Object a1, Object a2) {
            try {
                if (genericHandle != null && paramCount == 3) {
                    return genericHandle.invokeExact(target, a0, a1, a2);
                }
                return spreaderHandle.invokeExact(target, new Object[] {a0, a1, a2});
            } catch (RuntimeException re) {
                throw re;
            } catch (Error err) {
                throw err;
            } catch (Throwable t) {
                throw wrapChecked(t);
            }
        }

        public Object invoke4(Object target, Object a0, Object a1, Object a2, Object a3) {
            try {
                if (genericHandle != null && paramCount == 4) {
                    return genericHandle.invokeExact(target, a0, a1, a2, a3);
                }
                return spreaderHandle.invokeExact(target, new Object[] {a0, a1, a2, a3});
            } catch (RuntimeException re) {
                throw re;
            } catch (Error err) {
                throw err;
            } catch (Throwable t) {
                throw wrapChecked(t);
            }
        }

        public boolean invokeBoolean1(Object target, Object a0) {
            try {
                if (booleanHandle != null) {
                    return (boolean) booleanHandle.invokeExact(target, a0);
                }
                Object res = genericHandle != null && paramCount == 1
                        ? genericHandle.invokeExact(target, a0)
                        : spreaderHandle.invokeExact(target, new Object[] {a0});
                return requireBoolean(res, "Predicate");
            } catch (RuntimeException re) {
                throw re;
            } catch (Error err) {
                throw err;
            } catch (Throwable t) {
                throw wrapChecked(t);
            }
        }

        public boolean invokeBoolean2(Object target, Object a0, Object a1) {
            try {
                if (booleanHandle != null) {
                    return (boolean) booleanHandle.invokeExact(target, a0, a1);
                }
                Object res = genericHandle != null && paramCount == 2
                        ? genericHandle.invokeExact(target, a0, a1)
                        : spreaderHandle.invokeExact(target, new Object[] {a0, a1});
                return requireBoolean(res, "@StepInvariant");
            } catch (RuntimeException re) {
                throw re;
            } catch (Error err) {
                throw err;
            } catch (Throwable t) {
                throw wrapChecked(t);
            }
        }

        public boolean invokeBoolean3(Object target, Object a0, Object a1, Object a2) {
            try {
                if (booleanHandle != null) {
                    return (boolean) booleanHandle.invokeExact(target, a0, a1, a2);
                }
                Object res = genericHandle != null && paramCount == 3
                        ? genericHandle.invokeExact(target, a0, a1, a2)
                        : spreaderHandle.invokeExact(target, new Object[] {a0, a1, a2});
                return requireBoolean(res, "@StepInvariant");
            } catch (RuntimeException re) {
                throw re;
            } catch (Error err) {
                throw err;
            } catch (Throwable t) {
                throw wrapChecked(t);
            }
        }

        @SuppressWarnings("unchecked")
        public <S> StepResult<S, ?> invokeAction(Object target, S state, List<Object> args) {
            int extra = args.size();
            Object res = switch (extra) {
                case 0 -> invoke1(target, state);
                case 1 -> invoke2(target, state, args.get(0));
                case 2 -> invoke3(target, state, args.get(0), args.get(1));
                case 3 -> invoke4(target, state, args.get(0), args.get(1), args.get(2));
                default -> {
                    Object[] callArgs = new Object[extra + 1];
                    callArgs[0] = state;
                    for (int i = 0; i < extra; i++) {
                        callArgs[i + 1] = args.get(i);
                    }
                    yield invokeSpread(target, callArgs);
                }
            };
            return (StepResult<S, ?>) res;
        }

        public Object invokeVarargs(Object target, Object... args) {
            if (args == null || args.length == 0) {
                return invoke0(target);
            }
            if (args.length == paramCount) {
                return switch (args.length) {
                    case 1 -> invoke1(target, args[0]);
                    case 2 -> invoke2(target, args[0], args[1]);
                    case 3 -> invoke3(target, args[0], args[1], args[2]);
                    case 4 -> invoke4(target, args[0], args[1], args[2], args[3]);
                    default -> invokeSpread(target, args);
                };
            }
            return invokeSpread(target, args);
        }

        private Object invokeSpread(Object target, Object[] callArgs) {
            try {
                return spreaderHandle.invokeExact(target, callArgs);
            } catch (RuntimeException re) {
                throw re;
            } catch (Error err) {
                throw err;
            } catch (Throwable t) {
                throw wrapChecked(t);
            }
        }

        private boolean requireBoolean(Object res, String kind) {
            if (!(res instanceof Boolean b)) {
                throw new IllegalStateException(
                        kind + " method '" + methodName + "' returned non-boolean value: " + res);
            }
            return b;
        }

        private IllegalStateException wrapChecked(Throwable t) {
            return new IllegalStateException(
                    "Method '" + methodName + "' threw checked exception: " + t.getMessage(), t);
        }
    }

    public record NamedMethod(String name, Method method, MethodInvoker invoker) {
        public NamedMethod(String name, Method method) {
            this(name, method, invokerFor(method));
        }
    }

    public record StepInvariantMeta(
            String name,
            Method method,
            boolean takesActionName,
            boolean includeStuttering,
            MethodInvoker invoker) {
        public StepInvariantMeta(
                String name, Method method, boolean takesActionName, boolean includeStuttering) {
            this(name, method, takesActionName, includeStuttering, invokerFor(method));
        }
    }

    public record LeadsToMeta(
            String propertyName,
            Method fromMethod,
            Method toMethod,
            MethodInvoker fromInvoker,
            MethodInvoker toInvoker) {
        public LeadsToMeta(String propertyName, Method fromMethod, Method toMethod) {
            this(propertyName, fromMethod, toMethod, invokerFor(fromMethod), invokerFor(toMethod));
        }
    }

    public record GoalMeta(String name, Method method, boolean takesTrace, MethodInvoker invoker) {
        public GoalMeta(String name, Method method, boolean takesTrace) {
            this(name, method, takesTrace, invokerFor(method));
        }
    }

    private SpecReflection() {}

    /** Returns the cached {@link MethodInvoker} for the given reflected method. */
    public static MethodInvoker invokerFor(Method method) {
        return INVOKER_CACHE.computeIfAbsent(method, MethodInvoker::new);
    }

    /**
     * Unreflects a record component accessor into an exact {@code (Object)Object}
     * {@link MethodHandle}, handling cross-package private and package-private record types.
     */
    public static MethodHandle unreflectRecordAccessor(Method accessor) {
        return unreflectRaw(accessor).asType(OBJECT_1);
    }

    private static MethodHandle unreflectRaw(Method method) {
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            MethodHandle raw;
            try {
                MethodHandles.Lookup privateLookup =
                        MethodHandles.privateLookupIn(method.getDeclaringClass(), lookup);
                raw = privateLookup.unreflect(method);
            } catch (IllegalAccessException | SecurityException ignored) {
                method.setAccessible(true);
                raw = lookup.unreflect(method);
            }
            raw = raw.asFixedArity();
            if (Modifier.isStatic(method.getModifiers())) {
                raw = MethodHandles.dropArguments(raw, 0, Object.class);
            }
            return raw;
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot unreflect method '" + method.getName() + "'", e);
        }
    }

    public static String resolveWorkflowName(Class<?> specClass) {
        VerifiedWorkflow ann = specClass.getAnnotation(VerifiedWorkflow.class);
        if (ann != null && !ann.name().isBlank()) {
            return ann.name();
        }
        return specClass.getSimpleName();
    }

    public static List<Method> collectCanonicalMethods(Class<?> specClass) {
        Map<String, Method> uniqueBySig = new LinkedHashMap<>();
        Class<?> current = specClass;
        while (current != null && current != Object.class) {
            Method[] declared = current.getDeclaredMethods();
            Arrays.sort(declared, methodSignatureComparator());
            for (Method m : declared) {
                if (m.isSynthetic() || m.isBridge()) {
                    continue;
                }
                String sig = methodSignatureKey(m);
                uniqueBySig.putIfAbsent(sig, m);
            }
            current = current.getSuperclass();
        }
        List<Method> sorted = new ArrayList<>(uniqueBySig.values());
        sorted.sort(methodSignatureComparator());
        for (Method m : sorted) {
            m.setAccessible(true);
        }
        return sorted;
    }

    public static Comparator<Method> methodSignatureComparator() {
        return Comparator.comparing(Method::getName)
                .thenComparing(SpecReflection::paramTypesKey)
                .thenComparing(m -> m.getReturnType().getName());
    }

    public static String methodSignatureKey(Method m) {
        return m.getName() + "(" + paramTypesKey(m) + ")";
    }

    public static String paramTypesKey(Method m) {
        return Arrays.stream(m.getParameterTypes())
                .map(Class::getName)
                .collect(Collectors.joining(","));
    }

    public static Method findSingleInitialStateMethod(Class<?> specClass, List<Method> methods) {
        List<Method> found = methods.stream()
                .filter(m -> m.isAnnotationPresent(InitialState.class))
                .toList();
        if (found.isEmpty()) {
            throw new IllegalStateException(
                    "No @InitialState method declared on " + specClass.getName());
        }
        if (found.size() > 1) {
            throw new IllegalStateException(
                    "Multiple @InitialState methods declared on " + specClass.getName());
        }
        Method m = found.get(0);
        if (m.getParameterCount() != 0) {
            throw new IllegalStateException(
                    "@InitialState method '" + m.getName() + "' must take 0 parameters");
        }
        return m;
    }

    public static <S> List<S> resolveInitialStates(Object specInstance, Method initialStateMethod) {
        return resolveInitialStates(specInstance, initialStateMethod, Set.of());
    }

    @SuppressWarnings("unchecked")
    public static <S> List<S> resolveInitialStates(
            Object specInstance,
            Method initialStateMethod,
            Set<Class<?>> allowedValueTypes) {
        Object raw = invokeMethod(specInstance, initialStateMethod);
        if (raw == null) {
            throw new IllegalStateException(
                    "@InitialState returned null; workflow state must be a non-null record");
        }

        List<Object> rawElements;
        if (!raw.getClass().isRecord() && raw instanceof Stream<?> stream) {
            try (stream) {
                rawElements = new ArrayList<>();
                stream.forEach(rawElements::add);
            }
        } else if (!raw.getClass().isRecord() && (raw instanceof Set<?> || raw instanceof List<?>)) {
            rawElements = new ArrayList<>((Collection<?>) raw);
        } else {
            rawElements = List.of(raw);
        }

        if (rawElements.isEmpty()) {
            throw new IllegalStateException(
                    "@InitialState method '" + initialStateMethod.getName()
                            + "' returned an empty collection/stream");
        }

        List<S> validated = new ArrayList<>(rawElements.size());
        Class<?> expectedStateClass = null;
        for (Object elem : rawElements) {
            StateImmutabilityValidator.validateInitialState(elem, allowedValueTypes);
            if (expectedStateClass == null) {
                expectedStateClass = elem.getClass();
            } else if (!expectedStateClass.equals(elem.getClass())) {
                throw new IllegalStateException(
                        "@InitialState returned mixed state record types: "
                                + expectedStateClass.getName() + " and " + elem.getClass().getName());
            }
            validated.add((S) elem);
        }
        return validated;
    }

    public static List<NamedMethod> parseStatePredicates(
            List<Method> methods,
            Class<? extends Annotation> annClass,
            Class<?> stateClass) {
        List<NamedMethod> result = new ArrayList<>();
        for (Method m : methods) {
            if (!m.isAnnotationPresent(annClass)) {
                continue;
            }
            validateBooleanStatePredicateSignature(m, annClass.getSimpleName(), stateClass);
            String name;
            if (annClass == Invariant.class) {
                String v = m.getAnnotation(Invariant.class).value();
                name = v.isBlank() ? m.getName() : v;
            } else if (annClass == Absorbing.class) {
                String v = m.getAnnotation(Absorbing.class).value();
                name = v.isBlank() ? m.getName() : v;
            } else if (annClass == Eventually.class) {
                String v = m.getAnnotation(Eventually.class).value();
                name = v.isBlank() ? m.getName() : v;
            } else if (annClass == AlwaysEventually.class) {
                String v = m.getAnnotation(AlwaysEventually.class).value();
                name = v.isBlank() ? m.getName() : v;
            } else if (annClass == EventuallyAlways.class) {
                String v = m.getAnnotation(EventuallyAlways.class).value();
                name = v.isBlank() ? m.getName() : v;
            } else {
                name = m.getName();
            }
            result.add(new NamedMethod(name, m));
        }
        result.sort(Comparator.comparing(NamedMethod::name)
                .thenComparing(nm -> nm.method().getName()));
        return List.copyOf(result);
    }

    public static List<StepInvariantMeta> parseStepInvariants(List<Method> methods, Class<?> stateClass) {
        List<StepInvariantMeta> result = new ArrayList<>();
        for (Method m : methods) {
            StepInvariant ann = m.getAnnotation(StepInvariant.class);
            if (ann == null) {
                continue;
            }
            Class<?> ret = m.getReturnType();
            if (ret != boolean.class && ret != Boolean.class) {
                throw new IllegalArgumentException(
                        "@StepInvariant method '" + m.getName() + "' must return boolean");
            }
            Class<?>[] params = m.getParameterTypes();
            boolean takesActionName;
            if (params.length == 2
                    && params[0].isAssignableFrom(stateClass)
                    && params[1].isAssignableFrom(stateClass)) {
                takesActionName = false;
            } else if (params.length == 3
                    && params[0].isAssignableFrom(stateClass)
                    && String.class.equals(params[1])
                    && params[2].isAssignableFrom(stateClass)) {
                takesActionName = true;
            } else {
                throw new IllegalArgumentException(
                        "@StepInvariant method '" + m.getName() + "' must accept ("
                                + stateClass.getSimpleName() + ", " + stateClass.getSimpleName()
                                + ") or (" + stateClass.getSimpleName() + ", String, "
                                + stateClass.getSimpleName() + ")");
            }
            String name = ann.value().isBlank() ? m.getName() : ann.value();
            result.add(new StepInvariantMeta(name, m, takesActionName, ann.includeStuttering()));
        }
        result.sort(Comparator.comparing(StepInvariantMeta::name)
                .thenComparing(s -> s.method().getName()));
        return List.copyOf(result);
    }

    public static Map<String, Method> parseUniqueStatePredicates(List<Method> methods, Class<?> stateClass) {
        Map<String, Method> map = new LinkedHashMap<>();
        for (Method m : methods) {
            StatePredicate ann = m.getAnnotation(StatePredicate.class);
            if (ann == null) {
                continue;
            }
            validateBooleanStatePredicateSignature(m, "StatePredicate", stateClass);
            String name = ann.value();
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException(
                        "@StatePredicate on method '" + m.getName() + "' must have a non-blank name");
            }
            if (map.containsKey(name)) {
                throw new IllegalArgumentException(
                        "Duplicate @StatePredicate name '" + name + "' on method '" + m.getName() + "'");
            }
            map.put(name, m);
        }
        return map;
    }

    public static List<LeadsToMeta> parseLeadsTos(Class<?> specClass, Map<String, Method> statePredicates) {
        LeadsTo[] annotations = specClass.getAnnotationsByType(LeadsTo.class);
        List<LeadsToMeta> result = new ArrayList<>(annotations.length);
        for (LeadsTo lt : annotations) {
            Method fromMethod = statePredicates.get(lt.from());
            if (fromMethod == null) {
                throw new IllegalArgumentException(
                        "@LeadsTo references unknown 'from' @StatePredicate: '" + lt.from() + "'");
            }
            Method toMethod = statePredicates.get(lt.to());
            if (toMethod == null) {
                throw new IllegalArgumentException(
                        "@LeadsTo references unknown 'to' @StatePredicate: '" + lt.to() + "'");
            }
            String propName = lt.description().isBlank() ? (lt.from() + " ~> " + lt.to()) : lt.description();
            result.add(new LeadsToMeta(propName, fromMethod, toMethod));
        }
        return result;
    }

    public static List<GoalMeta> parseGoals(List<Method> methods, Class<?> stateClass) {
        List<GoalMeta> goals = new ArrayList<>();
        Set<String> seenNames = new HashSet<>();
        for (Method m : methods) {
            Goal ann = m.getAnnotation(Goal.class);
            if (ann == null) {
                continue;
            }
            String name = ann.value().isBlank() ? m.getName() : ann.value();
            if (!seenNames.add(name)) {
                throw new IllegalArgumentException(
                        "Duplicate @Goal name '" + name + "' on method '" + m.getName() + "'");
            }
            Class<?> ret = m.getReturnType();
            if (ret != boolean.class && ret != Boolean.class) {
                throw new IllegalArgumentException(
                        "@Goal method '" + m.getName() + "' must return boolean");
            }
            if (m.getParameterCount() != 1) {
                throw new IllegalArgumentException(
                        "@Goal method '" + m.getName() + "' must accept exactly 1 parameter ("
                                + stateClass.getSimpleName() + " or ExecutionTrace), got "
                                + m.getParameterCount());
            }
            Class<?> p0 = m.getParameterTypes()[0];
            boolean isTraceGoal;
            if (ExecutionTrace.class.equals(p0)) {
                isTraceGoal = true;
            } else if (p0.isAssignableFrom(stateClass) && p0 != Object.class) {
                isTraceGoal = false;
            } else {
                throw new IllegalArgumentException(
                        "@Goal method '" + m.getName() + "' has invalid parameter type " + p0.getName()
                                + " (expected " + stateClass.getSimpleName() + " or ExecutionTrace)");
            }
            goals.add(new GoalMeta(name, m, isTraceGoal));
        }
        goals.sort(Comparator.comparing(GoalMeta::name).thenComparing(g -> g.method().getName()));
        return goals;
    }

    public static void validateBooleanStatePredicateSignature(Method m, String annName, Class<?> stateClass) {
        Class<?> ret = m.getReturnType();
        if (ret != boolean.class && ret != Boolean.class) {
            throw new IllegalArgumentException(
                    "@" + annName + " method '" + m.getName() + "' must return boolean");
        }
        if (m.getParameterCount() != 1 || !m.getParameterTypes()[0].isAssignableFrom(stateClass)) {
            throw new IllegalArgumentException(
                    "@" + annName + " method '" + m.getName() + "' must accept single parameter of type "
                            + stateClass.getSimpleName());
        }
    }

    public static <S> StepResult<S, ?> invokeAction(
            Object specInstance,
            Method method,
            S state,
            List<Object> args) {
        return invokerFor(method).invokeAction(specInstance, state, args);
    }

    public static <S> StepResult<S, ?> invokeAction(
            Object specInstance,
            MethodInvoker invoker,
            S state,
            List<Object> args) {
        return invoker.invokeAction(specInstance, state, args);
    }

    public static boolean invokeBooleanPredicate(Object specInstance, Method method, Object arg) {
        return invokerFor(method).invokeBoolean1(specInstance, arg);
    }

    public static boolean invokeBooleanPredicate(Object specInstance, MethodInvoker invoker, Object arg) {
        return invoker.invokeBoolean1(specInstance, arg);
    }

    public static Object invokeMethod(Object target, Method method, Object... args) {
        return invokerFor(method).invokeVarargs(target, args);
    }
}
