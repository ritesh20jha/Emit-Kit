package dev.emitkit.api.flags;

import dev.emitkit.domain.FeatureFlags;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Declares the api-app's {@link FeatureFlags} and registers {@link RequiresFlagInterceptor} on the
 * API. The interceptor comes through a provider so that building it does not run inside the MVC
 * configuration.
 *
 * <p>This class is a {@code WebMvcConfigurer}, so {@code @WebMvcTest} slices scan it without a
 * {@code JdbcClient}. The flag bean is {@code @Lazy} so that a slice does not create it at startup.
 * Only a flagged request needs it.
 */
@Configuration(proxyBeanMethods = false)
class FeatureFlagWebConfig implements WebMvcConfigurer {

  private final ObjectProvider<RequiresFlagInterceptor> interceptor;

  FeatureFlagWebConfig(ObjectProvider<RequiresFlagInterceptor> interceptor) {
    this.interceptor = interceptor;
  }

  @Bean
  @Lazy
  FeatureFlags featureFlags(JdbcClient jdbc) {
    return new FeatureFlags(jdbc, Clock.systemUTC());
  }

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry.addInterceptor(interceptor.getObject()).addPathPatterns("/api/v1/**");
  }
}
