package io.verifiedworkflow.core.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Action/step invariant ([][A]_v in TLA+) evaluated on transition edges (prev -> next).
 * Supports signatures: (S prev, S next) or (S prev, String actionName, S next).
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface StepInvariant {
    String value() default "";
    boolean includeStuttering() default false;
}
