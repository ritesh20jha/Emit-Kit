package dev.emitkit.gen.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.spec.lint.Severity;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TemplateOverridesTest {

  @Test
  void parsesGeneratorAndTemplateFromPath() {
    var o =
        TemplateOverrides.fromRepoFiles(
            Map.of(
                ".emitkit/templates/typescript-sdk/client.ts.mustache",
                "{{! emitkit-contract: 2 }}\nx\n"));
    assertThat(o.entries())
        .singleElement()
        .satisfies(e -> {
          assertThat(e.generator()).isEqualTo("typescript-sdk");
          assertThat(e.template()).isEqualTo("client.ts");
          assertThat(e.path()).isEqualTo(".emitkit/templates/typescript-sdk/client.ts.mustache");
          assertThat(e.source()).isEqualTo("{{! emitkit-contract: 2 }}\nx\n");
          assertThat(e.contractVersion()).isEqualTo(2);
          assertThat(e.contractLine()).isEqualTo(1);
        });
  }

  @Test
  void noMarker_hasNullVersionAndLine() {
    var o =
        TemplateOverrides.fromRepoFiles(
            Map.of(".emitkit/templates/typescript-sdk/client.ts.mustache", "x\n"));
    assertThat(o.entries())
        .singleElement()
        .satisfies(e -> {
          assertThat(e.contractVersion()).isNull();
          assertThat(e.contractLine()).isNull();
        });
  }

  @Test
  void acceptsNestedTemplateName() {
    var o =
        TemplateOverrides.fromRepoFiles(
            Map.of(".emitkit/templates/docs/examples/curl.mustache", "x"));
    assertThat(o.entries())
        .singleElement()
        .satisfies(e -> {
          assertThat(e.generator()).isEqualTo("docs");
          assertThat(e.template()).isEqualTo("examples/curl");
        });
    assertThat(o.sourceOf("docs", "examples/curl")).contains("x");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        ".emitkit/templates/docs/../x.mustache",
        ".emitkit/templates/docs/./x.mustache",
        ".emitkit/templates/docs//x.mustache",
        ".emitkit/templates/x.mustache"
      })
  void rejectsTraversalAndEmptySegments(String path) {
    assertThatThrownBy(() -> TemplateOverrides.fromRepoFiles(Map.of(path, "x")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(path);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        ".emitkit/other/x.mustache",
        "templates/x/y.mustache",
        ".emitkit/templates/x/y.md"
      })
  void rejectsOtherRootsAndExtensions(String path) {
    assertThatThrownBy(() -> TemplateOverrides.fromRepoFiles(Map.of(path, "x")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(path);
  }

  @Test
  void isOverridePath_matchesWhatFromRepoFilesAccepts() {
    assertThat(
            TemplateOverrides.isOverridePath(
                ".emitkit/templates/typescript-sdk/client.ts.mustache"))
        .isTrue();
    assertThat(TemplateOverrides.isOverridePath(".emitkit/templates/docs/examples/curl.mustache"))
        .isTrue();
    assertThat(TemplateOverrides.isOverridePath(".emitkit/templates/README.md")).isFalse();
    assertThat(TemplateOverrides.isOverridePath(".emitkit/templates/x/y.md")).isFalse();
    assertThat(TemplateOverrides.isOverridePath("x/.emitkit/templates/a/b.mustache")).isFalse();
  }

  @Test
  void noneHasNoEntries() {
    assertThat(TemplateOverrides.NONE.entries()).isEmpty();
  }

  @Test
  void olderContract_isWarning() {
    var o =
        TemplateOverrides.fromRepoFiles(
            Map.of(
                ".emitkit/templates/typescript-sdk/client.ts.mustache",
                "{{! emitkit-contract: 2 }}\n"));
    assertThat(o.contractFindings("typescript-sdk", 3))
        .singleElement()
        .satisfies(f -> {
          assertThat(f.ruleId()).isEqualTo("template-contract-outdated");
          assertThat(f.severity()).isEqualTo(Severity.WARNING);
          assertThat(f.jsonPath())
              .isEqualTo(".emitkit/templates/typescript-sdk/client.ts.mustache");
          assertThat(f.line()).isEqualTo(1);
          assertThat(f.message())
              .isEqualTo(
                  "template declares contract 2 but generator typescript-sdk is at contract 3");
        });
  }

  @Test
  void sameOrNewerContract_noFinding() {
    var same =
        TemplateOverrides.fromRepoFiles(
            Map.of(
                ".emitkit/templates/typescript-sdk/client.ts.mustache",
                "{{! emitkit-contract: 3 }}\n"));
    var newer =
        TemplateOverrides.fromRepoFiles(
            Map.of(
                ".emitkit/templates/typescript-sdk/client.ts.mustache",
                "{{! emitkit-contract: 4 }}\n"));
    assertThat(same.contractFindings("typescript-sdk", 3)).isEmpty();
    assertThat(newer.contractFindings("typescript-sdk", 3)).isEmpty();
  }

  @Test
  void missingMarker_isWarningWithNullLine() {
    var o =
        TemplateOverrides.fromRepoFiles(
            Map.of(".emitkit/templates/typescript-sdk/client.ts.mustache", "x\n"));
    assertThat(o.contractFindings("typescript-sdk", 3))
        .singleElement()
        .satisfies(f -> {
          assertThat(f.severity()).isEqualTo(Severity.WARNING);
          assertThat(f.message())
              .isEqualTo(
                  "template declares no emitkit-contract version; generator typescript-sdk is at contract 3");
          assertThat(f.line()).isNull();
        });
  }

  @Test
  void overflowingContractVersion_isInvalidWarningNotException() {
    var o =
        TemplateOverrides.fromRepoFiles(
            Map.of(
                ".emitkit/templates/typescript-sdk/client.ts.mustache",
                "x\n{{! emitkit-contract: 99999999999 }}\n"));
    assertThat(o.entries())
        .singleElement()
        .satisfies(e -> {
          assertThat(e.contractVersion()).isNull();
          assertThat(e.contractLine()).isEqualTo(2);
        });
    assertThat(o.contractFindings("typescript-sdk", 3))
        .singleElement()
        .satisfies(f -> {
          assertThat(f.line()).isEqualTo(2);
          assertThat(f.message())
              .isEqualTo(
                  "template declares an invalid emitkit-contract version; generator typescript-sdk is at contract 3");
        });
  }

  @Test
  void overlongPath_isNotAnOverridePathAndFromRepoFilesNamesItBriefly() {
    String path = ".emitkit/templates/docs/" + "a/".repeat(3000) + "x.mustache";
    assertThat(TemplateOverrides.isOverridePath(path)).isFalse();
    assertThatThrownBy(() -> TemplateOverrides.fromRepoFiles(Map.of(path, "x")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(path.substring(0, 100) + "…")
        .satisfies(e -> assertThat(e.getMessage().length()).isLessThan(200));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        ".emitkit/templates/docs/../x.mustache",
        ".emitkit/templates/docs/./x.mustache",
        ".emitkit/templates/../../etc/x.mustache"
      })
  void traversalPaths_areNotOverridePaths(String path) {
    assertThat(TemplateOverrides.isOverridePath(path)).isFalse();
  }

  @Test
  void findingsOnlyForThatGenerator() {
    var o =
        TemplateOverrides.fromRepoFiles(
            Map.of(
                ".emitkit/templates/typescript-sdk/client.ts.mustache",
                "{{! emitkit-contract: 2 }}\n"));
    assertThat(o.contractFindings("python-sdk", 3)).isEmpty();
  }
}
