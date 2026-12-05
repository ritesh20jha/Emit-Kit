package dev.emitkit.api.admin;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Restricts a handler to platform operators: a signed-in user whose {@code is_platform_admin} flag
 * is set. Anyone else gets a 404 with the same detail as a missing resource, so the route does not
 * reveal itself.
 *
 * <p>The whole {@code /api/v1/admin/**} prefix is platform-admin-only, with or without this
 * annotation, including unmapped paths under it. The annotation documents intent for a handler and
 * also enforces it outside the prefix. Enforced by {@link PlatformAdminInterceptor}.
 *
 * <p>Known limitation: a wrong HTTP method on an existing admin route answers 405 from handler
 * mapping before the guard runs, so method probing can reveal that the route exists.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface PlatformAdmin {}
