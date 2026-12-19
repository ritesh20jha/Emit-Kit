package dev.emitkit.gen.kotlinsdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.gen.core.fixtures.FixtureSpecs;
import dev.emitkit.gen.core.golden.GoldenFiles;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.Info;
import dev.emitkit.spec.model.SecurityScheme;
import dev.emitkit.spec.model.SecurityScheme.Kind;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class KotlinSdkGeneratorTest {

  private static final String ROOT = ".emitkit/sdk/kotlin/";
  private static final String SRC = ROOT + "src/main/kotlin/com/acme/petskt/";

  private final KotlinSdkGenerator generator = new KotlinSdkGenerator();

  @ParameterizedTest
  @ValueSource(
      strings = {
        "petstore",
        "auth-schemes",
        "polymorphism",
        "enums",
        "pagination",
        "no-operation-ids",
        "reserved-words",
        "deep-nesting",
        "multi-tag",
        "bookshelf"
      })
  void matchesGolden(String fixture) {
    GoldenFiles.assertMatches(fixture, generator.generate(FixtureSpecs.load(fixture), ctx()));
  }

  @Test
  void outputIsByteStable() {
    ApiModel model = FixtureSpecs.load("bookshelf");
    assertThat(generator.generate(model, ctx())).isEqualTo(generator.generate(model, ctx()));
  }

  @Test
  void idIsKOTLIN_SDK() {
    assertThat(generator.id()).isEqualTo(GeneratorId.KOTLIN_SDK);
  }

  @Test
  void buildFileCarriesGroupAndVersion() {
    assertThat(content("petstore", ROOT + "build.gradle.kts"))
        .contains(
            "group = \"com.acme\"",
            "version = \"1.0.0\"",
            "kotlin(\"jvm\") version \"2.1.0\"",
            "ktor-client-core:3.0.3");
  }

  @Test
  void editorconfigDisablesTheRulesKtlintCannotAutocorrect() {
    assertThat(content("petstore", ROOT + ".editorconfig"))
        .contains(
            "max_line_length = off",
            "ktlint_standard_filename = disabled",
            "ktlint_standard_property-naming = disabled",
            "ktlint_standard_enum-entry-name-case = disabled",
            "ktlint_standard_class-naming = disabled");
  }

  @Test
  void settingsNamesTheArtifact() {
    assertThat(content("petstore", ROOT + "settings.gradle.kts"))
        .contains("rootProject.name = \"pets-kt\"");
  }

  @Test
  void packageIsGroupPlusSanitisedArtifact() {
    assertThat(content("petstore", SRC + "PetstoreClient.kt"))
        .startsWith("package com.acme.petskt\n");
  }

  @Test
  void clientIsTitleCasedAndSuffixedOnce() {
    assertThat(content("petstore", SRC + "PetstoreClient.kt"))
        .contains("class PetstoreClient(", "    config: ClientConfig,", ") {");
  }

  @Test
  void configDslSetsBaseUrlAndAuth() {
    assertThat(content("auth-schemes", SRC + "ClientConfig.kt"))
        .contains("var bearerToken: String? = null", "val apiKeys: MutableMap<String, String>");
    assertThat(content("bookshelf", SRC + "ClientConfig.kt"))
        .contains("var baseUrl: String = \"https://api.bookshelf.example.com/v1\"");
  }

  @Test
  void sendTakesTheSecurityRequirementsAndRequiresABaseUrl() {
    assertThat(content("petstore", SRC + "Transport.kt"))
        .contains(
            "security: List<List<String>>",
            "baseUrl is required",
            "trimEnd('/')",
            "expectSuccess = false");
  }

  @Test
  void clientIsClosableAndClosesOnlyTheHttpClientItCreated() {
    assertThat(content("petstore", SRC + "PetstoreClient.kt"))
        .contains(": AutoCloseable {", "if (ownsHttp) http.close()");
  }

  @Test
  void schemeNamesAreEscapedAsKotlinLiteralsInTransport() {
    String name = "a\"b$c\\d";
    ApiModel base = FixtureSpecs.load("petstore");
    ApiModel model =
        new ApiModel(
            base.info(),
            base.servers(),
            Map.of(name, new SecurityScheme(name, Kind.API_KEY, "header", "X-Key", null)),
            base.tags(),
            base.operations(),
            base.schemas());

    String transport = content(generator.generate(model, ctx()), SRC + "Transport.kt");
    String literal = KotlinNames.literal(name);

    // The when branches carry the label; the condition and the apply expression repeat the literal
    // too.
    assertThat(transport)
        .contains(
            literal + " -> config.apiKeys.containsKey(" + literal + ")",
            literal
                + " -> request.headers.set(\"X-Key\", config.apiKeys.getValue("
                + literal
                + "))")
        .doesNotContain("\"" + name + "\"", name + " -> ");
  }

  @Test
  void apiExceptionCarriesStatusAndBody() {
    assertThat(content("petstore", SRC + "ApiException.kt"))
        .contains(
            "open class ApiException(",
            "    val statusCode: Int,",
            "    val body: String,",
            ") : RuntimeException(\"HTTP $statusCode\")");
  }

  @Test
  void noWildcardImportsAnywhere() {
    assertThat(generate("petstore", ctx()))
        .filteredOn(f -> f.path().endsWith(".kt"))
        .allSatisfy(f -> assertThat(f.content()).doesNotContainPattern("(?m)^import .*\\.\\*$"));
  }

  @Test
  void customStubIsMarked() {
    assertThat(generate("petstore", ctx()))
        .filteredOn(f -> f.path().equals(SRC + "custom/CustomExtensions.kt"))
        .singleElement()
        .satisfies(f -> {
          assertThat(f.kind()).isEqualTo(FileKind.CUSTOM_STUB);
          assertThat(f.content()).contains("internal object CustomExtensions");
        });
  }

  @Test
  void packageSegmentsAreSanitised() {
    assertThat(KotlinNames.packageOf("com.acme", "pets-kt")).isEqualTo("com.acme.petskt");
    assertThat(KotlinNames.packageOf("com.fun", "2pets")).isEqualTo("com.fun_._2pets");
    assertThat(KotlinNames.packageOf("com.acme", "---")).isEqualTo("com.acme.sdk");
  }

  @Test
  void missingGroupIdFailsWithAClearMessage() {
    assertThatThrownBy(
            () -> generator.generate(FixtureSpecs.load("petstore"), ctx(null, "pets-kt")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("kotlinGroupId is required for kotlin");
  }

  @Test
  void missingArtifactIdFailsWithAClearMessage() {
    assertThatThrownBy(
            () -> generator.generate(FixtureSpecs.load("petstore"), ctx("com.acme", " ")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("kotlinArtifactId is required for kotlin");
  }

  @Test
  void titleCommentMarkersNeverReachTheOutputRaw() {
    ApiModel base = FixtureSpecs.load("petstore");
    ApiModel hostile =
        new ApiModel(
            new Info("Pets */ /* Api", "1.0.0", null, null),
            base.servers(),
            base.securitySchemes(),
            base.tags(),
            base.operations(),
            base.schemas());
    // The templates carry block comments of their own, so compare with the clean output: the title
    // must add no comment markers.
    assertThat(commentMarkers(generator.generate(hostile, ctx())))
        .isEqualTo(commentMarkers(generator.generate(base, ctx())));
    assertThat(commentMarkers(generator.generate(base, ctx()))).isPositive();
  }

  private static int commentMarkers(List<GeneratedFile> files) {
    int count = 0;
    for (GeneratedFile file : files) {
      if (file.path().endsWith(".kt")) {
        count += countOf(file.content(), "/*") + countOf(file.content(), "*/");
      }
    }
    return count;
  }

  private static int countOf(String text, String token) {
    return (text.length() - text.replace(token, "").length()) / token.length();
  }

  private static GeneratorContext ctx() {
    return ctx("com.acme", "pets-kt");
  }

  private static GeneratorContext ctx(String kotlinGroupId, String kotlinArtifactId) {
    return new GeneratorContext(
        ".emitkit/",
        "1.0.0",
        new PackageNames(
            null, "pets", null, null, null, null, null, kotlinGroupId, kotlinArtifactId),
        List.of("kotlin"),
        Optional.empty());
  }

  private List<GeneratedFile> generate(String fixture, GeneratorContext ctx) {
    return generator.generate(FixtureSpecs.load(fixture), ctx);
  }

  private String content(String fixture, String path) {
    return content(generate(fixture, ctx()), path);
  }

  private static String content(List<GeneratedFile> files, String path) {
    return files.stream().filter(f -> f.path().equals(path)).findFirst().orElseThrow().content();
  }
}
