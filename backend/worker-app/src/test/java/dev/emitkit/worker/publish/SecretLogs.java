package dev.emitkit.worker.publish;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/** Checks captured log events and exceptions for a secret in every place they can carry text. */
final class SecretLogs {

  private SecretLogs() {}

  /**
   * Asserts that events were captured and that none of them carries {@code secret}, or its Base64
   * form, in its message, arguments, MDC values, or any throwable in its cause and suppressed graph
   * (messages and stack frames).
   */
  static void assertNoSecret(List<ILoggingEvent> events, String secret) {
    assertThat(events).as("captured log events").isNotEmpty();
    for (ILoggingEvent event : events) {
      for (String form : forms(secret)) {
        assertThat(event.getFormattedMessage()).doesNotContain(form);
        assertThat(event.getMessage()).doesNotContain(form);
        Object[] args = event.getArgumentArray() == null ? new Object[0] : event.getArgumentArray();
        for (Object arg : Arrays.asList(args)) {
          assertThat(String.valueOf(arg)).doesNotContain(form);
        }
        for (String value : event.getMDCPropertyMap().values()) {
          assertThat(value).doesNotContain(form);
        }
        assertNoSecretInProxy(event.getThrowableProxy(), form);
      }
    }
  }

  /** Walks the causes and the suppressed throwables of a logged throwable. */
  private static void assertNoSecretInProxy(IThrowableProxy proxy, String form) {
    for (IThrowableProxy current = proxy; current != null; current = current.getCause()) {
      assertThat(String.valueOf(current.getMessage())).doesNotContain(form);
      for (var frame : current.getStackTraceElementProxyArray()) {
        assertThat(frame.getSTEAsString()).doesNotContain(form);
      }
      for (IThrowableProxy suppressed : current.getSuppressed()) {
        assertNoSecretInProxy(suppressed, form);
      }
    }
  }

  /**
   * Asserts that no throwable in the cause and suppressed graph of {@code thrown} carries {@code
   * secret} or its Base64 form in its text or stack trace.
   */
  static void assertNoSecretInChain(Throwable thrown, String secret) {
    Deque<Throwable> pending = new ArrayDeque<>();
    pending.push(thrown);
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    while (!pending.isEmpty()) {
      Throwable current = pending.pop();
      if (!seen.add(current)) {
        continue;
      }
      String text = current + "\n" + Arrays.toString(current.getStackTrace());
      for (String form : forms(secret)) {
        assertThat(text).as("throwable %s", current.getClass().getName()).doesNotContain(form);
      }
      if (current.getCause() != null) {
        pending.push(current.getCause());
      }
      pending.addAll(Arrays.asList(current.getSuppressed()));
    }
  }

  /**
   * Asserts that no non-static field of {@code row}, up its class hierarchy, holds {@code secret}.
   */
  static void assertNoSecretInFields(Object row, String secret) {
    for (Class<?> type = row.getClass(); type != Object.class; type = type.getSuperclass()) {
      for (Field field : type.getDeclaredFields()) {
        if (Modifier.isStatic(field.getModifiers())) {
          continue;
        }
        field.setAccessible(true);
        String value;
        try {
          value = String.valueOf(field.get(row));
        } catch (IllegalAccessException e) {
          throw new IllegalStateException(e);
        }
        for (String form : forms(secret)) {
          assertThat(value).as("field %s", field.getName()).doesNotContain(form);
        }
      }
    }
  }

  /** Asserts that none of the stored objects holds {@code secret}, or its Base64 form. */
  static void assertNoSecretInObjects(Collection<byte[]> objects, String secret) {
    for (byte[] object : objects) {
      String text = new String(object, UTF_8);
      for (String form : forms(secret)) {
        assertThat(text).doesNotContain(form);
      }
    }
  }

  /**
   * The secret as given, and as Base64 with its padding stripped, which is how output carries it.
   */
  private static List<String> forms(String secret) {
    return List.of(
        secret, Base64.getEncoder().encodeToString(secret.getBytes(UTF_8)).replaceAll("=+$", ""));
  }
}
