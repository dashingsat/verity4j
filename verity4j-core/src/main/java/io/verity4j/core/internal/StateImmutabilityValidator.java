package io.verity4j.core.internal;

import java.lang.invoke.MethodHandle;
import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.MonthDay;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Period;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Calendar;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.Stack;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.Vector;
import java.util.WeakHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.stream.Stream;

/**
 * Strict recursive allowlist-based structural immutability validator for workflow state records.
 * Accepts only verified immutable value types, Java records, {@link Optional}, known immutable JDK
 * collections/maps, and exact classes explicitly registered via {@code withAllowedValueTypes(...)}.
 */
public final class StateImmutabilityValidator {

    private static final Set<Class<?>> ALWAYS_ALLOWED_EXACT_TYPES = buildAlwaysAllowedExactTypes();

    private static final Set<Class<?>> IMMUTABLE_COLLECTION_TYPES = Set.copyOf(List.of(
            List.of().getClass(),
            List.of(1).getClass(),
            List.of(1, 2).getClass(),
            List.of(1, 2, 3).getClass(),
            List.of(1, 2, 3).subList(0, 2).getClass(),
            Stream.of(1).toList().getClass(),
            Set.of().getClass(),
            Set.of(1).getClass(),
            Set.of(1, 2).getClass(),
            Set.of(1, 2, 3).getClass(),
            Collections.emptyList().getClass(),
            Collections.emptySet().getClass(),
            Collections.singletonList(1).getClass(),
            Collections.singleton(1).getClass()));

    private static final Set<Class<?>> IMMUTABLE_MAP_TYPES = Set.copyOf(List.of(
            Map.of().getClass(),
            Map.of("k", 1).getClass(),
            Map.of("k1", 1, "k2", 2).getClass(),
            Collections.emptyMap().getClass(),
            Collections.singletonMap("k", 1).getClass()));

    private static final Set<Class<?>> MUTABLE_COLLECTION_TYPES = Set.of(
            ArrayList.class,
            Arrays.asList().getClass(),
            LinkedList.class,
            Vector.class,
            Stack.class,
            ArrayDeque.class,
            PriorityQueue.class,
            CopyOnWriteArrayList.class,
            HashSet.class,
            LinkedHashSet.class,
            TreeSet.class,
            CopyOnWriteArraySet.class,
            ConcurrentSkipListSet.class,
            HashMap.class,
            LinkedHashMap.class,
            TreeMap.class,
            Hashtable.class,
            IdentityHashMap.class,
            WeakHashMap.class,
            EnumMap.class,
            ConcurrentHashMap.class,
            ConcurrentSkipListMap.class,
            ConcurrentLinkedQueue.class,
            ConcurrentLinkedDeque.class,
            LinkedBlockingQueue.class,
            ArrayBlockingQueue.class,
            BitSet.class);

    private static final Set<Class<?>> FORBIDDEN_MUTABLE_JDK_TYPES = Set.of(
            StringBuilder.class,
            StringBuffer.class,
            BitSet.class,
            SplittableRandom.class);

    private static final ConcurrentHashMap<Class<?>, RecordComponentMeta[]> RECORD_COMPONENT_CACHE =
            new ConcurrentHashMap<>();

    private record RecordComponentMeta(String name, Class<?> type, MethodHandle accessor) {}

    private StateImmutabilityValidator() {}

    public static void validateInitialState(Object state) {
        validateInitialState(state, Set.of());
    }

    public static void validateInitialState(Object state, Set<Class<?>> allowedValueTypes) {
        if (state == null) {
            throw new IllegalStateException(
                    "@InitialState returned null; workflow state must be a non-null record");
        }
        validateStateRecord(state, allowedValueTypes);
    }

    public static void validateStateRecord(Object state) {
        validateStateRecord(state, Set.of());
    }

    public static void validateStateRecord(Object state, Set<Class<?>> allowedValueTypes) {
        if (state == null) {
            throw new IllegalStateException("Workflow state must be a non-null Java record");
        }
        if (!state.getClass().isRecord()) {
            throw new IllegalStateException(
                    "Workflow state must be a Java record, got: " + state.getClass().getName());
        }
        Set<Class<?>> effectiveAllowed = allowedValueTypes == null ? Set.of() : allowedValueTypes;
        String rootName = state.getClass().getSimpleName();
        if (rootName.isEmpty()) {
            rootName = state.getClass().getName();
        }
        validateImmutableRecursive(state, rootName, effectiveAllowed, new IdentityHashMap<>());
    }

