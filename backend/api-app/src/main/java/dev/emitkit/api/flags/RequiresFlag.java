package dev.emitkit.api.flags;

import dev.emitkit.common.flags.FeatureFlag;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Answers 404 unless {@code value} is on for the organization that owns the route's resource. The
 * organization comes from the path: {@code {orgId}}, or the one variable {@link FlagOrgResolver}
 * knows. When a route has {@code {orgId}} and a child id, the flag is checked against {@code
 * {orgId}}, so the handler must still verify that the child belongs to that org. {@code global =
 * true} checks only the global switch, for routes with no organization. A method annotation
 * replaces a class annotation.
 *
 * <p>Enforced by {@link RequiresFlagInterceptor} on Spring MVC handlers. It does nothing on
 * non-controller code, which calls {@code FeatureFlags.isEnabled} directly.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface RequiresFlag {

  FeatureFlag value();

  boolean global() default false;
}
