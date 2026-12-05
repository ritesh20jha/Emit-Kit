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

/**
 * Enforces {@link PlatformAdmin} on MVC handlers. A caller who is not a platform admin, or who has
 * no {@link EmitKitUser} principal, gets the same 404 as a missing resource. An anonymous request
 * never gets here: the security chain answers it with 401 first.
 *
 * <p>The repository is a lazy proxy so that {@code @WebMvcTest} slices, which scan this class,
 * start without a database. Only a guarded request reaches it.
 */
@Component
class PlatformAdminInterceptor implements HandlerInterceptor {

  private final UserRepository users;

  PlatformAdminInterceptor(@Lazy UserRepository users) {
    this.users = users;
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    if (!(handler instanceof HandlerMethod handlerMethod) || !requiresAdmin(handlerMethod)) {
      return true;
    }
    if (!isPlatformAdmin(currentUserId())) {
      throw new AppException(ErrorCode.NOT_FOUND, "not found");
    }
    return true;
  }

  /** Whether the handler, or else its bean type, carries {@link PlatformAdmin}. */
  static boolean requiresAdmin(HandlerMethod handler) {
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
