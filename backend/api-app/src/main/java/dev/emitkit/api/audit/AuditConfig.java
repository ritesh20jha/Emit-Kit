package dev.emitkit.api.audit;

import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/**
 * Puts the transaction advisor outside {@link AuditAspect}, so an audit row joins the audited
 * method's transaction. Declaring the annotation also makes Boot's own transaction management back
 * off, so this is the only one. {@code proxyTargetClass} keeps Boot's default of class proxies.
 */
@Configuration
@EnableTransactionManagement(proxyTargetClass = true, order = Ordered.LOWEST_PRECEDENCE - 1)
class AuditConfig {}