    public static boolean isMutableCollectionOrMap(Class<?> cls) {
        if (MUTABLE_COLLECTION_TYPES.contains(cls)) {
            return true;
        }
        return EnumSet.class.isAssignableFrom(cls);
    }

    public static Set<Class<?>> mergeAllowedValueTypes(Set<Class<?>> existing, Class<?>... additions) {
        if (additions == null) {
            throw new IllegalArgumentException("allowedValueTypes must not be null");
        }
        Set<Class<?>> merged = new LinkedHashSet<>();
        if (existing != null) {
            merged.addAll(existing);
        }
        for (Class<?> type : additions) {
            validateAllowedValueType(type);
            merged.add(type);
        }
        return Set.copyOf(merged);
    }

    public static void validateAllowedValueTypes(Iterable<Class<?>> types) {
        if (types == null) {
            throw new IllegalArgumentException("allowedValueTypes must not be null");
        }
        for (Class<?> type : types) {
            validateAllowedValueType(type);
        }
    }

    public static void validateAllowedValueType(Class<?> type) {
        if (type == null) {
            throw new IllegalArgumentException("Allowed value type must not be null");
        }
        if (type.isArray()) {
            throw new IllegalArgumentException(
                    "Array type cannot be registered via withAllowedValueTypes(): " + type.getName());
        }
        if (isMutableCollectionOrMap(type) || isCollectionsWrapper(type)) {
            throw new IllegalArgumentException(
                    "Mutable or wrapper collection/map type cannot be registered via withAllowedValueTypes(): "
                            + type.getName());
        }
        if (FORBIDDEN_MUTABLE_JDK_TYPES.contains(type)
                || Date.class.isAssignableFrom(type)
                || Calendar.class.isAssignableFrom(type)
                || ThreadLocal.class.isAssignableFrom(type)
                || Random.class.isAssignableFrom(type)
                || type.getName().startsWith("java.util.concurrent.atomic.")) {
            throw new IllegalArgumentException(
                    "Known mutable JDK type cannot be registered via withAllowedValueTypes(): " + type.getName());
        }
        if ((Collection.class.isAssignableFrom(type) || Map.class.isAssignableFrom(type))
                && (type.getName().startsWith("java.util.") || type.getName().startsWith("java.util.concurrent."))
                && !IMMUTABLE_COLLECTION_TYPES.contains(type)
                && !IMMUTABLE_MAP_TYPES.contains(type)) {
            throw new IllegalArgumentException(
                    "JDK Collection/Map type cannot be registered via withAllowedValueTypes(): " + type.getName());
        }
    }

    private static boolean isCollectionsWrapper(Class<?> cls) {
        String name = cls.getName();
        return name.startsWith("java.util.Collections$Unmodifiable")
                || name.startsWith("java.util.Collections$Synchronized")
                || name.startsWith("java.util.Collections$Checked");
    }

    private static void validateImmutableRecursive(
            Object value,
            String location,
            Set<Class<?>> allowedValueTypes,
            IdentityHashMap<Object, Boolean> visited) {
        if (value == null) {
            return;
        }
        Class<?> cls = value.getClass();

        if (cls.isArray()) {
            throw new IllegalStateException(formatArrayError(location, cls));
        }

        if (ALWAYS_ALLOWED_EXACT_TYPES.contains(cls)) {
            return;
        }

        if (cls.isEnum() || value instanceof Enum<?>) {
            return;
        }

        if (!allowedValueTypes.isEmpty() && allowedValueTypes.contains(cls)) {
            return;
        }

        if (cls == Optional.class) {
            if (visited.put(value, Boolean.TRUE) != null) {
                return;
            }
            Optional<?> opt = (Optional<?>) value;
            opt.ifPresent(inner -> validateImmutableRecursive(
                    inner, location + ".value", allowedValueTypes, visited));
            return;
        }

        if (cls.isRecord()) {
            if (visited.put(value, Boolean.TRUE) != null) {
                return;
            }
            for (RecordComponentMeta rc : getRecordComponents(cls)) {
                String childPath = location + "." + rc.name();
                if (rc.type().isArray()) {
                    throw new IllegalStateException(formatArrayError(childPath, rc.type()));
                }
                Object compVal;
                try {
                    compVal = rc.accessor().invokeExact(value);
                } catch (RuntimeException re) {
                    throw re;
                } catch (Error err) {
                    throw err;
                } catch (Throwable t) {
                    throw new IllegalStateException(
                            "Failed to inspect record component '" + childPath + "'", t);
                }
                validateImmutableRecursive(compVal, childPath, allowedValueTypes, visited);
            }
            return;
        }

        if (IMMUTABLE_COLLECTION_TYPES.contains(cls)) {
            if (visited.put(value, Boolean.TRUE) != null) {
                return;
            }
            Collection<?> col = (Collection<?>) value;
            int idx = 0;
            for (Object elem : col) {
                validateImmutableRecursive(elem, location + "[" + idx + "]", allowedValueTypes, visited);
                idx++;
            }
            return;
        }

        if (IMMUTABLE_MAP_TYPES.contains(cls)) {
            if (visited.put(value, Boolean.TRUE) != null) {
                return;
            }
            Map<?, ?> map = (Map<?, ?>) value;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                validateImmutableRecursive(entry.getKey(), location + ".key", allowedValueTypes, visited);
                validateImmutableRecursive(
                        entry.getValue(), location + "[" + entry.getKey() + "]", allowedValueTypes, visited);
            }
            return;
        }

