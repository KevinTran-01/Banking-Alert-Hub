-- One durable row per lifecycle command. A terminal row doubles as its result outbox.
CREATE TABLE delivery_jobs (
    command_id     VARCHAR(128) PRIMARY KEY,
    situation_id   VARCHAR(128) NOT NULL,
    sequence_no    BIGINT NOT NULL,
    event_action   VARCHAR(16) NOT NULL,
    policy_title   VARCHAR(255) NOT NULL,
    severity       VARCHAR(16) NOT NULL,
    destination    VARCHAR(16) NOT NULL,
    outcome        VARCHAR(16) NOT NULL DEFAULT 'pending',
    attempts       INT NOT NULL DEFAULT 0,
    last_error     VARCHAR(32),
    due_ms         BIGINT NOT NULL,
    claim_token    VARCHAR(36),
    completed_ms   BIGINT,
    reported       BOOLEAN NOT NULL DEFAULT FALSE,
    CONSTRAINT uq_delivery_sequence UNIQUE (situation_id, sequence_no),
    CONSTRAINT chk_delivery_action CHECK (event_action IN ('trigger', 'acknowledge', 'resolve')),
    CONSTRAINT chk_delivery_outcome CHECK (outcome IN ('pending', 'simulated', 'delivered', 'failed'))
);
CREATE INDEX ix_delivery_ready ON delivery_jobs (reported, outcome, due_ms);
