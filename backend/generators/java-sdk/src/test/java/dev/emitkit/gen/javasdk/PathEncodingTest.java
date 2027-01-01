package dev.emitkit.gen.javasdk;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorOptions;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.gen.core.fixtures.FixtureSpecs;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class PathEncodingTest {

  @Test
  void literalTextIsPercentEncodedAsAUriNeeds() {
    assertThat(PathEncoding.encodeLiteral("/café items")).isEqualTo("/caf%C3%A9%20items");
    assertThat(PathEncoding.encodeLiteral("/a%20b")).isEqualTo("/a%20b");
    assertThat(PathEncoding.encodeLiteral("/50%")).isEqualTo("/50%25");
    assertThat(PathEncoding.encodeLiteral("/50%2")).isEqualTo("/50%252");
    assertThat(PathEncoding.encodeLiteral("/ab%cd")).isEqualTo("/ab%cd");
    assertThat(PathEncoding.encodeLiteral("/v1/things:batch?x=1"))
        .isEqualTo("/v1/things:batch?x=1");
  }

  @Test
  void reservedAndUnreservedMarksStayAsWritten() {
    assertThat(PathEncoding.encodeLiteral("/;!$'()*,+=&@:/#")).isEqualTo("/;!$'()*,+=&@:/#");
  }

  @Test
  void spaceIsPercent20NotPlus() {
    assertThat(PathEncoding.encodeLiteral("a b")).isEqualTo("a%20b");
  }

  @Test
  void controlCharactersAndIllegalAsciiAreEncoded() {
    assertThat(PathEncoding.encodeLiteral("\t\u007f")).isEqualTo("%09%7F");
    assertThat(PathEncoding.encodeLiteral("\"<>\\^`{|}")).isEqualTo("%22%3C%3E%5C%5E%60%7B%7C%7D");
  }

  @Test
  void bracketsAreEncodedBecauseUriRejectsThem() {
    assertThat(PathEncoding.encodeLiteral("/a[b]")).isEqualTo("/a%5Bb%5D");
  }

  @Test
  void aSurrogatePairIsOneCodePointOfFourBytes() {
    assertThat(PathEncoding.encodeLiteral("/\uD83D\uDE00")).isEqualTo("/%F0%9F%98%80");
  }

  @Test
  void generatedClientCarriesTheEncodedLiteral() {
    var names = new PackageNames("acme", "petstore-sdk", "petstore", "com.acme", "petstore-sdk");
    var ctx = new GeneratorContext(".emitkit/", "1.2.3", names, List.of("java"), Optional.empty());
    List<GeneratedFile> files = new JavaSdkGenerator().generate(FixtureSpecs.load("params"), ctx);
    // The unfixed client wrote the literal through JavaClientView.quote, which escapes é as \u00E9.
    assertThat(files)
        .anyMatch(f -> f.content().contains("\"/caf%C3%A9%20items\""))
        .noneMatch(
            f -> f.path().endsWith(".java") && f.content().contains("\"/caf\\u00E9 items\""));
  }

  @Test
  void generatedSearchApiTestExpectsTheEncodedLegacyPath() {
    var names = new PackageNames("acme", "petstore-sdk", "petstore", "com.acme", "petstore-sdk");
    // The JUnit tests are emitted only when generateTests is on.
    var ctx =
        new GeneratorContext(".emitkit/", "1.2.3", names, List.of("java"), Optional.empty())
            .withOptions(new GeneratorOptions(null, true));
    String test =
        new JavaSdkGenerator()
            .generate(FixtureSpecs.load("params"), ctx).stream()
                .filter(f -> f.path().endsWith("/SearchApiTest.java"))
                .findFirst()
                .orElseThrow()
                .content();
    // The example reference is x; assertEquals compares the path the client sent, raw.
    assertThat(test).contains("\"/legacy/x/caf%C3%A9%20items\"");
  }
}
