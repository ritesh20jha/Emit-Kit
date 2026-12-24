package dev.emitkit.gen.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class GeneratorContextOptionsTest {

  @Test
  void fiveArgConstructor_usesDefaults() {
    var ctx = new GeneratorContext(".emitkit/", "1.0.0", names(), List.of(), Optional.empty());

    assertThat(ctx.options()).isEqualTo(GeneratorOptions.DEFAULTS);
    assertThat(ctx.options().generateTests()).isFalse();
  }

  @Test
  void withOptions_keepsEveryOtherComponent() {
    var ctx =
        new GeneratorContext(".emitkit/", "1.0.0", names(), List.of("go"), Optional.empty())
            .withOptions(new GeneratorOptions("/docs/", true));

    assertThat(ctx.options().docsSiteBasePath()).isEqualTo("/docs/");
    assertThat(ctx.sdkLanguages()).containsExactly("go");
  }

  @Test
  void withOptionsThenOverrides_keepsBoth() {
    var overrides =
        TemplateOverrides.fromRepoFiles(Map.of(".emitkit/templates/dummy/hello.mustache", "x"));
    var options = new GeneratorOptions("/docs/", true);

    var ctx =
        new GeneratorContext(".emitkit/", "1.0.0", names(), List.of(), Optional.empty())
            .withOptions(options)
            .withTemplateOverrides(overrides);

    assertThat(ctx.options()).isEqualTo(options);
    assertThat(ctx.templateOverrides()).isSameAs(overrides);
  }

  @Test
  void withOverridesThenOptions_keepsBoth() {
    var overrides =
        TemplateOverrides.fromRepoFiles(Map.of(".emitkit/templates/dummy/hello.mustache", "x"));
    var options = new GeneratorOptions("/docs/", true);

    var ctx =
        new GeneratorContext(".emitkit/", "1.0.0", names(), List.of(), Optional.empty())
            .withTemplateOverrides(overrides)
            .withOptions(options);

    assertThat(ctx.options()).isEqualTo(options);
    assertThat(ctx.templateOverrides()).isSameAs(overrides);
  }

  @Test
  void nullOptionsRejected() {
    var base = new GeneratorContext(".emitkit/", "1.0.0", names(), List.of(), Optional.empty());

    assertThatThrownBy(() -> base.withOptions(null)).isInstanceOf(NullPointerException.class);
  }

  @Test
  void twoArgOptions_haveNoDirectPublishGenerators() {
    assertThat(new GeneratorOptions("/p/", true).directPublishGenerators()).isEmpty();
    assertThat(GeneratorOptions.DEFAULTS.directPublishGenerators()).isEmpty();
  }

  @Test
  void directPublishGenerators_areCopied() {
    var source = new HashSet<>(Set.of(GeneratorId.TS_SDK));
    var options = new GeneratorOptions(null, false, source);

    source.add(GeneratorId.PY_SDK);

    assertThat(options.directPublishGenerators()).containsExactly(GeneratorId.TS_SDK);
    assertThatThrownBy(() -> options.directPublishGenerators().add(GeneratorId.PY_SDK))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void nullDirectPublishGeneratorsRejected() {
    assertThatThrownBy(() -> new GeneratorOptions(null, false, null))
        .isInstanceOf(NullPointerException.class);
  }

  @Test
  void packageNames_fiveArgConstructor_leavesV2CoordinatesNull() {
    assertThat(new PackageNames(null, "pets", null, null, null).goModulePath()).isNull();
  }

  private static PackageNames names() {
    return new PackageNames("acme", "petstore", null, null, null);
  }
}
