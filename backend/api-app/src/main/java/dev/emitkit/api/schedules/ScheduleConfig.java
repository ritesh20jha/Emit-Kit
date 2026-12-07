package dev.emitkit.api.schedules;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The clock the schedule service reads "now" from. Production uses the system clock. */
@Configuration(proxyBeanMethods = false)
class ScheduleConfig {

  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }
}
