package dev.emitkit.gen.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.samskivert.mustache.Mustache;
import com.samskivert.mustache.MustacheException;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import java.io.IOException;
import java.time.Duration;
import java.util.AbstractList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class TemplatesOverrideTest {

  private static final TemplateOverrides HELLO =
      TemplateOverrides.fromRepoFiles(
          Map.of(".emitkit/templates/dummy/hello.mustache", "Override {{name}}\n"));

  /** A section lambda that blocks for two seconds unless it is interrupted. */
  private static final Mustache.Lambda SLOW =
      (frag, out) -> {
        try {
          Thread.sleep(2_000);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IOException("interrupted", e);
        }
      };

  @Test
  void overrideWinsOverBuiltIn() {
    assertThat(Templates.forGenerator("dummy", HELLO).render("hello", Map.of("name", "A")))
        .isEqualTo("Override A\n");
  }

  @Test
  void builtInUsedWhenNoOverrideForThatTemplate() {
    assertThat(Templates.forGenerator("dummy", HELLO).render("bye", Map.of("name", "A")))
        .isEqualTo("Bye A\n");
  }

  @Test
  void forGeneratorWithoutOverridesIsBuiltIn() {
    assertThat(Templates.forGenerator("dummy").render("hello", Map.of("name", "A")))
        .isEqualTo("Hello A\n");
  }

  @Test
  void overrideForOtherGeneratorIgnored() {
    TemplateOverrides other =
        TemplateOverrides.fromRepoFiles(
            Map.of(".emitkit/templates/other/hello.mustache", "Other {{name}}\n"));
    assertThat(Templates.forGenerator("dummy", other).render("hello", Map.of("name", "A")))
        .isEqualTo("Hello A\n");
  }

  @Test
  void contractMarkerRendersNothing() {
    TemplateOverrides marked =
        TemplateOverrides.fromRepoFiles(
            Map.of(".emitkit/templates/dummy/hello.mustache", "{{! emitkit-contract: 1 }}\nHi\n"));
    assertThat(Templates.forGenerator("dummy", marked).render("hello", Map.of())).isEqualTo("Hi\n");
  }

  @Test
  void crlfInOverrideIsNormalised() {
    TemplateOverrides crlf =
        TemplateOverrides.fromRepoFiles(
            Map.of(".emitkit/templates/dummy/hello.mustache", "Hi\r\nthere\r\n"));
    assertThat(Templates.forGenerator("dummy", crlf).render("hello", Map.of()))
        .isEqualTo("Hi\nthere\n");
  }

  @Test
  void missingVariableInOverrideThrowsMustacheException() {
    assertThatThrownBy(() -> Templates.forGenerator("dummy", HELLO).render("hello", Map.of()))
        .isInstanceOf(MustacheException.class);
  }

  @Test
  void missingTemplateInOverrideAndBuiltInThrowsIllegalArgument() {
    assertThatThrownBy(() -> Templates.forGenerator("dummy", HELLO).render("nope", Map.of()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("templates/dummy/nope.mustache");
  }

  @Test
  void slowRenderFailsWithTemplateLimit() {
    TemplateOverrides slow =
        TemplateOverrides.fromRepoFiles(
            Map.of(".emitkit/templates/dummy/hello.mustache", "{{#slow}}{{/slow}}"));
    Templates templates = Templates.limited("dummy", slow, Duration.ofMillis(200), 10_000_000);
    assertThatThrownBy(() -> templates.render("hello", Map.of("slow", SLOW)))
        .isInstanceOfSatisfying(
            AppException.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCode.TEMPLATE_LIMIT);
              assertThat(e.getMessage())
                  .isEqualTo("template dummy/hello did not finish within 200 ms");
            });
  }

  @Test
  void rendersThatNeverWriteStillStopWhenTimedOut() throws Exception {
    // Nested sections resolve `a` at every level: 40^9 iterations, and nothing is ever written.
    String source = "{{#a}}".repeat(9) + "{{/a}}".repeat(9);
    TemplateOverrides spin =
        TemplateOverrides.fromRepoFiles(Map.of(".emitkit/templates/dummy/hello.mustache", source));
    var renderThread = new AtomicReference<Thread>();
    List<Integer> items =
        new AbstractList<>() {
          @Override
          public Integer get(int i) {
            return i;
          }

          @Override
          public int size() {
            return 40;
          }

          @Override
          public Iterator<Integer> iterator() {
            renderThread.compareAndSet(null, Thread.currentThread());
            return super.iterator();
          }
        };
    Templates templates = Templates.limited("dummy", spin, Duration.ofMillis(200), 10_000_000);
    assertThatThrownBy(() -> templates.render("hello", Map.of("a", items)))
        .isInstanceOfSatisfying(
            AppException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.TEMPLATE_LIMIT));
    assertThat(renderThread.get().join(Duration.ofSeconds(1))).isTrue();
  }

  @Test
  void partialInOverrideFailsWithMustacheException() {
    TemplateOverrides partial =
        TemplateOverrides.fromRepoFiles(
            Map.of(".emitkit/templates/dummy/hello.mustache", "{{>other}}"));
    assertThatThrownBy(() -> Templates.forGenerator("dummy", partial).render("hello", Map.of()))
        .isInstanceOf(MustacheException.class)
        .hasMessageContaining("partials are not supported: other");
  }

  @Test
  void builtInRendersRunUnderTheSameLimits() {
    Templates templates =
        Templates.limited("dummy", TemplateOverrides.NONE, Duration.ofSeconds(5), 4);
    assertThatThrownBy(() -> templates.render("hello", Map.of("name", "A")))
        .isInstanceOfSatisfying(
            AppException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.TEMPLATE_LIMIT));
  }

  @Test
  void interruptedCallerCancelsRenderAndKeepsInterruptFlag() {
    TemplateOverrides slow =
        TemplateOverrides.fromRepoFiles(
            Map.of(".emitkit/templates/dummy/hello.mustache", "{{#slow}}{{/slow}}"));
    Templates templates = Templates.limited("dummy", slow, Duration.ofSeconds(5), 10_000_000);
    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() -> templates.render("hello", Map.of("slow", SLOW)))
          .isInstanceOf(IllegalStateException.class)
          .isNotInstanceOf(AppException.class);
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void outputOverLimitFailsWithTemplateLimit() {
    Templates templates = Templates.limited("dummy", HELLO, Duration.ofSeconds(5), 4);
    assertThatThrownBy(() -> templates.render("hello", Map.of("name", "A")))
        .isInstanceOfSatisfying(
            AppException.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCode.TEMPLATE_LIMIT);
              assertThat(e.getMessage()).isEqualTo("template dummy/hello output exceeds 4 bytes");
            });
  }

  @Test
  void outputLimitCountsUtf8Bytes() {
    // "€" is three UTF-8 bytes, so "€\n" is four bytes.
    TemplateOverrides euro =
        TemplateOverrides.fromRepoFiles(Map.of(".emitkit/templates/dummy/hello.mustache", "€\n"));
    assertThat(Templates.limited("dummy", euro, Duration.ofSeconds(5), 4).render("hello", Map.of()))
        .isEqualTo("€\n");
    assertThatThrownBy(() ->
            Templates.limited("dummy", euro, Duration.ofSeconds(5), 3).render("hello", Map.of()))
        .isInstanceOf(AppException.class)
        .hasMessageContaining("exceeds 3 bytes");
  }

  @Test
  void overrideRendersTogetherPastTheTotalLimitFail() {
    // "Override A\n" is 11 bytes, so the second render takes the total to 22, past 20.
    Templates templates = Templates.limited("dummy", HELLO, Duration.ofSeconds(5), 10_000_000, 20);
    assertThat(templates.render("hello", Map.of("name", "A"))).isEqualTo("Override A\n");
    assertThatThrownBy(() -> templates.render("hello", Map.of("name", "A")))
        .isInstanceOfSatisfying(
            AppException.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCode.TEMPLATE_LIMIT);
              assertThat(e.getMessage())
                  .isEqualTo("template overrides of dummy rendered more than 20 bytes in total");
            });
  }

  @Test
  void overrideTotalExactlyAtTheLimitPasses() {
    // Two renders of 11 bytes make exactly 22.
    Templates templates = Templates.limited("dummy", HELLO, Duration.ofSeconds(5), 10_000_000, 22);
    assertThat(templates.render("hello", Map.of("name", "A"))).isEqualTo("Override A\n");
    assertThat(templates.render("hello", Map.of("name", "A"))).isEqualTo("Override A\n");
  }

  @Test
  void manyBuiltInRendersPastTheTotalLimitNeverFail() {
    Templates templates =
        Templates.limited("dummy", TemplateOverrides.NONE, Duration.ofSeconds(5), 10_000_000, 20);
    for (int i = 0; i < 100; i++) {
      assertThat(templates.render("hello", Map.of("name", "A"))).isEqualTo("Hello A\n");
    }
  }

  @Test
  void overrideDoesNotLeakIntoLaterBuiltInInstance() {
    assertThat(Templates.forGenerator("dummy", HELLO).render("hello", Map.of("name", "A")))
        .isEqualTo("Override A\n");
    assertThat(Templates.forGenerator("dummy").render("hello", Map.of("name", "A")))
        .isEqualTo("Hello A\n");
  }

  @Test
  void builtInDoesNotHideOverrideInLaterInstance() {
    assertThat(Templates.forGenerator("dummy").render("hello", Map.of("name", "A")))
        .isEqualTo("Hello A\n");
    assertThat(Templates.forGenerator("dummy", HELLO).render("hello", Map.of("name", "A")))
        .isEqualTo("Override A\n");
    assertThat(Templates.forGenerator("dummy").render("hello", Map.of("name", "A")))
        .isEqualTo("Hello A\n");
  }

  @Test
  void longMustacheMessageIsCutAfterThePrefix() {
    // A 900 KB tag name is echoed in the message of the missing variable.
    String tagName = "x".repeat(900_000);
    TemplateOverrides huge =
        TemplateOverrides.fromRepoFiles(
            Map.of(".emitkit/templates/dummy/hello.mustache", "{{" + tagName + "}}"));
    assertThatThrownBy(() -> Templates.forGenerator("dummy", huge).render("hello", Map.of()))
        .isInstanceOf(MustacheException.class)
        .satisfies(e -> {
          String message = e.getMessage();
          assertThat(message).startsWith("template dummy/hello: ");
          assertThat(message.length()).isLessThanOrEqualTo("template dummy/hello: ".length() + 501);
          assertThat(message).endsWith("…");
        });
  }

  @Test
  void syntaxErrorInOverrideNamesTheTemplate() {
    TemplateOverrides broken =
        TemplateOverrides.fromRepoFiles(
            Map.of(".emitkit/templates/dummy/hello.mustache", "{{#open}}\nnever closed\n"));
    assertThatThrownBy(() -> Templates.forGenerator("dummy", broken).render("hello", Map.of()))
        .isInstanceOf(MustacheException.class)
        .hasMessageStartingWith("template dummy/hello: ")
        .hasCauseInstanceOf(MustacheException.class);
  }

  @Test
  void syntaxErrorInBuiltInNamesTheTemplate() {
    assertThatThrownBy(() -> Templates.forGenerator("broken").render("syntax", Map.of()))
        .isInstanceOf(MustacheException.class)
        .hasMessageStartingWith("template broken/syntax: ")
        .hasCauseInstanceOf(MustacheException.class);
  }

  @Test
  void missingVariableInOverrideNamesTheTemplate() {
    assertThatThrownBy(() -> Templates.forGenerator("dummy", HELLO).render("hello", Map.of()))
        .isInstanceOf(MustacheException.class)
        .hasMessageStartingWith("template dummy/hello: ")
        .hasCauseInstanceOf(MustacheException.class);
  }

  @Test
  void missingVariableInBuiltInNamesTheTemplate() {
    assertThatThrownBy(() -> Templates.forGenerator("dummy").render("hello", Map.of()))
        .isInstanceOf(MustacheException.class)
        .hasMessageStartingWith("template dummy/hello: ");
  }
}
