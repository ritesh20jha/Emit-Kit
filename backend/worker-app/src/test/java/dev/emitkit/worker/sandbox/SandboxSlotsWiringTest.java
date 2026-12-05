package dev.emitkit.worker.sandbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The real {@link SandboxConfig} wiring must expose the Docker runner as the {@link SandboxSlots}
 * bean. The check reads the declared return type from the bean definition, so it does not depend on
 * whether the bean has been created yet.
 */
class SandboxSlotsWiringTest {

  @Test
  void sandboxRunnerBeanIsDeclaredAsDockerSandboxRunner() {
    try (ConfigurableApplicationContext ctx = app().run()) {
      var definition =
          (AnnotatedBeanDefinition) ctx.getBeanFactory().getBeanDefinition("sandboxRunner");

      assertThat(definition.getFactoryMethodMetadata().getReturnTypeName())
          .isEqualTo(DockerSandboxRunner.class.getName());
    }
  }

  /**
   * End-to-end check that the lookup resolves. It also passed before the bean-type fix, so {@link
   * #sandboxRunnerBeanIsDeclaredAsDockerSandboxRunner} is the regression guard.
   */
  @Test
  void sandboxSlotsLookupResolvesTheDockerRunner() {
    try (ConfigurableApplicationContext ctx = app().run()) {
      SandboxSlots slots = ctx.getBeanProvider(SandboxSlots.class).getIfAvailable();

      assertThat(slots).isInstanceOf(DockerSandboxRunner.class);
      assertThat(slots.snapshot()).isEqualTo(new SandboxSlotSnapshot(0, 4, 0));
    }
  }

  private static SpringApplication app() {
    SpringApplication app = new SpringApplication(SandboxConfig.class);
    app.setWebApplicationType(WebApplicationType.NONE);
    Map<String, Object> props = new HashMap<>();
    props.put("emitkit.sandbox.docker-host", "unix:///nonexistent-emitkit/docker.sock");
    props.put("emitkit.sandbox.runtime", "runc");
    app.setDefaultProperties(props);
    return app;
  }
}
