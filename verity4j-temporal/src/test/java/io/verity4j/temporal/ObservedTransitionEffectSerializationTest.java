package io.verity4j.temporal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.ObservedStep;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Phase 2 RED test suite for {@link ObservedTransition} effect serialization and reconstruction
 * covering REQ-P2-005.
 */
class ObservedTransitionEffectSerializationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    record SampleState(String phase, int count) {}

    record Address(String city, int zip) {}

    // Plain Java sealed interface + records with ZERO Jackson annotations!
    sealed interface SampleEffect extends Effect permits
            SampleEffect.Charge,
            SampleEffect.SendEmail,
            SampleEffect.AuditLog {

        record Charge(String orderId, int amountCents) implements SampleEffect {}

        record SendEmail(String to, List<String> cc, Address billing) implements SampleEffect {}

        record AuditLog(int seq, boolean critical) implements SampleEffect {}
    }

    sealed interface OtherSealedEffect extends Effect permits OtherSealedEffect.Unrelated {
        record Unrelated(String tag) implements OtherSealedEffect {}
    }

    interface NonSealedEffect extends Effect {
        record Plain(String value) implements NonSealedEffect {}
    }

    private static Map<String, Class<? extends Effect>> buildEffectTypeRegistry() {
        Map<String, Class<? extends Effect>> map = new LinkedHashMap<>();
        for (Class<? extends Effect> cls : List.of(
                SampleEffect.Charge.class,
                SampleEffect.SendEmail.class,
                SampleEffect.AuditLog.class)) {
            map.put(cls.getSimpleName(), cls);
            map.put(cls.getName(), cls);
        }
        return map;
    }

    @Test
    void effectInterfaceAndSubtypesCarryZeroJacksonAnnotations() {
        for (Class<?> cls : List.of(
                Effect.class,
                SampleEffect.class,
                SampleEffect.Charge.class,
                SampleEffect.SendEmail.class,
                SampleEffect.AuditLog.class)) {
            for (Annotation ann : cls.getAnnotations()) {
                assertThat(ann.annotationType().getName())
                        .as("Class %s must not carry Jackson annotations", cls.getName())
                        .doesNotStartWith("com.fasterxml.jackson.");
            }
        }
    }

    @Test
    void roundTripJacksonSerializationPreservesOrderedTypedEffectsForMapAndSealedInterface()
            throws Exception {
        SampleState state = new SampleState("EXECUTING", 2);
        List<SampleEffect> originalEffects = List.of(
                new SampleEffect.Charge("ord-42", 1995),
                new SampleEffect.SendEmail(
                        "buyer@example.com",
                        List.of("ops@example.com", "audit@example.com"),
                        new Address("Seattle", 98101)),
                new SampleEffect.AuditLog(7, true));

        ObservedTransition created = ObservedTransition.from(
                "approveAndDispatch",
                List.of("ALICE", 2),
                state,
                originalEffects,
                "quorum reached",
                MAPPER);

        // Serialize to JSON and verify (typeName, payloadJson) wire structure
        String json = MAPPER.writeValueAsString(created);
        JsonNode root = MAPPER.readTree(json);
        assertThat(root.has("emittedEffects")).isTrue();
        JsonNode effectsArray = root.get("emittedEffects");
        assertThat(effectsArray.isArray()).isTrue();
        assertThat(effectsArray).hasSize(3);
        for (int i = 0; i < 3; i++) {
            JsonNode entry = effectsArray.get(i);
            assertThat(entry.has("typeName")).isTrue();
            assertThat(entry.get("typeName").asText()).isNotBlank();
            assertThat(entry.has("payloadJson")).isTrue();
            assertThat(entry.get("payloadJson").asText()).isNotBlank();
        }

        // Deserialize back into ObservedTransition
        ObservedTransition deserialized = MAPPER.readValue(json, ObservedTransition.class);
        assertThat(deserialized).isEqualTo(created);
        assertThat(deserialized.hashCode()).isEqualTo(created.hashCode());

        // 1. Reconstruct via explicit Map<String, Class<? extends Effect>>
        ObservedStep<SampleState> stepFromMap =
                deserialized.toObservedStep(MAPPER, SampleState.class, buildEffectTypeRegistry());
        assertThat(stepFromMap.actionName()).isEqualTo("approveAndDispatch");
        assertThat(stepFromMap.args()).containsExactly("ALICE", "2");
        assertThat(stepFromMap.resultingState()).isEqualTo(state);
        assertThat(stepFromMap.note()).isEqualTo("quorum reached");
        assertThat(stepFromMap.emittedEffects())
                .containsExactlyElementsOf(originalEffects);

        // 2. Reconstruct via sealed Effect interface (resolving getPermittedSubclasses())
        ObservedStep<SampleState> stepFromSealed =
                deserialized.toObservedStep(MAPPER, SampleState.class, SampleEffect.class);
        assertThat(stepFromSealed).isEqualTo(stepFromMap);
        assertThat(stepFromSealed.emittedEffects())
                .containsExactlyElementsOf(originalEffects);

        // 3. Empty and null emittedEffects normalize to empty list
        ObservedTransition withEmpty = ObservedTransition.from(
                "noop", List.of(), state, List.of(), "empty", MAPPER);
        ObservedTransition withNull = ObservedTransition.from(
                "noop", List.of(), state, null, "empty", MAPPER);
        assertThat(withNull).isEqualTo(withEmpty);

        ObservedTransition roundTrippedEmpty =
                MAPPER.readValue(MAPPER.writeValueAsString(withEmpty), ObservedTransition.class);
        assertThat(roundTrippedEmpty.toObservedStep(MAPPER, SampleState.class, SampleEffect.class)
                        .emittedEffects())
                .isEmpty();
        assertThat(roundTrippedEmpty.toObservedStep(MAPPER, SampleState.class, Map.of())
                        .emittedEffects())
                .isEmpty();
    }

    @Test
    void equalityDistinguishesTransitionsWithDifferentEmittedEffects() {
        SampleState state = new SampleState("EXECUTING", 1);
        ObservedTransition withCharge = ObservedTransition.from(
                "act", List.of("a"), state, List.of(new SampleEffect.Charge("o1", 10)), "n", MAPPER);
        ObservedTransition withDifferentCharge = ObservedTransition.from(
                "act", List.of("a"), state, List.of(new SampleEffect.Charge("o1", 99)), "n", MAPPER);
        ObservedTransition withNoEffects = ObservedTransition.from(
                "act", List.of("a"), state, List.of(), "n", MAPPER);

        assertThat(withCharge).isNotEqualTo(withDifferentCharge);
        assertThat(withCharge).isNotEqualTo(withNoEffects);
    }

    @Test
    void legacyJsonWithoutEmittedEffectsFieldDeserializesToEmptyList() throws Exception {
        String legacyJson = """
                {
                  "actionName": "humanApprove",
                  "args": ["ALICE", "1"],
                  "stateJson": "{\\"phase\\":\\"APPROVED\\",\\"count\\":1}",
                  "note": "legacy audit entry"
                }
                """;

        ObservedTransition legacy = MAPPER.readValue(legacyJson, ObservedTransition.class);
        assertThat(legacy.getActionName()).isEqualTo("humanApprove");
        assertThat(legacy.getArgs()).containsExactly("ALICE", "1");
        assertThat(legacy.getNote()).isEqualTo("legacy audit entry");

        ObservedStep<SampleState> viaSealed =
                legacy.toObservedStep(MAPPER, SampleState.class, SampleEffect.class);
        ObservedStep<SampleState> viaMap =
                legacy.toObservedStep(MAPPER, SampleState.class, buildEffectTypeRegistry());
        ObservedStep<SampleState> viaLegacyMethod =
                legacy.toObservedStep(MAPPER, SampleState.class);

        assertThat(viaSealed.resultingState()).isEqualTo(new SampleState("APPROVED", 1));
        assertThat(viaSealed.emittedEffects()).isEmpty();
        assertThat(viaMap).isEqualTo(viaSealed);
        assertThat(viaLegacyMethod).isEqualTo(viaSealed);
    }

    @Test
    void unknownEffectTypeThrowsIllegalArgumentException() throws Exception {
        ObservedTransition transition = ObservedTransition.from(
                "charge",
                List.of(),
                new SampleState("CHARGING", 1),
                List.of(new SampleEffect.Charge("ord-1", 500)),
                "charging",
                MAPPER);
        ObservedTransition roundTripped =
                MAPPER.readValue(MAPPER.writeValueAsString(transition), ObservedTransition.class);

        // Registry missing Charge
        Map<String, Class<? extends Effect>> partialMap = Map.of(
                SampleEffect.SendEmail.class.getSimpleName(), SampleEffect.SendEmail.class,
                SampleEffect.SendEmail.class.getName(), SampleEffect.SendEmail.class);
        assertThatThrownBy(() -> roundTripped.toObservedStep(MAPPER, SampleState.class, partialMap))
                .isInstanceOf(IllegalArgumentException.class);

        // Empty registry
        assertThatThrownBy(() -> roundTripped.toObservedStep(MAPPER, SampleState.class, Map.of()))
                .isInstanceOf(IllegalArgumentException.class);

        // Different sealed interface that does not permit Charge
        assertThatThrownBy(() ->
                        roundTripped.toObservedStep(MAPPER, SampleState.class, OtherSealedEffect.class))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void malformedEffectPayloadJsonThrowsIllegalArgumentException() throws Exception {
        ObservedTransition valid = ObservedTransition.from(
                "charge",
                List.of(),
                new SampleState("CHARGING", 1),
                List.of(new SampleEffect.Charge("ord-1", 500)),
                "charging",
                MAPPER);
        String validJson = MAPPER.writeValueAsString(valid);

        // 1. Corrupted JSON syntax inside payloadJson
        ObjectNode syntaxCorrupted = (ObjectNode) MAPPER.readTree(validJson);
        ((ObjectNode) syntaxCorrupted.get("emittedEffects").get(0))
                .put("payloadJson", "{not-valid-json");
        ObservedTransition badSyntax =
                MAPPER.treeToValue(syntaxCorrupted, ObservedTransition.class);

        assertThatThrownBy(() ->
                        badSyntax.toObservedStep(MAPPER, SampleState.class, buildEffectTypeRegistry()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
                        badSyntax.toObservedStep(MAPPER, SampleState.class, SampleEffect.class))
                .isInstanceOf(IllegalArgumentException.class);

        // 2. Valid JSON syntax but incompatible field type for Charge(String orderId, int amountCents)
        ObjectNode schemaCorrupted = (ObjectNode) MAPPER.readTree(validJson);
        ((ObjectNode) schemaCorrupted.get("emittedEffects").get(0))
                .put("payloadJson", "{\"orderId\":\"ord-1\",\"amountCents\":\"not-a-number\"}");
        ObservedTransition badSchema =
                MAPPER.treeToValue(schemaCorrupted, ObservedTransition.class);

        assertThatThrownBy(() ->
                        badSchema.toObservedStep(MAPPER, SampleState.class, buildEffectTypeRegistry()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
                        badSchema.toObservedStep(MAPPER, SampleState.class, SampleEffect.class))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void nullAndInvalidArgumentsThrowIllegalArgumentException() {
        SampleState state = new SampleState("OPEN", 0);
        List<SampleEffect> effects = List.of(new SampleEffect.AuditLog(1, false));

        // ObservedTransition.from(...) invalid arguments
        assertThatThrownBy(() -> ObservedTransition.from("act", List.of(), state, effects, "n", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ObservedTransition.from("act", List.of(), null, effects, "n", MAPPER))
                .isInstanceOf(IllegalArgumentException.class);

        List<Effect> effectsWithNull = new ArrayList<>();
        effectsWithNull.add(new SampleEffect.AuditLog(1, false));
        effectsWithNull.add(null);
        assertThatThrownBy(() ->
                        ObservedTransition.from("act", List.of(), state, effectsWithNull, "n", MAPPER))
                .isInstanceOfAny(IllegalArgumentException.class, NullPointerException.class);

        ObservedTransition valid =
                ObservedTransition.from("act", List.of(), state, effects, "n", MAPPER);
        Map<String, Class<? extends Effect>> registry = buildEffectTypeRegistry();

        // toObservedStep(..., Map) invalid arguments
        assertThatThrownBy(() -> valid.toObservedStep(null, SampleState.class, registry))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> valid.toObservedStep(MAPPER, null, registry))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
                        valid.toObservedStep(MAPPER, SampleState.class, (Map<String, Class<? extends Effect>>) null))
                .isInstanceOf(IllegalArgumentException.class);

        // toObservedStep(..., Class) invalid arguments
        assertThatThrownBy(() -> valid.toObservedStep(null, SampleState.class, SampleEffect.class))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> valid.toObservedStep(MAPPER, null, SampleEffect.class))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
                        valid.toObservedStep(MAPPER, SampleState.class, (Class<? extends Effect>) null))
                .isInstanceOf(IllegalArgumentException.class);

        // Non-sealed Effect interface or root Effect marker interface MUST be rejected
        assertThatThrownBy(() -> valid.toObservedStep(MAPPER, SampleState.class, NonSealedEffect.class))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> valid.toObservedStep(MAPPER, SampleState.class, Effect.class))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
