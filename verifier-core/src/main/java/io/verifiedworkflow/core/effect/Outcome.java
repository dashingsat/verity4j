package io.verifiedworkflow.core.effect;

/**
 * Blood-inspired sealed failure algebra for explicit, exhaustive handling of
 * external side-effect and activity boundaries.
 */
public sealed interface Outcome<T, E> permits
        Outcome.Succeeded,
        Outcome.CleanFailure,
        Outcome.AmbiguousTimeout,
        Outcome.TransientFailure {

    record Succeeded<T, E>(T value) implements Outcome<T, E> {}

    record CleanFailure<T, E>(E error, String detail) implements Outcome<T, E> {}

    record AmbiguousTimeout<T, E>(String detail, boolean appliedAuditHint) implements Outcome<T, E> {}

    record TransientFailure<T, E>(String detail, Throwable cause) implements Outcome<T, E> {}
}
