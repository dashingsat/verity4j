package io.verifiedworkflow.core.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Action {
    String name() default "";
    boolean idempotent() default false;
    boolean fair() default false;
    Fairness fairness() default Fairness.NONE;
    String fairGroup() default "";
}
