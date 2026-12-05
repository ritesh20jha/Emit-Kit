package dev.emitkit.api.admin;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Restricts a handler to platform operators: a signed-in user whose {@code is_platform_admin} flag
 * is set. Anyone else gets the same 404 as a missing resource, so the route does not reveal itself.
 * Enforced by {@link PlatformAdminInterceptor} on {@code /api/v1/admin/**}.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface PlatformAdmin {}
