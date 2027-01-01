package io.verity4j.core.engine;

import io.verity4j.core.annotation.Symmetric;
import io.verity4j.core.internal.CanonicalSerializer;
import io.verity4j.core.internal.SpecReflection;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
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
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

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
    private final Map<Enum<?>, String> constantToGroupKey;
    private final ConcurrentHashMap<Class<?>, RecordMeta> recordMetaCache = new ConcurrentHashMap<>();

    private SymmetryCanonicalizer(List<SymmetryGroup> groups) {
        this.groups = List.copyOf(groups);
        Set<Enum<?>> all = Collections.newSetFromMap(new IdentityHashMap<>());
        Map<Enum<?>, String> groupMap = new IdentityHashMap<>();
        for (SymmetryGroup g : this.groups) {
            String key = g.enumClass.getName() + "#" + g.groupName;
            for (Enum<?> member : g.members) {
                all.add(member);
                groupMap.put(member, key);
            }
        }
        this.allSymmetricConstants = all;
        this.constantToGroupKey = groupMap;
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

    /**
     * Checks whether there exists a single valid symmetry-group bijection {@code pi}
     * (permuting each {@code @Symmetric} group independently while keeping non-symmetric
     * values fixed) that jointly maps every element of {@code observedTuple} to the
     * corresponding element of {@code expectedTuple}.
     *
     * <p>Traverses arbitrary nested records (including states and {@code Effect} records),
     * {@link List}, {@link Set}, {@link Map}, and {@link Optional}, with full backtracking
     * across unordered collections.
     */
    boolean matchesUnderSymmetry(List<Object> observedTuple, List<Object> expectedTuple) {
        if (observedTuple == null || expectedTuple == null || observedTuple.size() != expectedTuple.size()) {
            return false;
        }
        if (!hasSymmetry()) {
            return Objects.equals(observedTuple, expectedTuple);
        }
        Map<Enum<?>, Enum<?>> forward = new IdentityHashMap<>();
        Map<Enum<?>, Enum<?>> reverse = new IdentityHashMap<>();
        return unifyListElements(observedTuple, expectedTuple, 0, forward, reverse, () -> true);
    }

    private boolean unifyPair(
            Object obs,
            Object exp,
            Map<Enum<?>, Enum<?>> forward,
            Map<Enum<?>, Enum<?>> reverse,
            BooleanSupplier continuation) {
        if (obs == null || exp == null) {
            return obs == null && exp == null && continuation.getAsBoolean();
        }
        if (obs instanceof Enum<?> oe) {
            if (!(exp instanceof Enum<?> ee)) {
                return false;
            }
            if (allSymmetricConstants.contains(oe)) {
                String obsGroup = constantToGroupKey.get(oe);
                String expGroup = constantToGroupKey.get(ee);
                if (!Objects.equals(obsGroup, expGroup)) {
                    return false;
                }
                Enum<?> existing = forward.get(oe);
                if (existing != null) {
                    return existing == ee && continuation.getAsBoolean();
                }
                if (reverse.containsKey(ee)) {
                    return false;
                }
                forward.put(oe, ee);
                reverse.put(ee, oe);
                if (continuation.getAsBoolean()) {
                    return true;
                }
                forward.remove(oe);
                reverse.remove(ee);
                return false;
            }
            return oe == ee && continuation.getAsBoolean();
        }
        if (obs instanceof Optional<?> oOpt) {
            if (!(exp instanceof Optional<?> eOpt)) {
                return false;
            }
            if (oOpt.isEmpty() || eOpt.isEmpty()) {
                return oOpt.isEmpty() == eOpt.isEmpty() && continuation.getAsBoolean();
            }
            return unifyPair(oOpt.get(), eOpt.get(), forward, reverse, continuation);
        }
        Class<?> cls = obs.getClass();
        if (cls.isRecord()) {
            if (cls != exp.getClass()) {
                return false;
            }
            RecordMeta meta = getRecordMeta(cls);
            return unifyRecordComponents(obs, exp, meta.accessors, 0, forward, reverse, continuation);
        }
        if (obs instanceof List<?> oList) {
            if (!(exp instanceof List<?> eList) || oList.size() != eList.size()) {
                return false;
            }
            return unifyListElements(oList, eList, 0, forward, reverse, continuation);
        }
        if (obs instanceof Set<?> oSet) {
            if (!(exp instanceof Set<?> eSet) || oSet.size() != eSet.size()) {
                return false;
            }
            if (oSet.isEmpty()) {
                return continuation.getAsBoolean();
            }
            Object[] obsArr = oSet.toArray();
            Object[] expArr = eSet.toArray();
            boolean[] used = new boolean[expArr.length];
            return unifySetElements(obsArr, expArr, used, 0, forward, reverse, continuation);
        }
        if (obs instanceof Map<?, ?> oMap) {
            if (!(exp instanceof Map<?, ?> eMap) || oMap.size() != eMap.size()) {
                return false;
            }
            if (oMap.isEmpty()) {
                return continuation.getAsBoolean();
            }
            Map.Entry<?, ?>[] obsEntries = oMap.entrySet().toArray(new Map.Entry<?, ?>[0]);
            Map.Entry<?, ?>[] expEntries = eMap.entrySet().toArray(new Map.Entry<?, ?>[0]);
            boolean[] used = new boolean[expEntries.length];
            return unifyMapEntries(obsEntries, expEntries, used, 0, forward, reverse, continuation);
        }
        if (exp instanceof Enum<?>
                || exp instanceof Optional<?>
                || exp instanceof List<?>
                || exp instanceof Set<?>
                || exp instanceof Map<?, ?>
                || exp.getClass().isRecord()) {
            return false;
        }
        return Objects.equals(obs, exp) && continuation.getAsBoolean();
    }

    private boolean unifyRecordComponents(
            Object obs,
            Object exp,
            MethodHandle[] accessors,
            int index,
            Map<Enum<?>, Enum<?>> forward,
            Map<Enum<?>, Enum<?>> reverse,
            BooleanSupplier continuation) {
        if (index == accessors.length) {
            return continuation.getAsBoolean();
        }
        Object obsVal = invokeAccessor(accessors[index], obs);
        Object expVal = invokeAccessor(accessors[index], exp);
        return unifyPair(
                obsVal,
                expVal,
                forward,
                reverse,
                () -> unifyRecordComponents(obs, exp, accessors, index + 1, forward, reverse, continuation));
    }

    private boolean unifyListElements(
            List<?> obsList,
            List<?> expList,
            int index,
            Map<Enum<?>, Enum<?>> forward,
            Map<Enum<?>, Enum<?>> reverse,
            BooleanSupplier continuation) {
        if (index == obsList.size()) {
            return continuation.getAsBoolean();
        }
        return unifyPair(
                obsList.get(index),
                expList.get(index),
                forward,
                reverse,
                () -> unifyListElements(obsList, expList, index + 1, forward, reverse, continuation));
    }

    private boolean unifySetElements(
            Object[] obsArr,
            Object[] expArr,
            boolean[] used,
            int index,
            Map<Enum<?>, Enum<?>> forward,
            Map<Enum<?>, Enum<?>> reverse,
            BooleanSupplier continuation) {
        if (index == obsArr.length) {
            return continuation.getAsBoolean();
        }
        Object obsElem = obsArr[index];
        if (obsElem instanceof Enum<?> oe && allSymmetricConstants.contains(oe)) {
            Enum<?> alreadyMapped = forward.get(oe);
            if (alreadyMapped != null) {
                for (int j = 0; j < expArr.length; j++) {
                    if (!used[j] && expArr[j] == alreadyMapped) {
                        used[j] = true;
                        if (unifySetElements(obsArr, expArr, used, index + 1, forward, reverse, continuation)) {
                            return true;
                        }
                        used[j] = false;
                        return false;
                    }
                }
                return false;
            }
        }
        for (int j = 0; j < expArr.length; j++) {
            if (used[j]) {
                continue;
            }
            used[j] = true;
            boolean ok = unifyPair(
                    obsElem,
                    expArr[j],
                    forward,
                    reverse,
                    () -> unifySetElements(obsArr, expArr, used, index + 1, forward, reverse, continuation));
            if (ok) {
                return true;
            }
            used[j] = false;
        }
        return false;
    }

    private boolean unifyMapEntries(
            Map.Entry<?, ?>[] obsEntries,
            Map.Entry<?, ?>[] expEntries,
            boolean[] used,
            int index,
            Map<Enum<?>, Enum<?>> forward,
            Map<Enum<?>, Enum<?>> reverse,
            BooleanSupplier continuation) {
        if (index == obsEntries.length) {
            return continuation.getAsBoolean();
        }
        Map.Entry<?, ?> obsEntry = obsEntries[index];
        for (int j = 0; j < expEntries.length; j++) {
            if (used[j]) {
                continue;
            }
            Map.Entry<?, ?> expEntry = expEntries[j];
            used[j] = true;
            boolean ok = unifyPair(
                    obsEntry.getKey(),
                    expEntry.getKey(),
                    forward,
                    reverse,
                    () -> unifyPair(
                            obsEntry.getValue(),
                            expEntry.getValue(),
                            forward,
                            reverse,
                            () -> unifyMapEntries(
                                    obsEntries, expEntries, used, index + 1, forward, reverse, continuation)));
            if (ok) {
                return true;
            }
            used[j] = false;
        }
        return false;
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
            for (MethodHandle accessor : meta.accessors) {
                collectEnumsInCanonicalOrder(invokeAccessor(accessor, value), out, seen);
            }
        } else if (value instanceof Set<?> set) {
            List<Object> sorted = new ArrayList<>(set);
            sorted.sort(Comparator.comparing(this::serializeSymmetryErased)
                    .thenComparing(CanonicalSerializer::serialize));
            for (Object elem : sorted) {
                collectEnumsInCanonicalOrder(elem, out, seen);
            }
        } else if (value instanceof List<?> list) {
            for (Object elem : list) {
                collectEnumsInCanonicalOrder(elem, out, seen);
            }
        } else if (value instanceof Map<?, ?> map) {
            List<Map.Entry<?, ?>> entries = new ArrayList<>(map.entrySet());
            entries.sort(Comparator.comparing(
                            (Map.Entry<?, ?> e) -> serializeSymmetryErased(e.getKey())
                                    + "=>" + serializeSymmetryErased(e.getValue()))
                    .thenComparing(e -> CanonicalSerializer.serialize(e.getKey())));
            for (Map.Entry<?, ?> entry : entries) {
                collectEnumsInCanonicalOrder(entry.getKey(), out, seen);
                collectEnumsInCanonicalOrder(entry.getValue(), out, seen);
            }
        }
    }

    /**
     * Symmetry-invariant structural signature replacing symmetric enum constant names with their
     * group identifier so heuristic ordering for groups exceeding 7! does not depend on pre-permutation
     * enum constant names.
     */
    private String serializeSymmetryErased(Object value) {
        StringBuilder sb = new StringBuilder();
        appendSymmetryErased(value, sb);
        return sb.toString();
    }

    private void appendSymmetryErased(Object value, StringBuilder sb) {
        if (value == null) {
            sb.append("NULL");
            return;
        }
        if (value instanceof Enum<?> e) {
            String groupKey = constantToGroupKey.get(e);
            if (groupKey != null) {
                sb.append("SYM(").append(groupKey).append(')');
            } else {
                sb.append("E(").append(e.getDeclaringClass().getName()).append('#').append(e.name()).append(')');
            }
            return;
        }
        if (value instanceof Optional<?> opt) {
            sb.append("OPT(");
            opt.ifPresent(v -> appendSymmetryErased(v, sb));
            sb.append(')');
            return;
        }
        Class<?> cls = value.getClass();
        if (cls.isRecord()) {
            sb.append("R:").append(cls.getName()).append('(');
            RecordMeta meta = getRecordMeta(cls);
            for (int i = 0; i < meta.accessors.length; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                appendSymmetryErased(invokeAccessor(meta.accessors[i], value), sb);
            }
            sb.append(')');
            return;
        }
        if (value instanceof Set<?> set) {
            List<String> elems = new ArrayList<>(set.size());
            for (Object elem : set) {
                elems.add(serializeSymmetryErased(elem));
            }
            Collections.sort(elems);
            sb.append("SET{").append(String.join(",", elems)).append('}');
            return;
        }
        if (value instanceof List<?> list) {
            sb.append("LIST[");
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                appendSymmetryErased(list.get(i), sb);
            }
            sb.append(']');
            return;
        }
        if (value instanceof Map<?, ?> map) {
            List<String> entries = new ArrayList<>(map.size());
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                entries.add(serializeSymmetryErased(entry.getKey()) + "=>" + serializeSymmetryErased(entry.getValue()));
            }
            Collections.sort(entries);
            sb.append("MAP{").append(String.join(",", entries)).append('}');
            return;
        }
        sb.append(CanonicalSerializer.serialize(value));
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
            for (MethodHandle accessor : meta.accessors) {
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
            MethodHandle[] accessors = new MethodHandle[components.length];
            for (int i = 0; i < components.length; i++) {
                paramTypes[i] = components[i].getType();
                accessors[i] = SpecReflection.unreflectRecordAccessor(components[i].getAccessor());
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

    private static Object invokeAccessor(MethodHandle accessor, Object target) {
        try {
            return accessor.invokeExact(target);
        } catch (RuntimeException re) {
            throw re;
        } catch (Error err) {
            throw err;
        } catch (Throwable t) {
            throw new IllegalStateException("Failed to invoke record accessor", t);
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

    private record RecordMeta(Constructor<?> constructor, MethodHandle[] accessors) {}

    private static final class BestCandidate<S> {
        S bestState;
        String bestKey;

        BestCandidate(S bestState, String bestKey) {
            this.bestState = bestState;
            this.bestKey = bestKey;
        }
    }
}
