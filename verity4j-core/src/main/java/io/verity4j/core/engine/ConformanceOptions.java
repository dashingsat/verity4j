package io.verity4j.core.engine;

/**
 * Configuration options for {@link TraceConformanceVerifier}.
 *
 * @param verifyEffects whether emitted effects must match the verified edge's effects in order
 * @param verifyArgs whether typed action arguments must match the verified edge's arguments
 */
public record ConformanceOptions(
        boolean verifyEffects,
        boolean verifyArgs) {

    public static ConformanceOptions strict() {
        return new ConformanceOptions(true, true);
    }

    public static ConformanceOptions defaults() {
        return new ConformanceOptions(true, false);
    }

    public static ConformanceOptions stateOnly() {
        return new ConformanceOptions(false, false);
    }

    public ConformanceOptions withVerifyEffects(boolean verifyEffects) {
        return new ConformanceOptions(verifyEffects, this.verifyArgs);
    }

    public ConformanceOptions withVerifyArgs(boolean verifyArgs) {
        return new ConformanceOptions(this.verifyEffects, verifyArgs);
    }
}
