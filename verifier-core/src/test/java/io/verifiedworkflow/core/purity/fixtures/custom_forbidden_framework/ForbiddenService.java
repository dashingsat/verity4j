package io.verifiedworkflow.core.purity.fixtures.custom_forbidden_framework;

/**
 * Simulated external framework service inside a custom forbidden package
 * (analogous to Spring / Kafka / Restate framework APIs).
 */
public final class ForbiddenService {

    private ForbiddenService() {}

    public static String invokeExternal(String payload) {
        return "external:" + payload;
    }
}
