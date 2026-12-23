package soa.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Rows created before the {@code @Version} column existed have a NULL version, which Hibernate
 * treats as "never persisted". Backfill them to 0 once at startup so optimistic locking works
 * on pre-existing data (e.g. databases restored from an earlier release).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RoomVersionBackfill implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(RoomVersionBackfill.class);
    private final JdbcTemplate jdbc;

    public RoomVersionBackfill(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(String... args) {
        try {
            int updated = jdbc.update("UPDATE rooms SET version = 0 WHERE version IS NULL");
            if (updated > 0) {
                log.info("Backfilled optimistic-lock version=0 on {} legacy room rows", updated);
            }
        } catch (Exception e) {
            log.warn("Room version backfill skipped: {}", e.getMessage());
        }
    }
}
