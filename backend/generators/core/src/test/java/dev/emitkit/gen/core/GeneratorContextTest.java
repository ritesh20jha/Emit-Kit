package dev.emitkit.gen.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class GeneratorContextTest {

  @Test
  void fiveArgConstructorUsesNoOverrides() {
    var ctx = new GeneratorContext(".emitkit/", "1.0.0", names(), List.of(), Optional.empty());

    assertThat(ctx.templateOverrides()).isEqualTo(TemplateOverrides.NONE);
  }

  @Test
  void withTemplateOverrides_returnsCopyWithOverrides() {
    var base = new GeneratorContext(".emitkit/", "1.0.0", names(), List.of(), Optional.empty());
    var overrides =
        TemplateOverrides.fromRepoFiles(Map.of(".emitkit/templates/dummy/hello.mustache", "x"));

    var ctx = base.withTemplateOverrides(overrides);

    assertThat(ctx.templateOverrides()).isSameAs(overrides);
    assertThat(ctx.outputDir()).isEqualTo(".emitkit/");
    assertThat(ctx.version()).isEqualTo("1.0.0");
    assertThat(ctx.names()).isEqualTo(base.names());
    assertThat(ctx.sdkLanguages()).isEqualTo(base.sdkLanguages());
    assertThat(ctx.ai()).isEqualTo(base.ai());
    assertThat(base.templateOverrides()).isEqualTo(TemplateOverrides.NONE);
  }

  @Test
  void nullOverridesRejected() {
    var base = new GeneratorContext(".emitkit/", "1.0.0", names(), List.of(), Optional.empty());

    assertThatThrownBy(() -> base.withTemplateOverrides(null))
        .isInstanceOf(NullPointerException.class);
  }

  private static PackageNames names() {
    return new PackageNames("acme", "petstore", null, null, null);
  }
}
