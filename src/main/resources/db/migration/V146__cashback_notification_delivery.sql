CREATE TABLE cashback_notification_events (
    id BIGINT NOT NULL AUTO_INCREMENT,
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    generation BIGINT NOT NULL,
    order_id BIGINT NOT NULL,
    trigger_type VARCHAR(16) NOT NULL,
    state VARCHAR(16) NOT NULL,
    attempt_count INT NOT NULL DEFAULT 0,
    next_at DATETIME(6) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    finished_at DATETIME(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_cashback_notification (client_id, store_id, order_id, trigger_type),
    KEY idx_cashback_notification_due (client_id, state, next_at, id),
    CONSTRAINT fk_cashback_notification_credit FOREIGN KEY (client_id, store_id, order_id)
        REFERENCES cashback_credits (client_id, store_id, order_id)
);

CREATE TABLE cashback_notification_attempts (
    event_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    started_at DATETIME(6) NOT NULL,
    finished_at DATETIME(6),
    outcome VARCHAR(24),
    PRIMARY KEY (event_id, attempt_no),
    CONSTRAINT fk_cashback_notification_attempt FOREIGN KEY (event_id)
        REFERENCES cashback_notification_events (id)
);

CREATE TABLE cashback_notification_suppressions (
    recipient VARCHAR(254) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    PRIMARY KEY (recipient)
);

ALTER TABLE cashback_credits
    ADD KEY idx_cashback_notification_candidates (client_id, state, expires_at, store_id, order_id);
