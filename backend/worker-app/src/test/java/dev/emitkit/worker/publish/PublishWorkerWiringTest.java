package dev.emitkit.worker.publish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.ProjectConfigRepository;
import dev.emitkit.domain.ProjectPublishTargetRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.PublishCredentialRepository;
import dev.emitkit.domain.PublishJobRecordRepository;
import dev.emitkit.domain.SdkVersionRepository;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.storage.ArtifactStorage;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.worker.sandbox.PublishSandboxRunner;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.PlatformTransactionManager;

/** The publish worker beans exist only with the publish sandbox on, and their wiring resolves. */
class PublishWorkerWiringTest {

  private final ApplicationContextRunner context =
      new ApplicationContextRunner()
          .withUserConfiguration(
              PublishWorkerConfig.class,
              NpmPublisher.class,
              PublishPackageLoader.class,
              PublishLogStore.class,
              PublishJobPlanner.class,
              PublishJobRunner.class,
              PublishRetryRouter.class,
              PublishJobListener.class)
          .withBean(PublishJobRecordRepository.class, () -> mock(PublishJobRecordRepository.class))
          .withBean(
              ProjectPublishTargetRepository.class,
              () -> mock(ProjectPublishTargetRepository.class))
          .withBean(
              PublishCredentialRepository.class, () -> mock(PublishCredentialRepository.class))
          .withBean(ProjectRepository.class, () -> mock(ProjectRepository.class))
          .withBean(GenerationRunRepository.class, () -> mock(GenerationRunRepository.class))
          .withBean(ProjectConfigRepository.class, () -> mock(ProjectConfigRepository.class))
          .withBean(SdkVersionRepository.class, () -> mock(SdkVersionRepository.class))
          .withBean(SpecSourceRepository.class, () -> mock(SpecSourceRepository.class))
          .withBean(SecretCipher.class, () -> mock(SecretCipher.class))
          .withBean(VcsProvider.class, () -> mock(VcsProvider.class))
          .withBean(PublishSandboxRunner.class, () -> mock(PublishSandboxRunner.class))
          .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
          .withBean(RabbitTemplate.class, () -> mock(RabbitTemplate.class))
          .withBean(ArtifactStorage.class, () -> mock(ArtifactStorage.class));

  @Test
  void flagOff_noPublishConsumerBeans() {
    context.run(ctx -> {
      assertThat(ctx).doesNotHaveBean(NpmPublisher.class);
      assertThat(ctx).doesNotHaveBean(PublishPackageLoader.class);
      assertThat(ctx).doesNotHaveBean(PublishLogStore.class);
      assertThat(ctx).doesNotHaveBean(PublishJobPlanner.class);
      assertThat(ctx).doesNotHaveBean(PublishJobRunner.class);
      assertThat(ctx).doesNotHaveBean(PublishRetryRouter.class);
      assertThat(ctx).doesNotHaveBean(PublishJobListener.class);
    });
  }

  @Test
  void flagOn_wiringResolves() {
    context
        .withPropertyValues("emitkit.publish.sandbox.enabled=true")
        .run(ctx -> {
          assertThat(ctx).hasNotFailed();
          assertThat(ctx).hasSingleBean(NpmPublisher.class);
          assertThat(ctx).hasSingleBean(PublishPackageLoader.class);
          assertThat(ctx).hasSingleBean(PublishLogStore.class);
          assertThat(ctx).hasSingleBean(PublishJobPlanner.class);
          assertThat(ctx).hasSingleBean(PublishJobRunner.class);
          assertThat(ctx).hasSingleBean(PublishRetryRouter.class);
          assertThat(ctx).hasSingleBean(PublishJobListener.class);
        });
  }
}
