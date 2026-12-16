package edu.campus.placement.auth;

import java.time.Clock;
import java.util.Optional;
import org.springframework.context.annotation.*;
import org.springframework.data.auditing.DateTimeProvider;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
@EnableJpaAuditing(dateTimeProviderRef="auditTime")
class AuthConfig {
    @Bean Clock clock() { return Clock.systemUTC(); }
    @Bean DateTimeProvider auditTime(Clock clock) { return () -> Optional.of(clock.instant()); }
    @Bean BCryptPasswordEncoder encoder() { return new BCryptPasswordEncoder(12); }
}
