package dev.emitkit.worker.publish;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import java.util.Arrays;
import java.util.List;

/** Checks captured log events for a secret in every place a log line can carry text. */
final class SecretLogs {

  private SecretLogs() {}

  /**
   * Asserts that events were captured and that none of them carries {@code secret} in its message,
   * arguments, MDC values, or any throwable in its cause chain (messages and stack frames).
   */
  static void assertNoSecret(List<ILoggingEvent> events, String secret) {
    assertThat(events).as("captured log events").isNotEmpty();
    for (ILoggingEvent event : events) {
      assertThat(event.getFormattedMessage()).doesNotContain(secret);
      assertThat(event.getMessage()).doesNotContain(secret);
      Object[] args = event.getArgumentArray() == null ? new Object[0] : event.getArgumentArray();
      for (Object arg : Arrays.asList(args)) {
        assertThat(String.valueOf(arg)).doesNotContain(secret);
      }
      for (String value : event.getMDCPropertyMap().values()) {
        assertThat(value).doesNotContain(secret);
      }
      for (IThrowableProxy proxy = event.getThrowableProxy();
          proxy != null;
          proxy = proxy.getCause()) {
        assertThat(String.valueOf(proxy.getMessage())).doesNotContain(secret);
        for (var frame : proxy.getStackTraceElementProxyArray()) {
          assertThat(frame.getSTEAsString()).doesNotContain(secret);
        }
      }
    }
  }
}
