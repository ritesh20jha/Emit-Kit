package dev.emitkit.api.audit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Records one audit row when the annotated method returns normally. A method that throws records
 * nothing.
 *
 * <p>The method must run in a transaction: annotate it {@code @Transactional}. The row is written
 * by {@link AuditRecorder#record} inside that transaction, so it commits or rolls back with the
 * change it describes.
 *
 * <p>The SpEL expressions see {@code #result}, the parameters by name, {@code #a0}-style indexes,
 * and bean references such as {@code @auditScopes}.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface Audited {

  /** The action, for example {@code token.create}. */
  String action();

  /** The target type, or {@code ""} for a NULL {@code target_type}. */
  String targetType() default "";

  /** SpEL for the target id, or {@code ""} for a NULL {@code target_id}. */
  String target() default "";

  /** SpEL for the organization id. Evaluating to null writes a platform row. */
  String org();

  /** SpEL for a {@code Map} of metadata, or {@code ""} for {@code {}}. */
  String metadata() default "";
}
