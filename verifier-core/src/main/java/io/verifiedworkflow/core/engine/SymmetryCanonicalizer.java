package io.verifiedworkflow.core.engine;

import io.verifiedworkflow.core.annotation.Symmetric;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Partitioned symmetry canonicalizer discovering {@code @Symmetric(group = ...)} enum constants
 * reachable from a state record and mapping symmetric states to a unique canonical representative
 * using cross-JVM deterministic canonical serialization.
 */
public final class SymmetryCanonicalizer<S> {

    private static final SymmetryCanonicalizer<?> IDENTITY = new SymmetryCanonicalizer<>(List.of());
    private static final long EXACT_PERMUTATION_LIMIT = 5040L; // 7!

    private final List<SymmetryGroup> groups;
    private final Set<Enum<?>> allSymmetricConstants;
    private final ConcurrentHashMap<Class<?>, RecordMeta> recordMetaCache = new ConcurrentHashMap<>();

    private SymmetryCanonicalizer(List<SymmetryGroup> groups) {
        this.groups = List.copyOf(groups);
        Set<Enum<?>> all = Collections.newSetFromMap(new IdentityHashMap<>());
        for (SymmetryGroup g : this.groups) {
            all.addAll(g.members);
        }
        this.allSymmetricConstants = all;
    }

    @SuppressWarnings("unchecked")
    public static <S> SymmetryCanonicalizer<S> identity() {
        return (SymmetryCanonicalizer<S>) IDENTITY;
    }

    public static <S> SymmetryCanonicalizer<S> forStateClass(Class<S> stateClass) {
        if (stateClass == null || !stateClass.isRecord()) {
            return identity();
        }

        Map<GroupKey, List<Enum<?>>> discovered = new LinkedHashMap<>();
        Set<Type> visitedTypes = new HashSet<>();
        Set<Class<?>> visitedEnums = new HashSet<>();
        discoverTypes(stateClass, visitedTypes, visitedEnums, discovered);

        List<SymmetryGroup> validGroups = new ArrayList<>();
        for (Map.Entry<GroupKey, List<Enum<?>>> entry : discovered.entrySet()) {
            List<Enum<?>> members = new ArrayList<>(entry.getValue());
            if (members.size() >= 2) {
                members.sort(Comparator.comparing(Enum::name));
                validGroups.add(new SymmetryGroup(entry.getKey().enumClass, entry.getKey().groupName, List.copyOf(members)));
            }
        }
        if (validGroups.isEmpty()) {
            return identity();
        }
        validGroups.sort(Comparator.comparing((SymmetryGroup g) -> g.enumClass.getName())
                .thenComparing(g -> g.groupName));
        return new SymmetryCanonicalizer<>(validGroups);
    }

    public boolean hasSymmetry() {
        return !groups.isEmpty();
    }

    @SuppressWarnings("unchecked")
    public S canonicalize(S state) {
        if (!hasSymmetry() || state == null) {
            return state;
        }

        // Fast path: collect which symmetric enum constants actually appear in this state
        Set<Enum<?>> present = Collections.newSetFromMap(new IdentityHashMap<>());
        collectPresentSymmetricEnums(state, present);
        if (present.isEmpty()) {
            return state;
        }

        List<SymmetryGroup> activeGroups = new ArrayList<>(groups.size());
        long totalPermutations = 1L;
        boolean exceedsExactLimit = false;
        for (SymmetryGroup g : groups) {
            boolean touchesGroup = false;
            for (Enum<?> member : g.members) {
                if (present.contains(member)) {
                    touchesGroup = true;
                    break;
                }
            }
            if (touchesGroup) {
                activeGroups.add(g);
                long fact = factorialCapped(g.members.size(), EXACT_PERMUTATION_LIMIT + 1);
                if (fact > EXACT_PERMUTATION_LIMIT || totalPermutations > EXACT_PERMUTATION_LIMIT / fact) {
                    exceedsExactLimit = true;
                } else {
                    totalPermutations *= fact;
                }
            }
        }

        if (activeGroups.isEmpty()) {
            return state;
        }

        if (exceedsExactLimit) {
            Map<Enum<?>, Enum<?>> fallbackPerm = buildHeuristicPermutation(state, activeGroups);
            return (S) applyPermutation(state, fallbackPerm);
        }

        BestCandidate<S> best = new BestCandidate<>(state, CanonicalSerializer.serialize(state));
        Map<Enum<?>, Enum<?>> currentPerm = new IdentityHashMap<>();
        searchExactPermutations(state, activeGroups, 0, currentPerm, best);
        return best.bestState;
    }

