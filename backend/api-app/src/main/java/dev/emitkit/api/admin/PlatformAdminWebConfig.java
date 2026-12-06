package dev.emitkit.api.admin;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Registers {@link PlatformAdminInterceptor} on every path: the guard decides per request. */
@Configuration(proxyBeanMethods = false)
class PlatformAdminWebConfig implements WebMvcConfigurer {

  private final PlatformAdminInterceptor interceptor;

  PlatformAdminWebConfig(PlatformAdminInterceptor interceptor) {
    this.interceptor = interceptor;
  }

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry.addInterceptor(interceptor).addPathPatterns("/**");
  }
}
