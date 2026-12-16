package edu.campus.placement.core;

import java.sql.Timestamp;
import java.time.Clock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class JobExpiry {
    private final JdbcTemplate jdbc;
    private final Clock clock;

    JobExpiry(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 300000)
    public void closeExpired() {
        var now = Timestamp.from(clock.instant());
        jdbc.update("UPDATE job_postings SET status='CLOSED',updated_at=? WHERE status='PUBLISHED' AND application_deadline<=?", now, now);
    }
}