    @SuppressWarnings("unchecked")
    private void searchExactPermutations(
            S originalState,
            List<SymmetryGroup> activeGroups,
            int groupIdx,
            Map<Enum<?>, Enum<?>> currentPerm,
            BestCandidate<S> best) {
        if (groupIdx == activeGroups.size()) {
            S permuted = (S) applyPermutation(originalState, currentPerm);
            String key = CanonicalSerializer.serialize(permuted);
            if (key.compareTo(best.bestKey) < 0) {
                best.bestKey = key;
                best.bestState = permuted;
            }
            return;
        }

        SymmetryGroup group = activeGroups.get(groupIdx);
        List<Enum<?>> members = group.members;
        Enum<?>[] permArray = members.toArray(new Enum<?>[0]);
        permuteGroup(originalState, activeGroups, groupIdx, members, permArray, 0, currentPerm, best);
    }

    private void permuteGroup(
            S originalState,
            List<SymmetryGroup> activeGroups,
            int groupIdx,
            List<Enum<?>> originalMembers,
            Enum<?>[] permArray,
            int pos,
            Map<Enum<?>, Enum<?>> currentPerm,
            BestCandidate<S> best) {
        if (pos == permArray.length) {
            for (int i = 0; i < originalMembers.size(); i++) {
                currentPerm.put(originalMembers.get(i), permArray[i]);
            }
            searchExactPermutations(originalState, activeGroups, groupIdx + 1, currentPerm, best);
            return;
        }
        for (int i = pos; i < permArray.length; i++) {
            swap(permArray, pos, i);
            permuteGroup(originalState, activeGroups, groupIdx, originalMembers, permArray, pos + 1, currentPerm, best);
            swap(permArray, pos, i);
        }
    }

    private static void swap(Enum<?>[] arr, int i, int j) {
        Enum<?> tmp = arr[i];
        arr[i] = arr[j];
        arr[j] = tmp;
    }

    private Map<Enum<?>, Enum<?>> buildHeuristicPermutation(S state, List<SymmetryGroup> activeGroups) {
        List<Enum<?>> appearanceOrder = new ArrayList<>();
        Set<Enum<?>> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        collectEnumsInCanonicalOrder(state, appearanceOrder, seen);

        Map<Enum<?>, Enum<?>> perm = new IdentityHashMap<>();
        for (SymmetryGroup g : activeGroups) {
            List<Enum<?>> orderedPresent = new ArrayList<>();
            for (Enum<?> e : appearanceOrder) {
                if (g.memberSet.contains(e)) {
                    orderedPresent.add(e);
                }
            }
            for (Enum<?> m : g.members) {
                if (!seen.contains(m)) {
                    orderedPresent.add(m);
                }
            }
            for (int i = 0; i < g.members.size(); i++) {
                perm.put(orderedPresent.get(i), g.members.get(i));
            }
        }
        return perm;
    }

    private void collectEnumsInCanonicalOrder(Object value, List<Enum<?>> out, Set<Enum<?>> seen) {
        if (value == null) {
            return;
        }
        if (value instanceof Enum<?> e) {
            if (allSymmetricConstants.contains(e) && seen.add(e)) {
                out.add(e);
            }
            return;
        }
        if (value instanceof Optional<?> opt) {
            opt.ifPresent(v -> collectEnumsInCanonicalOrder(v, out, seen));
            return;
        }
        Class<?> cls = value.getClass();
        if (cls.isRecord()) {
            RecordMeta meta = getRecordMeta(cls);
            for (Method accessor : meta.accessors) {
                collectEnumsInCanonicalOrder(invokeAccessor(accessor, value), out, seen);
            }
        } else if (value instanceof Set<?> set) {
            List<Object> sorted = new ArrayList<>(set);
            sorted.sort(Comparator.comparing(CanonicalSerializer::serialize));
            for (Object elem : sorted) {
                collectEnumsInCanonicalOrder(elem, out, seen);
            }
        } else if (value instanceof List<?> list) {
            for (Object elem : list) {
                collectEnumsInCanonicalOrder(elem, out, seen);
            }
        } else if (value instanceof Map<?, ?> map) {
            List<Map.Entry<?, ?>> entries = new ArrayList<>(map.entrySet());
            entries.sort(Comparator.comparing(e -> CanonicalSerializer.serialize(e.getKey())));
            for (Map.Entry<?, ?> entry : entries) {
                collectEnumsInCanonicalOrder(entry.getKey(), out, seen);
                collectEnumsInCanonicalOrder(entry.getValue(), out, seen);
            }
        }
    }

