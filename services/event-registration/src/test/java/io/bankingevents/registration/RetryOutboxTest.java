package io.bankingevents.registration;

import io.bankingevents.registration.RetryOutbox.Publication;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import static org.assertj.core.api.Assertions.assertThat;

class RetryOutboxTest {
    @Test
    void leasesProtectAgainstStaleCallbacksAndExhaustedRowsStopRetrying() {
        var database = new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__create_registration_retry.sql"))
                .execute(database);
        var sql = new JdbcTemplate(database);
        var first = new RetryOutbox(sql);
        var second = new RetryOutbox(sql);
        var event = new Publication("crest", "Evt-99", "key", "{}");
        first.store(event, 0);
        assertThat(second.claim(999)).isEmpty();
        var stale = first.claim(1000).get(0);
        assertThat(stale.publication()).isEqualTo(event);
        assertThat(second.claim(1000)).isEmpty();

        long now = 122000;
        var current = second.claim(now).get(0);
        assertThat(first.finish(stale, true, now)).isFalse();
        for (int attempt = 2; attempt <= RetryOutbox.MAX_ATTEMPTS; attempt++) {
            assertThat(current.attempt()).isEqualTo(attempt);
            assertThat(second.finish(current, false, now)).isTrue();
            now += 1000L << (attempt - 1);
            assertThat(second.claim(now - 1)).isEmpty();
            if (attempt < RetryOutbox.MAX_ATTEMPTS) current = second.claim(now).get(0);
        }
        assertThat(second.claim(Long.MAX_VALUE)).isEmpty();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM publication_retry WHERE next_try_ms IS NULL", Integer.class))
                .isEqualTo(1);

        first.store(new Publication("crest", "evt-99", "other-key", "{}"), 0);
        assertThat(first.finish(first.claim(1000).get(0), true, 1000)).isTrue();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM publication_retry", Integer.class)).isEqualTo(1);
    }
}
