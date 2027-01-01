package io.verity4j.core.property;

/**
 * Custom deterministic generator drawing values of type {@code T} from a {@link ChoiceTape}.
 *
 * @param <T> the generated value type
 */
@FunctionalInterface
public interface ArbitraryGenerator<T> {
    /**
     * Draws a value of type {@code T} using only deterministic choices from {@code tape}.
     *
     * @param tape the choice tape supplying deterministic draws
     * @return the drawn value
     */
    T draw(ChoiceTape tape);
}
