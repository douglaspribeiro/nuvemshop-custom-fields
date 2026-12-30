CREATE TABLE cashback_credits (
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    order_id BIGINT NOT NULL,
    generation BIGINT NOT NULL,
    customer_id BIGINT NOT NULL,
    rule_version BIGINT NOT NULL,
    currency CHAR(3) NOT NULL,
    eligible_base DECIMAL(19,4) NOT NULL,
    granted_amount DECIMAL(19,4) NOT NULL,
    remaining_amount DECIMAL(19,4) NOT NULL,
    state VARCHAR(16) NOT NULL,
    paid_at DATETIME(6) NOT NULL,
    order_version DATETIME(6) NOT NULL,
    granted_at DATETIME(6) NOT NULL,
    PRIMARY KEY (client_id, store_id, order_id),
    KEY idx_cashback_credit_rule (client_id, store_id, generation, rule_version),
    CONSTRAINT fk_cashback_credit_rule FOREIGN KEY (client_id, store_id, generation, rule_version)
        REFERENCES cashback_rule_versions (client_id, store_id, generation, version),
    CHECK (eligible_base >= granted_amount AND granted_amount > 0),
    CHECK (remaining_amount BETWEEN 0 AND granted_amount)
);

CREATE TABLE cashback_credit_movements (
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    order_id BIGINT NOT NULL,
    kind VARCHAR(16) NOT NULL,
    source_ref VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    currency CHAR(3) NOT NULL,
    amount DECIMAL(19,4) NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    PRIMARY KEY (client_id, store_id, kind, source_ref),
    KEY idx_cashback_movement_order (client_id, store_id, order_id, recorded_at),
    CONSTRAINT fk_cashback_movement_credit FOREIGN KEY (client_id, store_id, order_id)
        REFERENCES cashback_credits (client_id, store_id, order_id),
    CHECK (kind IN ('GRANT', 'REVERSAL', 'ADJUSTMENT')),
    CHECK ((kind = 'GRANT' AND amount > 0) OR (kind = 'REVERSAL' AND amount < 0)
        OR (kind = 'ADJUSTMENT' AND amount <> 0))
);
