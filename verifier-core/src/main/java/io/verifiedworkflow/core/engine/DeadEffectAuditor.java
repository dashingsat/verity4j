package io.verifiedworkflow.core.engine;

import io.verifiedworkflow.core.annotation.Action;
import io.verifiedworkflow.core.effect.Effect;
import io.verifiedworkflow.core.effect.StepResult;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Audits sealed Effect hierarchies returned by @Action methods to detect dead (never-emitted)
 * permitted leaf effect subtypes across all reachable transitions in a StateGraph.
 */
public final class DeadEffectAuditor {

    private DeadEffectAuditor() {}

    public record AuditResult(
            Set<Class<? extends Effect>> declaredLeafEffects,
            Set<Class<? extends Effect>> emittedEffects,
            Set<Class<? extends Effect>> deadEffects,
            List<Violation> violations) {}

    public static AuditResult audit(Object specInstance, StateGraph<?> graph) {
        if (specInstance == null) {
            throw new IllegalArgumentException("specInstance must not be null");
        }
        if (graph == null) {
            throw new IllegalArgumentException("graph must not be null");
        }

        Set<Class<? extends Effect>> emitted = collectEmittedEffects(graph);
        Set<Class<? extends Effect>> declared = collectDeclaredSealedLeafEffects(specInstance.getClass());

        List<Class<? extends Effect>> deadList = new ArrayList<>();
        for (Class<? extends Effect> leaf : declared) {
            if (!emitted.contains(leaf)) {
                deadList.add(leaf);
            }
        }
        deadList.sort(Comparator.comparing(Class::getName));
        Set<Class<? extends Effect>> dead = Collections.unmodifiableSet(new LinkedHashSet<>(deadList));

        List<Violation> violations = new ArrayList<>(deadList.size());
        for (Class<? extends Effect> deadClass : deadList) {
            violations.add(new Violation(
                    Violation.Kind.DEAD_EFFECT,
                    deadClass.getSimpleName(),
                    "Dead effect: sealed Effect subtype '" + deadClass.getName()
                            + "' is declared on an @Action StepResult but never emitted on any reachable transition",
                    null,
                    List.of()));
        }

        return new AuditResult(declared, emitted, dead, List.copyOf(violations));
    }

    static Set<Class<? extends Effect>> collectEmittedEffects(StateGraph<?> graph) {
        if (graph == null || graph.statesById() == null) {
            return Set.of();
        }
        List<Class<? extends Effect>> found = new ArrayList<>();
        Set<Class<? extends Effect>> seen = new HashSet<>();
        int count = graph.distinctStates();
        for (int id = 0; id < count; id++) {
            for (TransitionEdge<?> edge : graph.outgoing(id)) {
                List<? extends Effect> effects = edge.effects();
                if (effects == null || effects.isEmpty()) {
                    continue;
                }
                for (Effect eff : effects) {
                    if (eff != null) {
                        @SuppressWarnings("unchecked")
                        Class<? extends Effect> effClass = (Class<? extends Effect>) eff.getClass();
                        if (seen.add(effClass)) {
                            found.add(effClass);
                        }
                    }
                }
            }
        }
        found.sort(Comparator.comparing(Class::getName));
        return Collections.unmodifiableSet(new LinkedHashSet<>(found));
    }

    private static Set<Class<? extends Effect>> collectDeclaredSealedLeafEffects(Class<?> specClass) {
        Set<Class<?>> visited = new HashSet<>();
        List<Class<? extends Effect>> leaves = new ArrayList<>();
        Set<Class<? extends Effect>> leafSet = new HashSet<>();

        Class<?> current = specClass;
        while (current != null && current != Object.class) {
            for (Method m : current.getDeclaredMethods()) {
                if (m.isSynthetic() || m.isBridge() || !m.isAnnotationPresent(Action.class)) {
                    continue;
                }
                Class<?> effectClass = extractEffectReturnType(m.getGenericReturnType());
                if (effectClass != null
                        && Effect.class.isAssignableFrom(effectClass)
                        && effectClass.isSealed()) {
                    collectSealedLeaves(effectClass, visited, leafSet, leaves);
                }
            }
            current = current.getSuperclass();
        }

        leaves.sort(Comparator.comparing(Class::getName));
        return Collections.unmodifiableSet(new LinkedHashSet<>(leaves));
    }

    private static Class<?> extractEffectReturnType(Type genericReturnType) {
        if (!(genericReturnType instanceof ParameterizedType pt)) {
            return null;
        }
        if (!(pt.getRawType() instanceof Class<?> raw) || !StepResult.class.isAssignableFrom(raw)) {
            return null;
        }
        Type[] typeArgs = pt.getActualTypeArguments();
        if (typeArgs.length < 2) {
            return null;
        }
        Type effectArg = typeArgs[1];
        if (effectArg instanceof Class<?> cls) {
            return cls;
        }
        if (effectArg instanceof ParameterizedType nestedPt && nestedPt.getRawType() instanceof Class<?> rawEff) {
            return rawEff;
        }
        return null;
    }

    private static void collectSealedLeaves(
            Class<?> cls,
            Set<Class<?>> visited,
            Set<Class<? extends Effect>> leafSet,
            List<Class<? extends Effect>> leaves) {
        if (cls == null || !visited.add(cls)) {
            return;
        }
        if (cls.isSealed()) {
            Class<?>[] permitted = cls.getPermittedSubclasses();
            if (permitted != null) {
                for (Class<?> sub : permitted) {
                    collectSealedLeaves(sub, visited, leafSet, leaves);
                }
            }
        } else if (Effect.class.isAssignableFrom(cls)
                && !cls.isInterface()
                && !Modifier.isAbstract(cls.getModifiers())) {
            @SuppressWarnings("unchecked")
            Class<? extends Effect> leaf = (Class<? extends Effect>) cls;
            if (leafSet.add(leaf)) {
                leaves.add(leaf);
            }
        }
    }
}
