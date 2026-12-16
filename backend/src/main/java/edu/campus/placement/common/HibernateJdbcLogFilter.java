package edu.campus.placement.common;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.regex.Pattern;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.springframework.stereotype.Component;

/** Hibernate emits the SQL diagnostic and the driver's untrusted message as separate events. */
@Component
final class HibernateJdbcLogFilter extends TurboFilter {
    private static final Pattern DIAGNOSTIC =
            Pattern.compile("HHH000247: ErrorCode: -?[0-9]+, SQLState: (?:[A-Z0-9]{5}|null)");
    private final LoggerContext logging = (LoggerContext) LoggerFactory.getILoggerFactory();

    @PostConstruct
    void install() {
        setContext(logging);
        start();
        logging.addTurboFilter(this);
    }

    @PreDestroy
    void uninstall() {
        logging.getTurboFilterList().remove(this);
        stop();
    }

    @Override
    public FilterReply decide(Marker marker, Logger logger, Level level, String message,
                              Object[] arguments, Throwable failure) {
        if (!logger.getName().equals("org.hibernate.orm.jdbc.error")) return FilterReply.NEUTRAL;
        // Allow level checks and code-only events. Never pass a throwable or raw JDBC text to appenders.
        if (failure != null || (arguments != null && arguments.length != 0)) return FilterReply.DENY;
        return message == null || DIAGNOSTIC.matcher(message).matches() ? FilterReply.NEUTRAL : FilterReply.DENY;
    }
}
