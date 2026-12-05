package dev.emitkit.api.audit;

import java.util.Map;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.annotation.AfterReturning;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.context.expression.BeanFactoryResolver;
import org.springframework.context.expression.MethodBasedEvaluationContext;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.Ordered;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.core.annotation.Order;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.stereotype.Component;

/**
 * Records an {@link Audited} call after the annotated method returns normally, through {@link
 * AuditRecorder}. It runs at the lowest precedence, inside the transaction advisor (see {@link
 * AuditConfig}), so the row joins the method's transaction.
 */
@Aspect
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
class AuditAspect {

  private static final ExpressionParser PARSER = new SpelExpressionParser();
  private static final ParameterNameDiscoverer PARAMETER_NAMES =
      new DefaultParameterNameDiscoverer();

  private final AuditRecorder recorder;
  private final BeanFactory beans;

  AuditAspect(AuditRecorder recorder, BeanFactory beans) {
    this.recorder = recorder;
    this.beans = beans;
  }

  @AfterReturning(pointcut = "@annotation(audited)", returning = "result")
  void audit(JoinPoint joinPoint, Audited audited, @Nullable Object result) {
    MethodSignature signature = (MethodSignature) joinPoint.getSignature();
    MethodBasedEvaluationContext context =
        new MethodBasedEvaluationContext(
            joinPoint.getTarget(), signature.getMethod(), joinPoint.getArgs(), PARAMETER_NAMES);
    context.setBeanResolver(new BeanFactoryResolver(beans));
    context.setVariable("result", result);

    String orgId = PARSER.parseExpression(audited.org()).getValue(context, String.class);
    String targetId = evaluateString(audited.target(), context);
    recorder.record(
        orgId,
        audited.action(),
        audited.targetType().isEmpty() ? null : audited.targetType(),
        targetId,
        metadata(audited.metadata(), context));
  }

  /** The expression's value, or {@code null} when the expression is empty. */
  private static @Nullable String evaluateString(String expression, EvaluationContext context) {
    if (expression.isEmpty()) {
      return null;
    }
    return PARSER.parseExpression(expression).getValue(context, String.class);
  }

  /** The expression's map, or an empty map when the expression is empty or evaluates to null. */
  @SuppressWarnings("unchecked")
  private static Map<String, ?> metadata(String expression, EvaluationContext context) {
    if (expression.isEmpty()) {
      return Map.of();
    }
    Object value = PARSER.parseExpression(expression).getValue(context);
    if (value == null) {
      return Map.of();
    }
    if (!(value instanceof Map<?, ?>)) {
      throw new IllegalStateException(
          "@Audited metadata must evaluate to a Map, not " + value.getClass().getName());
    }
    return (Map<String, ?>) value;
  }
}