    private void collectPresentSymmetricEnums(Object value, Set<Enum<?>> out) {
        if (value == null) {
            return;
        }
        if (value instanceof Enum<?> e) {
            if (allSymmetricConstants.contains(e)) {
                out.add(e);
            }
            return;
        }
        if (value instanceof Optional<?> opt) {
            opt.ifPresent(v -> collectPresentSymmetricEnums(v, out));
            return;
        }
        Class<?> cls = value.getClass();
        if (cls.isRecord()) {
            RecordMeta meta = getRecordMeta(cls);
            for (Method accessor : meta.accessors) {
                collectPresentSymmetricEnums(invokeAccessor(accessor, value), out);
            }
        } else if (value instanceof Collection<?> col) {
            for (Object elem : col) {
                collectPresentSymmetricEnums(elem, out);
            }
        } else if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                collectPresentSymmetricEnums(entry.getKey(), out);
                collectPresentSymmetricEnums(entry.getValue(), out);
            }
        }
    }

    private Object applyPermutation(Object value, Map<Enum<?>, Enum<?>> perm) {
        if (value == null) {
            return null;
        }
        if (value instanceof Enum<?> e) {
            Enum<?> mapped = perm.get(e);
            return mapped != null ? mapped : e;
        }
        if (value instanceof Optional<?> opt) {
            if (opt.isEmpty()) {
                return opt;
            }
            Object inner = opt.get();
            Object mapped = applyPermutation(inner, perm);
            return mapped == inner ? opt : Optional.of(mapped);
        }

        Class<?> cls = value.getClass();
        if (cls.isRecord()) {
            RecordMeta meta = getRecordMeta(cls);
            Object[] args = new Object[meta.accessors.length];
            boolean changed = false;
            for (int i = 0; i < meta.accessors.length; i++) {
                Object orig = invokeAccessor(meta.accessors[i], value);
                Object mapped = applyPermutation(orig, perm);
                args[i] = mapped;
                if (mapped != orig) {
                    changed = true;
                }
            }
            if (!changed) {
                return value;
            }
            try {
                return meta.constructor.newInstance(args);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Failed to reconstruct permuted record " + cls.getName(), e);
            }
        }

        if (value instanceof Set<?> set) {
            if (set.isEmpty()) {
                return set;
            }
            boolean changed = false;
            boolean hasNull = false;
            Set<Object> result = new LinkedHashSet<>(set.size() * 2);
            for (Object elem : set) {
                Object mapped = applyPermutation(elem, perm);
                if (mapped != elem) {
                    changed = true;
                }
                if (mapped == null) {
                    hasNull = true;
                }
                result.add(mapped);
            }
            if (!changed) {
                return set;
            }
            return hasNull ? Collections.unmodifiableSet(result) : Set.copyOf(result);
        }

        if (value instanceof List<?> list) {
            if (list.isEmpty()) {
                return list;
            }
            boolean changed = false;
            boolean hasNull = false;
            List<Object> result = new ArrayList<>(list.size());
            for (Object elem : list) {
                Object mapped = applyPermutation(elem, perm);
                if (mapped != elem) {
                    changed = true;
                }
                if (mapped == null) {
                    hasNull = true;
                }
                result.add(mapped);
            }
            if (!changed) {
                return list;
            }
            return hasNull ? Collections.unmodifiableList(result) : List.copyOf(result);
        }

        if (value instanceof Map<?, ?> map) {
            if (map.isEmpty()) {
                return map;
            }
            boolean changed = false;
            boolean hasNull = false;
            Map<Object, Object> result = new LinkedHashMap<>(map.size() * 2);
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                Object origK = entry.getKey();
                Object origV = entry.getValue();
                Object mappedK = applyPermutation(origK, perm);
                Object mappedV = applyPermutation(origV, perm);
                if (mappedK != origK || mappedV != origV) {
                    changed = true;
                }
                if (mappedK == null || mappedV == null) {
                    hasNull = true;
                }
                result.put(mappedK, mappedV);
            }
            if (!changed) {
                return map;
            }
            return hasNull ? Collections.unmodifiableMap(result) : Map.copyOf(result);
        }

        return value;
    }

    private RecordMeta getRecordMeta(Class<?> recordClass) {
        return recordMetaCache.computeIfAbsent(recordClass, cls -> {
            RecordComponent[] components = cls.getRecordComponents();
            Class<?>[] paramTypes = new Class<?>[components.length];
            Method[] accessors = new Method[components.length];
            for (int i = 0; i < components.length; i++) {
                paramTypes[i] = components[i].getType();
                Method acc = components[i].getAccessor();
                acc.setAccessible(true);
                accessors[i] = acc;
            }
            try {
                Constructor<?> ctor = cls.getDeclaredConstructor(paramTypes);
                ctor.setAccessible(true);
                return new RecordMeta(ctor, accessors);
            } catch (NoSuchMethodException e) {
                throw new IllegalStateException("Cannot find canonical constructor for record " + cls.getName(), e);
            }
        });
    }

    private static Object invokeAccessor(Method accessor, Object target) {
        try {
            return accessor.invoke(target);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Failed to invoke record accessor " + accessor.getName(), e);
        }
    }

    private static void discoverTypes(
            Type type,
            Set<Type> visitedTypes,
            Set<Class<?>> visitedEnums,
            Map<GroupKey, List<Enum<?>>> discovered) {
        if (type == null || !visitedTypes.add(type)) {
            return;
        }
        if (type instanceof Class<?> cls) {
            if (cls.isEnum()) {
                inspectEnum(cls, visitedEnums, discovered);
            } else if (cls.isRecord()) {
                for (RecordComponent rc : cls.getRecordComponents()) {
                    discoverTypes(rc.getGenericType(), visitedTypes, visitedEnums, discovered);
                }
            } else if (cls.isArray()) {
                discoverTypes(cls.getComponentType(), visitedTypes, visitedEnums, discovered);
            }
        } else if (type instanceof ParameterizedType pt) {
            discoverTypes(pt.getRawType(), visitedTypes, visitedEnums, discovered);
            for (Type arg : pt.getActualTypeArguments()) {
                discoverTypes(arg, visitedTypes, visitedEnums, discovered);
            }
        } else if (type instanceof WildcardType wt) {
            for (Type b : wt.getUpperBounds()) {
                discoverTypes(b, visitedTypes, visitedEnums, discovered);
            }
            for (Type b : wt.getLowerBounds()) {
                discoverTypes(b, visitedTypes, visitedEnums, discovered);
            }
        } else if (type instanceof GenericArrayType gat) {
            discoverTypes(gat.getGenericComponentType(), visitedTypes, visitedEnums, discovered);
        } else if (type instanceof TypeVariable<?> tv) {
            for (Type b : tv.getBounds()) {
                discoverTypes(b, visitedTypes, visitedEnums, discovered);
            }
        }
    }

    private static void inspectEnum(
            Class<?> enumClass,
            Set<Class<?>> visitedEnums,
            Map<GroupKey, List<Enum<?>>> discovered) {
        if (!visitedEnums.add(enumClass)) {
            return;
        }
        Object[] constants = enumClass.getEnumConstants();
        if (constants == null) {
            return;
        }
        for (Object obj : constants) {
            Enum<?> constant = (Enum<?>) obj;
            try {
                Field field = enumClass.getField(constant.name());
                Symmetric ann = field.getAnnotation(Symmetric.class);
                if (ann != null) {
                    GroupKey key = new GroupKey(enumClass, ann.group());
                    discovered.computeIfAbsent(key, k -> new ArrayList<>()).add(constant);
                }
            } catch (NoSuchFieldException ignored) {
                // Should not happen for enum constants
            }
        }
    }

    private static long factorialCapped(int n, long cap) {
        long res = 1L;
        for (int i = 2; i <= n; i++) {
            res *= i;
            if (res >= cap) {
                return cap;
            }
        }
        return res;
    }

    private record GroupKey(Class<?> enumClass, String groupName) {}

    private static final class SymmetryGroup {
        final Class<?> enumClass;
        final String groupName;
        final List<Enum<?>> members;
        final Set<Enum<?>> memberSet;

        SymmetryGroup(Class<?> enumClass, String groupName, List<Enum<?>> members) {
            this.enumClass = enumClass;
            this.groupName = groupName;
            this.members = members;
            Set<Enum<?>> set = Collections.newSetFromMap(new IdentityHashMap<>());
            set.addAll(members);
            this.memberSet = set;
        }
    }

    private record RecordMeta(Constructor<?> constructor, Method[] accessors) {}

    private static final class BestCandidate<S> {
        S bestState;
        String bestKey;

        BestCandidate(S bestState, String bestKey) {
            this.bestState = bestState;
            this.bestKey = bestKey;
        }
    }
}
