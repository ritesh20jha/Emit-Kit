package dev.emitkit.gen.compile;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.javasdk.JavaTests;
import dev.emitkit.gen.pythonsdk.PyTests;
import dev.emitkit.gen.typescriptsdk.TsTests;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The toolchain image installs the test runners that the generated tests need, and the generators
 * pin the same versions as constants. The Dockerfile and vendor build cannot read Java constants,
 * so this test fails when they drift apart. It reads the files only and needs no Docker.
 */
class ToolchainTestVersionsTest {

  private static final Path TOOLCHAIN = Path.of("../../../deploy/docker/toolchain");
  private static final Pattern VAL = Pattern.compile("val (\\w+) = \"([^\"]+)\"");
  private static final Pattern REFERENCE = Pattern.compile("\\$(\\w+)");

  @Test
  void dockerfileAndVendorPinsMatchTheGeneratorConstants() {
    String dockerfile = read("Dockerfile");
    String vendor = resolveVals(read("vendor/build.gradle.kts"));
    String junitPlatform = JavaTests.JUNIT.replaceFirst("^5\\.", "1.");

    assertThat(JavaTests.JUNIT).isEqualTo("5.13.4");
    assertThat(junitPlatform).isEqualTo("1.13.4");

    assertPinned(dockerfile, "vitest@" + TsTests.VITEST_VERSION);
    assertPinned(dockerfile, "pytest==" + PyTests.PYTEST_VERSION);
    assertPinned(dockerfile, "Include=\"xunit\" Version=\"2.9.3\"");
    assertPinned(dockerfile, "Include=\"xunit.runner.visualstudio\" Version=\"2.8.2\"");
    assertPinned(dockerfile, "Include=\"Microsoft.NET.Test.Sdk\" Version=\"17.14.1\"");
    assertPinned(vendor, "org.junit.platform:junit-platform-console-standalone:" + junitPlatform);
    assertPinned(vendor, "org.jetbrains.kotlin:kotlin-test-junit5:2.1.0");
    assertPinned(vendor, "io.ktor:ktor-client-mock-jvm:3.0.3");
  }

  @Test
  void aPinIsNotMatchedByALongerVersion() {
    assertThat(isPinned("vitest@3.2.40 \\", "vitest@3.2.4")).isFalse();
    assertThat(isPinned("vitest@3.2.4 \\", "vitest@3.2.4")).isTrue();
  }

  /** Fails unless {@code pin} occurs in {@code text} as a whole version, not as a prefix of one. */
  private static void assertPinned(String text, String pin) {
    assertThat(isPinned(text, pin)).as("pinned: " + pin).isTrue();
  }

  private static boolean isPinned(String text, String pin) {
    return Pattern.compile(Pattern.quote(pin) + "(?![\\w.\\-])").matcher(text).find();
  }

  /**
   * The file with each {@code $name} that a {@code val name = "value"} declares replaced by its
   * value.
   */
  private static String resolveVals(String text) {
    Map<String, String> vals = new HashMap<>();
    Matcher declared = VAL.matcher(text);
    while (declared.find()) {
      vals.put(declared.group(1), declared.group(2));
    }
    Matcher reference = REFERENCE.matcher(text);
    StringBuilder resolved = new StringBuilder();
    while (reference.find()) {
      String value = vals.getOrDefault(reference.group(1), reference.group(0));
      reference.appendReplacement(resolved, Matcher.quoteReplacement(value));
    }
    reference.appendTail(resolved);
    return resolved.toString();
  }

  private static String read(String relative) {
    try {
      return Files.readString(TOOLCHAIN.resolve(relative), UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
