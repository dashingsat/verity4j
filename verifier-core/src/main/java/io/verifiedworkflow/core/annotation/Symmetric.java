package io.verifiedworkflow.core.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks enum constants belonging to a named symmetry partition for symmetry reduction.
 * Constants without @Symmetric (or in different groups) are never permuted together.
 */
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Symmetric {
    String group() default "default";
}
