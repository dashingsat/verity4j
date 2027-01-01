package io.verity4j.core.engine;

import io.verity4j.core.effect.Effect;
import io.verity4j.core.internal.CanonicalSerializer;
import io.verity4j.core.internal.SpecReflection;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class StateGraph<S> {

    private final List<S> initialStates;
    private final Map<S, Integer> stateIds;
    private final List<S> statesById;
    private final Map<Integer, List<TransitionEdge<S>>> outgoing;
    private final Map<Integer, TransitionEdge<S>> parentEdge;
    private final SymmetryCanonicalizer<S> canonicalizer;
    private final Set<Class<? extends Effect>> emittedEffectTypes;
    private final Set<Class<? extends Effect>> deadEffectTypes;
    private final Map<TransitionEdge<S>, S> rawToStates;

    /** Convenience 5-arg constructor (single initial state, no symmetry). */
    public StateGraph(
            S initialState,
            Map<S, Integer> stateIds,
            List<S> statesById,
            Map<Integer, List<TransitionEdge<S>>> outgoing,
            Map<Integer, TransitionEdge<S>> parentEdge) {
        this(
                initialState == null ? List.of() : List.of(initialState),
                stateIds,
                statesById,
                outgoing,
                parentEdge,
                null,
                null,
                Set.of(),
                null);
    }

    /** Multi-initial-state + optional symmetry canonicalizer constructor. */
    public StateGraph(
            List<S> initialStates,
            Map<S, Integer> stateIds,
            List<S> statesById,
            Map<Integer, List<TransitionEdge<S>>> outgoing,
            Map<Integer, TransitionEdge<S>> parentEdge,
            SymmetryCanonicalizer<S> canonicalizer) {
        this(
                initialStates,
                stateIds,
                statesById,
                outgoing,
                parentEdge,
                canonicalizer,
                null,
                Set.of(),
                null);
    }

    StateGraph(
            List<S> initialStates,
            Map<S, Integer> stateIds,
            List<S> statesById,
            Map<Integer, List<TransitionEdge<S>>> outgoing,
            Map<Integer, TransitionEdge<S>> parentEdge,
            SymmetryCanonicalizer<S> canonicalizer,
            Map<TransitionEdge<S>, S> rawToStates) {
        this(
                initialStates,
                stateIds,
                statesById,
                outgoing,
                parentEdge,
                canonicalizer,
                null,
                Set.of(),
                rawToStates);
    }

    private StateGraph(
            List<S> initialStates,
            Map<S, Integer> stateIds,
            List<S> statesById,
            Map<Integer, List<TransitionEdge<S>>> outgoing,
            Map<Integer, TransitionEdge<S>> parentEdge,
            SymmetryCanonicalizer<S> canonicalizer,
            Set<Class<? extends Effect>> emittedEffectTypes,
            Set<Class<? extends Effect>> deadEffectTypes,
            Map<TransitionEdge<S>, S> rawToStates) {
        this.initialStates = initialStates == null ? List.of() : List.copyOf(initialStates);
        this.stateIds = stateIds;
        this.statesById = statesById;
        this.outgoing = outgoing;
        this.parentEdge = parentEdge;
        this.canonicalizer = canonicalizer;
        this.emittedEffectTypes = emittedEffectTypes == null
                ? (outgoing == null || statesById == null
                        ? Set.of()
                        : DeadEffectAuditor.collectEmittedEffects(this))
                : Collections.unmodifiableSet(new LinkedHashSet<>(emittedEffectTypes));
        this.deadEffectTypes = deadEffectTypes == null
                ? Set.of()
                : Collections.unmodifiableSet(new LinkedHashSet<>(deadEffectTypes));
        if (rawToStates == null || rawToStates.isEmpty()) {
            this.rawToStates = Collections.emptyMap();
        } else {
            IdentityHashMap<TransitionEdge<S>, S> copy = new IdentityHashMap<>(rawToStates.size());
            copy.putAll(rawToStates);
            this.rawToStates = copy;
        }
    }

    StateGraph<S> withEffectAudit(
            Set<Class<? extends Effect>> emittedEffectTypes,
            Set<Class<? extends Effect>> deadEffectTypes) {
        return new StateGraph<>(
                initialStates,
                stateIds,
                statesById,
                outgoing,
                parentEdge,
                canonicalizer,
                emittedEffectTypes,
                deadEffectTypes,
                rawToStates);
    }

    /**
     * Returns the pre-canonicalization destination state for the given transition edge when
     * symmetry reduction is active, falling back to {@link TransitionEdge#toState()} otherwise.
     */
    S rawToState(TransitionEdge<S> edge) {
        if (edge == null) {
            return null;
        }
        if (rawToStates.isEmpty()) {
            return edge.toState();
        }
        S raw = rawToStates.get(edge);
        return raw != null ? raw : edge.toState();
    }

    public Set<Class<? extends Effect>> emittedEffectTypes() {
        return emittedEffectTypes;
    }

    public Set<Class<? extends Effect>> deadEffectTypes() {
        return deadEffectTypes;
    }

    public S initialState() {
        return initialStates.isEmpty() ? null : initialStates.get(0);
    }

    public List<S> initialStates() {
        return initialStates;
    }

    public boolean isInitialState(S state) {
        return state != null && initialStates.contains(state);
    }

    public SymmetryCanonicalizer<S> canonicalizer() {
        return canonicalizer;
    }

    /**
     * Computes a deterministic 64-character lowercase hexadecimal SHA-256 fingerprint over
     * the canonical representation of initial states, statesById, and all transition edges.
     */
    public String fingerprint() {
        StringBuilder payload = new StringBuilder();

        // 1. Canonical initial states (sorted canonically)
        List<String> canonicalInits = new ArrayList<>(initialStates.size());
        for (S init : initialStates) {
            canonicalInits.add(CanonicalSerializer.serialize(init));
        }
        Collections.sort(canonicalInits);
        payload.append("INITS[");
        for (int i = 0; i < canonicalInits.size(); i++) {
            if (i > 0) {
                payload.append(',');
            }
            payload.append(canonicalInits.get(i));
        }
        payload.append("]\n");

        // 2. Canonical statesById
        payload.append("STATES[");
        if (statesById != null) {
            for (int id = 0; id < statesById.size(); id++) {
                if (id > 0) {
                    payload.append(',');
                }
                payload.append(id).append('=').append(CanonicalSerializer.serialize(statesById.get(id)));
            }
        }
        payload.append("]\n");

        // 3. Canonical transition edges (sorted deterministically)
        List<String> canonicalEdges = new ArrayList<>();
        if (statesById != null) {
            for (int id = 0; id < statesById.size(); id++) {
                for (TransitionEdge<S> edge : outgoing(id)) {
                    String edgeStr = edge.fromId()
                            + "|" + CanonicalSerializer.serialize(edge.actionName())
                            + "|" + CanonicalSerializer.serialize(edge.args())
                            + "|" + edge.toId()
                            + "|" + CanonicalSerializer.serialize(edge.fairGroup())
                            + "|" + CanonicalSerializer.serialize(edge.fairness())
                            + "|" + CanonicalSerializer.serialize(
                                    edge.effects() == null ? List.of() : edge.effects());
                    canonicalEdges.add(edgeStr);
                }
            }
        }
        Collections.sort(canonicalEdges);
        payload.append("EDGES[");
        for (int i = 0; i < canonicalEdges.size(); i++) {
            if (i > 0) {
                payload.append('\n');
            }
            payload.append(canonicalEdges.get(i));
        }
        payload.append("]\n");

        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(payload.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }

    public Map<S, Integer> stateIds() {
        return stateIds;
    }

    public List<S> statesById() {
        return statesById;
    }

    public List<TransitionEdge<S>> outgoing(int stateId) {
        return outgoing.getOrDefault(stateId, List.of());
    }

    public List<TransitionEdge<S>> outgoing(S state) {
        Integer id = stateIds.get(state);
        return id == null ? List.of() : outgoing(id);
    }

    public TransitionEdge<S> parentEdge(int stateId) {
        return parentEdge.get(stateId);
    }

    public boolean containsState(S state) {
        return stateIds.containsKey(state);
    }

    public int distinctStates() {
        return statesById.size();
    }

    public int totalTransitions() {
        return outgoing.values().stream().mapToInt(List::size).sum();
    }

    public String toMermaidDiagram() {
        StringBuilder sb = new StringBuilder();
        sb.append("stateDiagram-v2\n");
        if (statesById == null || statesById.isEmpty()) {
            return sb.toString();
        }

        Set<String> initLines = new LinkedHashSet<>();
        for (S init : initialStates) {
            Integer initId = stateIds != null ? stateIds.get(init) : null;
            String initLabel = nodeLabel(init, initId == null ? 0 : initId);
            initLines.add("    [*] --> " + initLabel);
        }
        for (String line : initLines) {
            sb.append(line).append('\n');
        }

        Set<String> transitions = new LinkedHashSet<>();
        for (int id = 0; id < statesById.size(); id++) {
            for (TransitionEdge<S> edge : outgoing(id)) {
                String from = nodeLabel(edge.fromState(), edge.fromId());
                String to = nodeLabel(edge.toState(), edge.toId());
                String action = sanitizeEdgeLabel(edge.actionName());
                transitions.add("    " + from + " --> " + to + " : " + action);
            }
        }

        for (String line : transitions) {
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    private static String nodeLabel(Object state, int stateId) {
        if (state == null) {
            return "S" + stateId;
        }
        Class<?> cls = state.getClass();
        if (cls.isRecord()) {
            RecordComponent[] components = cls.getRecordComponents();
            RecordComponent chosen = findLabelComponent(components);
            if (chosen != null) {
                try {
                    MethodHandle accessor = SpecReflection.unreflectRecordAccessor(chosen.getAccessor());
                    Object val = accessor.invokeExact(state);
                    if (val != null) {
                        return sanitizeNodeId(String.valueOf(val));
                    }
                } catch (Throwable ignored) {
                    // Fall through to default label
                }
            }
        }
        return "S" + stateId;
    }

    private static RecordComponent findLabelComponent(RecordComponent[] components) {
        if (components == null || components.length == 0) {
            return null;
        }
        for (String preferred : List.of("phase", "stage", "status", "state")) {
            for (RecordComponent rc : components) {
                if (rc.getName().equalsIgnoreCase(preferred)) {
                    return rc;
                }
            }
        }
        return null;
    }

    private static String sanitizeNodeId(String raw) {
        String cleaned = raw.replaceAll("[^A-Za-z0-9_]", "_");
        if (cleaned.isEmpty() || (!Character.isLetter(cleaned.charAt(0)) && cleaned.charAt(0) != '_')) {
            return "S_" + cleaned;
        }
        return cleaned;
    }

    private static String sanitizeEdgeLabel(String raw) {
        if (raw == null || raw.isBlank()) {
            return "step";
        }
        return raw.replaceAll("[\\r\\n:\\[\\]]", "_").trim();
    }
}
