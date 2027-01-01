package io.verity4j.temporal.testing.purityfixtures.custom_forbidden;

public final class CustomForbiddenService {
    public static String call() {
        return "forbidden-side-effect";
    }
}
