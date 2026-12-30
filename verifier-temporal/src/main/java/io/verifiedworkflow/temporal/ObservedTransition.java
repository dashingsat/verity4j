package io.verifiedworkflow.temporal;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.verifiedworkflow.core.engine.ObservedStep;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Jackson-serializable audit record emitted by Temporal workflows via @QueryMethod.
 */
public final class ObservedTransition {

    private String actionName;
    private List<String> args;
    private String stateJson;
    private String note;

    public ObservedTransition() {
        this.args = Collections.emptyList();
        this.note = "";
    }

    @JsonCreator
    public ObservedTransition(
            @JsonProperty("actionName") String actionName,
            @JsonProperty("args") List<String> args,
            @JsonProperty("stateJson") String stateJson,
            @JsonProperty("note") String note) {
        this.actionName = actionName;
        this.args = args == null ? Collections.emptyList() : List.copyOf(args);
        this.stateJson = stateJson;
        this.note = note == null ? "" : note;
    }

    public static ObservedTransition from(
            String actionName,
            List<?> args,
            Object state,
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
        return new ObservedTransition(
                actionName,
                normalizedArgs,
                serializedState,
                note == null ? "" : note);
    }

    public <S> ObservedStep<S> toObservedStep(ObjectMapper mapper, Class<S> stateClass) {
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
        List<Object> stepArgs = args == null ? List.of() : List.<Object>copyOf(args);
        String normalizedNote = note == null ? "" : note;
        return new ObservedStep<>(actionName, stepArgs, state, normalizedNote);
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

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ObservedTransition that)) return false;
        return Objects.equals(actionName, that.actionName)
                && Objects.equals(args, that.args)
                && Objects.equals(stateJson, that.stateJson)
                && Objects.equals(note, that.note);
    }

    @Override
    public int hashCode() {
        return Objects.hash(actionName, args, stateJson, note);
    }

    @Override
    public String toString() {
        return "ObservedTransition{"
                + "actionName='" + actionName + '\''
                + ", args=" + args
                + ", stateJson='" + stateJson + '\''
                + ", note='" + note + '\''
                + '}';
    }
}