        if (isMutableCollectionOrMap(cls)
                || isCollectionsWrapper(cls)
                || value instanceof Collection<?>
                || value instanceof Map<?, ?>) {
            throw new IllegalStateException(formatContainerError(location, cls));
        }

        throw new IllegalStateException(formatDisallowedTypeError(location, cls));
    }

    private static String formatArrayError(String location, Class<?> arrayType) {
        return "Workflow state component '" + location + "' has array type " + arrayType.getName()
                + " (" + arrayType.getComponentType().getSimpleName()
                + "[]), which breaks structural value equality in Java records; use a Java record, "
                + "immutable List.of / Set.of / Map.of / copyOf collection, or register an immutable "
                + "value type via withAllowedValueTypes()";
    }

    private static String formatContainerError(String location, Class<?> cls) {
        return "Workflow state component '" + location + "' contains unsupported or mutable container type "
                + cls.getName()
                + "; use a Java record or an immutable List.of / Set.of / Map.of / copyOf collection "
                + "(or register a truly immutable value type via withAllowedValueTypes())";
    }

    private static String formatDisallowedTypeError(String location, Class<?> cls) {
        return "Workflow state component '" + location + "' has non-allowlisted type "
                + cls.getName()
                + "; workflow state may only contain primitives, boxed wrappers, String, enums, "
                + "BigDecimal, BigInteger, UUID, immutable java.time values, Optional, Java record types, "
                + "immutable List.of / Set.of / Map.of / copyOf collections, or exact types explicitly "
                + "registered via withAllowedValueTypes()";
    }

    private static Set<Class<?>> buildAlwaysAllowedExactTypes() {
        Set<Class<?>> types = new HashSet<>(List.of(
                Boolean.class,
                Byte.class,
                Short.class,
                Character.class,
                Integer.class,
                Long.class,
                Float.class,
                Double.class,
                String.class,
                BigDecimal.class,
                BigInteger.class,
                UUID.class,
                Instant.class,
                LocalDate.class,
                LocalTime.class,
                LocalDateTime.class,
                ZonedDateTime.class,
                OffsetDateTime.class,
                OffsetTime.class,
                Duration.class,
                Period.class,
                ZoneId.class,
                ZoneOffset.class,
                Year.class,
                YearMonth.class,
                MonthDay.class));
        try {
            types.add(Class.forName("java.time.ZoneRegion"));
        } catch (ClassNotFoundException ignored) {
            // Non-standard JDK without java.time.ZoneRegion
        }
        return Set.copyOf(types);
    }

    private static RecordComponentMeta[] getRecordComponents(Class<?> recordClass) {
        return RECORD_COMPONENT_CACHE.computeIfAbsent(recordClass, cls -> {
            RecordComponent[] components = cls.getRecordComponents();
            RecordComponentMeta[] metas = new RecordComponentMeta[components.length];
            for (int i = 0; i < components.length; i++) {
                MethodHandle accessor = SpecReflection.unreflectRecordAccessor(components[i].getAccessor());
                metas[i] = new RecordComponentMeta(
                        components[i].getName(), components[i].getType(), accessor);
            }
            return metas;
        });
    }
}
