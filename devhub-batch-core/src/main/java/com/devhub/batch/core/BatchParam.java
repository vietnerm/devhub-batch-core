package com.devhub.batch.core;

import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares one parameter accepted by a job — displayed on the "Danh mục Job"
 * page and used to prefill the task form when scheduling a job from the
 * catalog. Repeatable; walk the class hierarchy for inherited specs.
 *
 * <p>This is DOCUMENTATION metadata only: the runtime contract is still the
 * flat JSON object handled by TaskParams (defaults + per-run override,
 * sensitive-looking keys masked). Values here are never secrets — reference
 * vault paths instead of inline credentials.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Repeatable(BatchParams.class)
public @interface BatchParam {

    /** JSON key the runner reads via getParameters(). */
    String name();

    /** string | number | boolean | json — hint for the form. */
    String type() default "string";

    boolean required() default false;

    /** Default value serialized into the task parameters JSON when scheduling. */
    String defaultValue() default "";

    /** True for secret-like parameters (token/credential references) — display masked. */
    boolean masked() default false;

    /** What the parameter means. */
    String description() default "";
}
