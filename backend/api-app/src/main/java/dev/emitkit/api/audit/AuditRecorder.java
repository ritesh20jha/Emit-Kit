package dev.emitkit.api.audit;

import dev.emitkit.api.audit.AuditActorContext.Actor;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.domain.AuditActorType;
import dev.emitkit.domain.AuditEvent;
import dev.emitkit.domain.AuditEventRepository;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Writes one audit row inside the caller's transaction, so the row commits or rolls back with the
 * change it describes.
 *
 * <p>The actor is the first of: the open {@link AuditActorContext}; the signed-in {@link
 * EmitKitUser}, as {@code USER}; otherwise {@code SYSTEM} with no id. The IP address and the
 * User-Agent come from the bound HTTP request, and are NULL when no request is bound.
 */
@Component
public class AuditRecorder {

  /** The longest IP address the {@code ip} column holds. */
  private static final int IP_MAX = 45;

  /** The longest User-Agent the {@code user_agent} column holds. */
  private static final int USER_AGENT_MAX = 512;

  private final AuditEventRepository events;

  AuditRecorder(AuditEventRepository events) {
    this.events = events;
  }

  /**
   * Adds an audit row. Fails with {@code IllegalTransactionStateException} when no transaction is
   * active, so a row is never written on its own. Fails with {@code IllegalStateException} inside a
   * read-only transaction, where Hibernate does not flush, so the row would be silently dropped.
   *
   * @param orgId the organization, or {@code null} for platform scope
   * @param action the action, for example {@code token.create}
   * @param targetType the kind of object acted on, or {@code null}
   * @param targetId the id of the object acted on, or {@code null}
   * @param metadata extra detail, stored as JSON
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void record(
      @Nullable String orgId,
      String action,
      @Nullable String targetType,
      @Nullable String targetId,
      Map<String, ?> metadata) {
    if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
      throw new IllegalStateException("audit rows cannot be recorded in a read-only transaction");
    }
    Actor actor = actor();
    HttpServletRequest request = currentRequest();
    Map<String, Object> copy = new LinkedHashMap<>(metadata);
    events.save(
        new AuditEvent(
            null,
            orgId,
            actor.type(),
            actor.id(),
            action,
            targetType,
            targetId,
            copy,
            request == null ? null : truncate(request.getRemoteAddr(), IP_MAX),
            request == null ? null : truncate(request.getHeader("User-Agent"), USER_AGENT_MAX),
            Instant.now()));
  }

  private static Actor actor() {
    Actor open = AuditActorContext.current();
    if (open != null) {
      return open;
    }
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication != null && authentication.getPrincipal() instanceof EmitKitUser user) {
      return new Actor(AuditActorType.USER, user.userId());
    }
    return new Actor(AuditActorType.SYSTEM, null);
  }

  private static @Nullable HttpServletRequest currentRequest() {
    return RequestContextHolder.getRequestAttributes()
            instanceof ServletRequestAttributes attributes
        ? attributes.getRequest()
        : null;
  }

  /** Cuts {@code value} to {@code max} code points, the unit the database counts. */
  private static @Nullable String truncate(@Nullable String value, int max) {
    if (value == null || value.codePointCount(0, value.length()) <= max) {
      return value;
    }
    return value.substring(0, value.offsetByCodePoints(0, max));
  }
}
