package com.mfs.wallet.idempotency;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a state-mutating controller endpoint as protected by the Stripe-style
 * {@code Idempotency-Key} layer.
 *
 * <p>{@link IdempotencyHeaderInterceptor} enforces mandatory header presence and
 * format validation before request binding/execution.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface Idempotent {
}
