-- Only a failed Kafka publication creates a row. NULL next_try_ms parks
-- exhausted retries for inspection and explicit operator intervention.
CREATE TABLE publication_retry (
    bank VARCHAR(32) NOT NULL,
    event_id VARBINARY(128) NOT NULL,
    partition_key VARCHAR(512) NOT NULL,
    payload TEXT NOT NULL,
    attempts INT NOT NULL,
    next_try_ms BIGINT,
    lease_token VARCHAR(36),
    PRIMARY KEY (bank, event_id)
);
CREATE INDEX ix_retry_due ON publication_retry(next_try_ms);
