package dev.emitkit.api.admin;

import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.UrlPathHelper;

/**
 * Enforces platform-admin access. A request is guarded when its path is under {@code
 * /api/v1/admin/} (whatever handles it, even an unmapped path that falls through to the static
 * resource handler), or when its handler carries {@link PlatformAdmin} on the method or type. A
 * caller who is not a platform admin, or who has no {@link EmitKitUser} principal, gets a 404 with
 * the same detail as a missing resource. An anonymous request never gets here: the security chain
 * answers it with 401 first.
 *
 * <p>Known limitation: a wrong HTTP method on an existing route is answered 405 by handler mapping
 * before this interceptor runs, so a caller can probe methods to learn that a route exists.
 *
 * <p>The repository is a lazy proxy so that {@code @WebMvcTest} slices, which scan this class,
 * start without a database. Only a guarded request reaches it.
 */
@Component
class PlatformAdminInterceptor implements HandlerInterceptor {

  /**
   * Same detail as RequiresFlagInterceptor's generic not-found, so the two cannot be told apart.
   */
  private static final String NOT_FOUND_DETAIL = "Not found.";

  private static final String ADMIN_PREFIX = "/api/v1/admin/";
  private static final String ADMIN_ROOT = "/api/v1/admin";

  private final UrlPathHelper paths = new UrlPathHelper();
  private final UserRepository users;

  PlatformAdminInterceptor(@Lazy UserRepository users) {
    this.users = users;
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    if (!requiresAdmin(request, handler)) {
      return true;
    }
    if (!isPlatformAdmin(currentUserId())) {
      throw new AppException(ErrorCode.NOT_FOUND, NOT_FOUND_DETAIL);
    }
    return true;
  }

  /** The whole admin prefix is guarded, so the path is checked first and costs nothing else. */
  private boolean requiresAdmin(HttpServletRequest request, Object handler) {
    if (isAdminPath(paths.getPathWithinApplication(request))) {
      return true;
    }
    return handler instanceof HandlerMethod handlerMethod && hasPlatformAdmin(handlerMethod);
  }

  /** Whether the path is {@code /api/v1/admin} or lies under {@code /api/v1/admin/}. */
  static boolean isAdminPath(String path) {
    return path.equals(ADMIN_ROOT) || path.startsWith(ADMIN_PREFIX);
  }

  /** Whether the handler, or else its bean type, carries {@link PlatformAdmin}. */
  static boolean hasPlatformAdmin(HandlerMethod handler) {
    return handler.hasMethodAnnotation(PlatformAdmin.class)
        || AnnotatedElementUtils.hasAnnotation(handler.getBeanType(), PlatformAdmin.class);
  }

  /** The signed-in user's id, or null when the principal is missing or not an EmitKitUser. */
  private static String currentUserId() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication != null && authentication.getPrincipal() instanceof EmitKitUser user) {
      return user.userId();
    }
    return null;
  }

  private boolean isPlatformAdmin(String userId) {
    if (userId == null) {
      return false;
    }
    return users.findById(userId).map(User::isPlatformAdmin).orElse(false);
  }
}
