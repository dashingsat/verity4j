package io.verifiedworkflow.core.annotation;

/**
 * Fairness mode for an @Action (or its fairGroup).
 * NONE: unfair action; WEAK: TLA+ weak fairness (WF); STRONG: TLA+ strong fairness (SF).
 */
public enum Fairness {
    NONE,
    WEAK,
    STRONG
}
