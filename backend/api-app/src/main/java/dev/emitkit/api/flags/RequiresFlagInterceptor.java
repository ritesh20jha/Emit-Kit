package dev.emitkit.api.flags;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.domain.FeatureFlags;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Enforces {@link RequiresFlag} on MVC handlers. A flag that is off for the route's organization,
 * or a route whose row does not exist, answers 404 with the route's not-found detail. That detail
 * is the same one the route's own controller gives for a missing row, so the two cannot be told
 * apart. A global route answers {@code "Not found."}.
 *
 * <p>The collaborators are lazy proxies. This class is a {@code HandlerInterceptor}, so
 * {@code @WebMvcTest} slices scan it, and those slices have no {@code JdbcClient}. A slice never
 * reaches them unless a flagged route is requested, so it still starts.
 */
@Component
class RequiresFlagInterceptor implements HandlerInterceptor {

  private static final String GENERIC_NOT_FOUND = "Not found.";

  private final FeatureFlags flags;
  private final FlagOrgResolver orgs;

  RequiresFlagInterceptor(@Lazy FeatureFlags flags, @Lazy FlagOrgResolver orgs) {
    this.flags = flags;
    this.orgs = orgs;
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    if (!(handler instanceof HandlerMethod handlerMethod)) {
      return true;
    }
    RequiresFlag required = effectiveFlag(handlerMethod);
    if (required == null) {
      return true;
    }
    if (required.global()) {
      if (!flags.isEnabled(required.value(), null)) {
        throw notFound(GENERIC_NOT_FOUND);
      }
      return true;
    }
    FlagOrgResolver.Resolution route = resolve(request);
    Optional<String> org = route.org();
    if (org.isEmpty() || !flags.isEnabled(required.value(), org.get())) {
      throw notFound(route.notFound());
    }
    return true;
  }

  /** The annotation that applies to {@code handler}: its method's, else its class's. */
  @Nullable
  static RequiresFlag effectiveFlag(HandlerMethod handler) {
    RequiresFlag onMethod =
        AnnotatedElementUtils.findMergedAnnotation(handler.getMethod(), RequiresFlag.class);
    return onMethod != null
        ? onMethod
        : AnnotatedElementUtils.findMergedAnnotation(handler.getBeanType(), RequiresFlag.class);
  }

  /** Fail closed: a route with no organization to check answers {@code "Not found."}. */
  @SuppressWarnings("unchecked")
  private FlagOrgResolver.Resolution resolve(HttpServletRequest request) {
    Map<String, String> variables =
        (Map<String, String>) request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
    return orgs.resolve(variables == null ? Map.of() : variables)
        .orElseThrow(() -> notFound(GENERIC_NOT_FOUND));
  }

  private static AppException notFound(String detail) {
    return new AppException(ErrorCode.NOT_FOUND, detail);
  }
}
