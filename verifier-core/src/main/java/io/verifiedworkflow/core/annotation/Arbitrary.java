package io.verifiedworkflow.core.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks an @Action parameter drawn from ChoiceTape during Tier-2 PropertyExplorer runs
 * (e.g., BigDecimal amounts, arbitrary String payloads, or wide integer ranges).
 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
public @interface Arbitrary {
    long min() default 0;
    long max() default 1_000_000;
    int scale() default 2;
    int maxLength() default 32;
}
