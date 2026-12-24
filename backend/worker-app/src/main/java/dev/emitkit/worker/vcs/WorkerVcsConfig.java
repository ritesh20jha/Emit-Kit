package dev.emitkit.worker.vcs;

import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.domain.OAuthAccountRepository;
import dev.emitkit.domain.UserRepository;
import dev.emitkit.vcs.TokenSource;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.vcs.github.GitHubProperties;
import dev.emitkit.vcs.github.GitHubVcsProvider;
import dev.emitkit.vcs.ratelimit.RateLimitStore;
import dev.emitkit.vcs.ratelimit.RedisRateLimitStore;
import dev.emitkit.vcs.ratelimit.Sleeper;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.AnyNestedCondition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ConfigurationCondition.ConfigurationPhase;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * The GitHub {@link VcsProvider} with the worker's token lookup and quota store. Enabled with the
 * pipeline or with the publish sandbox, since both read the package or the spec from GitHub with a
 * user's token, and the token lookup needs the database.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(WorkerVcsConfig.PipelineOrPublish.class)
@EnableConfigurationProperties(GitHubProperties.class)
public class WorkerVcsConfig {

  /** Active when either the generation pipeline or the publish sandbox is on. */
  static final class PipelineOrPublish extends AnyNestedCondition {

    PipelineOrPublish() {
      super(ConfigurationPhase.REGISTER_BEAN);
    }

    @ConditionalOnProperty(
        prefix = "emitkit.worker.pipeline",
        name = "enabled",
        havingValue = "true")
    static final class Pipeline {}

    @ConditionalOnProperty(
        prefix = "emitkit.publish.sandbox",
        name = "enabled",
        havingValue = "true")
    static final class Publish {}
  }

  @Bean
  TokenSource tokenSource(
      UserRepository users, OAuthAccountRepository accounts, SecretCipher cipher) {
    return new DbTokenSource(users, accounts, cipher);
  }

  @Bean
  RateLimitStore rateLimitStore(StringRedisTemplate redis) {
    return new RedisRateLimitStore(redis);
  }

  @Bean
  VcsProvider vcsProvider(GitHubProperties props, TokenSource tokens, RateLimitStore rateLimits) {
    return new BackgroundVcsProvider(
        new GitHubVcsProvider(props, tokens, null, rateLimits, Clock.systemUTC(), Sleeper.SYSTEM));
  }
}
