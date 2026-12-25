-- Event time and action time are UTC epoch milliseconds. The row for a correlation
-- key is a stable lock even when no matching situation exists yet.
CREATE TABLE correlation_locks (
    group_key VARCHAR(512) PRIMARY KEY
);

CREATE TABLE situations (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    group_key VARCHAR(512) NOT NULL,
    bank VARCHAR(64) NOT NULL,
    service_name VARCHAR(64) NOT NULL,
    environment_name VARCHAR(64) NOT NULL,
    region VARCHAR(64) NOT NULL,
    policy_id VARCHAR(128) NOT NULL,
    title VARCHAR(255) NOT NULL,
    severity VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL,
    delivery_status VARCHAR(16) NOT NULL,
    first_seen_ms BIGINT NOT NULL,
    last_seen_ms BIGINT NOT NULL,
    acknowledged_ms BIGINT,
    resolved_ms BIGINT,
    event_count BIGINT NOT NULL,
    action_sequence BIGINT NOT NULL,
    CHECK (status IN ('open', 'acknowledged', 'resolved')),
    CHECK (first_seen_ms <= last_seen_ms)
);
CREATE INDEX ix_situation_group ON situations (group_key, last_seen_ms);
CREATE INDEX ix_situation_activity ON situations (last_seen_ms);
CREATE INDEX ix_situation_reporting ON situations (first_seen_ms);

CREATE TABLE observations (
    arrival_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    bank VARCHAR(64) NOT NULL,
    event_id VARBINARY(128) NOT NULL,
    event_ms BIGINT NOT NULL,
    event_json TEXT NOT NULL,
    policy_version BIGINT NOT NULL,
    threshold_value DOUBLE NOT NULL,
    outcome VARCHAR(16) NOT NULL,
    situation_id BIGINT,
    UNIQUE (bank, event_id),
    FOREIGN KEY (situation_id) REFERENCES situations(id),
    CHECK (outcome IN ('opened', 'grouped', 'filtered'))
);
CREATE INDEX ix_evidence ON observations (situation_id, arrival_id);
CREATE INDEX ix_observation_time ON observations (event_ms, outcome);

-- Immutable lifecycle audit. Publishing state is kept separately.
CREATE TABLE situation_actions (
    situation_id BIGINT NOT NULL,
    sequence_no BIGINT NOT NULL,
    action_name VARCHAR(16) NOT NULL,
    actor VARCHAR(128) NOT NULL,
    action_ms BIGINT NOT NULL,
    PRIMARY KEY (situation_id, sequence_no),
    FOREIGN KEY (situation_id) REFERENCES situations(id)
);

CREATE TABLE notification_outbox (
    command_id VARCHAR(128) PRIMARY KEY,
    situation_id BIGINT NOT NULL,
    sequence_no BIGINT NOT NULL,
    command_json TEXT NOT NULL,
    next_attempt_ms BIGINT NOT NULL,
    claim_token VARCHAR(36),
    send_attempts INT NOT NULL DEFAULT 0,
    published_ms BIGINT,
    result_ms BIGINT,
    result_status VARCHAR(16),
    provider_attempts INT,
    UNIQUE (situation_id, sequence_no),
    FOREIGN KEY (situation_id, sequence_no) REFERENCES situation_actions(situation_id, sequence_no)
);
CREATE INDEX ix_outbox_due ON notification_outbox (published_ms, next_attempt_ms);
