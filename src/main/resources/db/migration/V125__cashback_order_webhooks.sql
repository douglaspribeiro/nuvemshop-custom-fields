ALTER TABLE cashback_installations
    ADD COLUMN webhook_route CHAR(36) NULL,
    ADD COLUMN orders_retry_after DATETIME(6) NULL,
    ADD COLUMN revoked_at DATETIME(6) NULL,
    ADD UNIQUE KEY uk_cashback_webhook_route (webhook_route);

CREATE TABLE cashback_webhook_provisions (
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    generation BIGINT NOT NULL,
    callback_url VARCHAR(512) NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    attempts INT NOT NULL DEFAULT 0,
    next_attempt DATETIME(6) NOT NULL,
    claim_token CHAR(36) NULL,
    claim_until DATETIME(6) NULL,
    last_error VARCHAR(32) NULL,
    PRIMARY KEY (client_id, store_id, generation),
    KEY idx_cashback_provision_due (client_id, state, next_attempt, claim_until)
);

CREATE TABLE cashback_webhook_provision_replays (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    generation BIGINT NOT NULL,
    actor VARCHAR(128) NOT NULL,
    reason VARCHAR(32) NOT NULL,
    requested_at DATETIME(6) NOT NULL,
    previous_attempts INT NOT NULL,
    previous_error VARCHAR(32) NULL
);

CREATE TABLE cashback_order_jobs (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    generation BIGINT NOT NULL,
    order_id BIGINT NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    signal_count BIGINT NOT NULL DEFAULT 1,
    attempts INT NOT NULL DEFAULT 0,
    next_attempt DATETIME(6) NOT NULL,
    claim_token CHAR(36) NULL,
    claim_until DATETIME(6) NULL,
    last_error VARCHAR(32) NULL,
    observed_version DATETIME(6) NULL,
    order_status VARCHAR(32) NULL,
    payment_status VARCHAR(32) NULL,
    paid_at DATETIME(6) NULL,
    UNIQUE KEY uk_cashback_order_job (client_id, store_id, generation, order_id),
    KEY idx_cashback_order_due (client_id, state, next_attempt, claim_until, id)
);

CREATE TABLE cashback_order_receipts (
    job_id BIGINT NOT NULL,
    event VARCHAR(32) NOT NULL,
    received_count BIGINT NOT NULL DEFAULT 1,
    first_received_at DATETIME(6) NOT NULL,
    last_received_at DATETIME(6) NOT NULL,
    PRIMARY KEY (job_id, event),
    FOREIGN KEY (job_id) REFERENCES cashback_order_jobs (id) ON DELETE CASCADE
);

CREATE TABLE cashback_order_replays (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    job_id BIGINT NOT NULL,
    actor VARCHAR(128) NOT NULL,
    reason VARCHAR(32) NOT NULL,
    requested_at DATETIME(6) NOT NULL,
    previous_attempts INT NOT NULL,
    previous_error VARCHAR(32) NULL,
    FOREIGN KEY (job_id) REFERENCES cashback_order_jobs (id) ON DELETE CASCADE
);
