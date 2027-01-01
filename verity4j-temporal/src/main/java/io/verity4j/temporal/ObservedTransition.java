package io.verity4j.temporal;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.ObservedStep;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Jackson-serializable audit record emitted by Temporal workflows via {@code @QueryMethod}.
 *
 * <p>Stores action arguments as string-serialized values ({@link #getArgs()}), which is
 * compatible with {@code ConformanceOptions.defaults()} (where {@code verifyArgs = false} and
 * emitted effects are verified). Callers using {@code ConformanceOptions.strict()} (where
 * {@code verifyArgs = true}) must supply typed {@link ObservedStep#args()} matching the verified
 * specification's parameter types.
 *
 * <p>Emitted {@link Effect} instances are captured as ordered {@link SerializedEffect} entries
 * ({@code typeName}, {@code payloadJson}) so plain Java {@link Effect} records require zero
 * Jackson annotations.
 */
public final class ObservedTransition {

    /**
     * Immutable wire representation of a single emitted {@link Effect} serialized as its
     * runtime type identifier and JSON payload.
     *
     * @param typeName runtime class name (or simple name) identifying the effect subtype
     * @param payloadJson JSON serialization of the effect payload
     */
    public record SerializedEffect(
            @JsonProperty("typeName") String typeName,
            @JsonProperty("payloadJson") String payloadJson) {

        @JsonCreator
        public SerializedEffect(
                @JsonProperty("typeName") String typeName,
                @JsonProperty("payloadJson") String payloadJson) {
            this.typeName = typeName;
            this.payloadJson = payloadJson;
        }
    }

    private String actionName;
    private List<String> args;
    private String stateJson;
    private String note;
    private List<SerializedEffect> emittedEffects;

    public ObservedTransition() {
        this.args = Collections.emptyList();
        this.note = "";
        this.emittedEffects = Collections.emptyList();
    }

    public ObservedTransition(
            String actionName,
            List<String> args,
            String stateJson,
            String note) {
        this(actionName, args, stateJson, note, Collections.emptyList());
    }

    @JsonCreator
    public ObservedTransition(
            @JsonProperty("actionName") String actionName,
            @JsonProperty("args") List<String> args,
            @JsonProperty("stateJson") String stateJson,
            @JsonProperty("note") String note,
            @JsonProperty("emittedEffects") List<SerializedEffect> emittedEffects) {
        this.actionName = actionName;
        this.args = args == null ? Collections.emptyList() : List.copyOf(args);
        this.stateJson = stateJson;
        this.note = note == null ? "" : note;
        this.emittedEffects = emittedEffects == null
                ? Collections.emptyList()
                : List.copyOf(emittedEffects);
    }

    public static ObservedTransition from(
            String actionName,
            List<?> args,
            Object state,
            String note,
            ObjectMapper mapper) {
        return from(actionName, args, state, Collections.emptyList(), note, mapper);
    }

    public static ObservedTransition from(
            String actionName,
            List<?> args,
            Object state,
            List<? extends Effect> emittedEffects,
            String note,
            ObjectMapper mapper) {
        if (mapper == null) {
            throw new IllegalArgumentException("mapper must not be null");
        }
        if (state == null) {
            throw new IllegalArgumentException("state must not be null");
        }
        List<String> normalizedArgs = args == null
                ? Collections.emptyList()
                : args.stream().map(String::valueOf).toList();
        String serializedState;
        try {
            serializedState = mapper.writeValueAsString(state);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(
                    "Failed to serialize state to JSON for action '" + actionName + "'", e);
        }

        List<SerializedEffect> serializedEffects;
        if (emittedEffects == null || emittedEffects.isEmpty()) {
            serializedEffects = Collections.emptyList();
        } else {
            List<SerializedEffect> list = new ArrayList<>(emittedEffects.size());
            for (int i = 0; i < emittedEffects.size(); i++) {
                Effect effect = emittedEffects.get(i);
                if (effect == null) {
                    throw new IllegalArgumentException(
                            "emittedEffects must not contain null elements (null at index " + i
                                    + " for action '" + actionName + "')");
                }
                String payloadJson;
                try {
                    payloadJson = mapper.writeValueAsString(effect);
                } catch (JsonProcessingException e) {
                    throw new IllegalArgumentException(
                            "Failed to serialize effect " + effect.getClass().getName()
                                    + " to JSON for action '" + actionName + "'",
                            e);
                }
                list.add(new SerializedEffect(effect.getClass().getName(), payloadJson));
            }
            serializedEffects = List.copyOf(list);
        }

        return new ObservedTransition(
                actionName,
                normalizedArgs,
                serializedState,
                note == null ? "" : note,
                serializedEffects);
    }

    public <S> ObservedStep<S> toObservedStep(ObjectMapper mapper, Class<S> stateClass) {
        S state = deserializeState(mapper, stateClass);
        List<Object> stepArgs = args == null ? List.of() : List.<Object>copyOf(args);
        String normalizedNote = note == null ? "" : note;
        return ObservedStep.of(actionName, stepArgs, state, normalizedNote);
    }

    public <S> ObservedStep<S> toObservedStep(
            ObjectMapper mapper,
            Class<S> stateClass,
            Map<String, Class<? extends Effect>> effectTypes) {
        if (effectTypes == null) {
            throw new IllegalArgumentException("effectTypes must not be null");
        }
        S state = deserializeState(mapper, stateClass);
        List<Effect> reconstructedEffects = deserializeEffects(mapper, effectTypes, true);
        List<Object> stepArgs = args == null ? List.of() : List.<Object>copyOf(args);
        String normalizedNote = note == null ? "" : note;
        return ObservedStep.of(actionName, stepArgs, state, reconstructedEffects, normalizedNote);
    }

    public <S> ObservedStep<S> toObservedStep(
            ObjectMapper mapper,
            Class<S> stateClass,
            Class<? extends Effect> sealedEffectInterface) {
        if (sealedEffectInterface == null) {
            throw new IllegalArgumentException("sealedEffectInterface must not be null");
        }
        if (!sealedEffectInterface.isSealed()) {
            throw new IllegalArgumentException(
                    "sealedEffectInterface must be a sealed type, got: "
                            + sealedEffectInterface.getName());
        }
        S state = deserializeState(mapper, stateClass);
        Map<String, Class<? extends Effect>> permittedRegistry = new LinkedHashMap<>();
        collectPermittedEffectTypes(sealedEffectInterface, permittedRegistry);
        List<Effect> reconstructedEffects = deserializeEffects(mapper, permittedRegistry, false);
        List<Object> stepArgs = args == null ? List.of() : List.<Object>copyOf(args);
        String normalizedNote = note == null ? "" : note;
        return ObservedStep.of(actionName, stepArgs, state, reconstructedEffects, normalizedNote);
    }

    private <S> S deserializeState(ObjectMapper mapper, Class<S> stateClass) {
        if (mapper == null) {
            throw new IllegalArgumentException("mapper must not be null");
        }
        if (stateClass == null) {
            throw new IllegalArgumentException("stateClass must not be null");
        }
        if (stateJson == null || stateJson.isBlank()) {
            throw new IllegalArgumentException(
                    "stateJson must not be null or blank for action '" + actionName + "'");
        }
        S state;
        try {
            state = mapper.readValue(stateJson, stateClass);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(
                    "Failed to deserialize stateJson into " + stateClass.getName()
                            + " for action '" + actionName + "'",
                    e);
        }
        if (state == null) {
            throw new IllegalArgumentException(
                    "Deserialized stateJson was null for action '" + actionName + "'");
        }
        return state;
    }

    private List<Effect> deserializeEffects(
            ObjectMapper mapper,
            Map<String, Class<? extends Effect>> effectTypes,
            boolean allowSimpleNameFallbackForQualifiedType) {
        if (emittedEffects == null || emittedEffects.isEmpty()) {
            return List.of();
        }
        List<Effect> result = new ArrayList<>(emittedEffects.size());
        for (int i = 0; i < emittedEffects.size(); i++) {
            SerializedEffect entry = emittedEffects.get(i);
            if (entry == null) {
                throw new IllegalArgumentException(
                        "SerializedEffect entry at index " + i + " is null for action '" + actionName + "'");
            }
            String typeName = entry.typeName();
            String payloadJson = entry.payloadJson();
            if (typeName == null || typeName.isBlank()) {
                throw new IllegalArgumentException(
                        "SerializedEffect typeName at index " + i + " must not be null or blank for action '"
                                + actionName + "'");
            }
            if (payloadJson == null || payloadJson.isBlank()) {
                throw new IllegalArgumentException(
                        "SerializedEffect payloadJson at index " + i + " must not be null or blank for action '"
                                + actionName + "'");
            }
            Class<? extends Effect> effectClass =
                    resolveEffectClass(typeName, effectTypes, allowSimpleNameFallbackForQualifiedType);
            if (effectClass == null) {
                throw new IllegalArgumentException(
                        "Unknown effect type '" + typeName + "' at index " + i
                                + " for action '" + actionName + "'");
            }
            Effect deserialized;
            try {
                deserialized = mapper.readValue(payloadJson, effectClass);
            } catch (JsonProcessingException e) {
                throw new IllegalArgumentException(
                        "Failed to deserialize effect '" + typeName + "' payloadJson into "
                                + effectClass.getName() + " for action '" + actionName + "'",
                        e);
            }
            if (deserialized == null) {
                throw new IllegalArgumentException(
                        "Deserialized effect '" + typeName + "' was null for action '" + actionName + "'");
            }
            result.add(deserialized);
        }
        return List.copyOf(result);
    }

    private static Class<? extends Effect> resolveEffectClass(
            String typeName,
            Map<String, Class<? extends Effect>> effectTypes,
            boolean allowSimpleNameFallbackForQualifiedType) {
        Class<? extends Effect> exact = effectTypes.get(typeName);
        if (exact != null) {
            return exact;
        }
        if (allowSimpleNameFallbackForQualifiedType) {
            String simpleName = extractSimpleName(typeName);
            if (!simpleName.equals(typeName)) {
                return effectTypes.get(simpleName);
            }
        }
        return null;
    }

    private static String extractSimpleName(String typeName) {
        int dollar = typeName.lastIndexOf('$');
        if (dollar >= 0 && dollar + 1 < typeName.length()) {
            return typeName.substring(dollar + 1);
        }
        int dot = typeName.lastIndexOf('.');
        if (dot >= 0 && dot + 1 < typeName.length()) {
            return typeName.substring(dot + 1);
        }
        return typeName;
    }

    @SuppressWarnings("unchecked")
    private static void collectPermittedEffectTypes(
            Class<?> sealedType,
            Map<String, Class<? extends Effect>> registry) {
        Class<?>[] permitted = sealedType.getPermittedSubclasses();
        if (permitted == null) {
            return;
        }
        for (Class<?> sub : permitted) {
            if (sub.isSealed()) {
                collectPermittedEffectTypes(sub, registry);
            } else if (Effect.class.isAssignableFrom(sub)) {
                Class<? extends Effect> effectSub = (Class<? extends Effect>) sub;
                registry.put(effectSub.getName(), effectSub);
                registry.putIfAbsent(effectSub.getSimpleName(), effectSub);
            }
        }
    }

    public String getActionName() {
        return actionName;
    }

    public List<String> getArgs() {
        return args;
    }

    public String getStateJson() {
        return stateJson;
    }

    public String getNote() {
        return note;
    }

    public List<SerializedEffect> getEmittedEffects() {
        return emittedEffects;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ObservedTransition that)) return false;
        return Objects.equals(actionName, that.actionName)
                && Objects.equals(args, that.args)
                && Objects.equals(stateJson, that.stateJson)
                && Objects.equals(note, that.note)
                && Objects.equals(emittedEffects, that.emittedEffects);
    }

    @Override
    public int hashCode() {
        return Objects.hash(actionName, args, stateJson, note, emittedEffects);
    }

    @Override
    public String toString() {
        return "ObservedTransition{"
                + "actionName='" + actionName + '\''
                + ", args=" + args
                + ", stateJson='" + stateJson + '\''
                + ", note='" + note + '\''
                + ", emittedEffects=" + emittedEffects
                + '}';
    }
}
