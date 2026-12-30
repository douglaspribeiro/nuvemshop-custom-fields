CREATE TABLE cashback_refund_policies (
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    effective_at DATETIME(6) NOT NULL,
    generation BIGINT NOT NULL,
    policy VARCHAR(16) NOT NULL,
    PRIMARY KEY (client_id, store_id, effective_at),
    CHECK (policy IN ('ABSORB', 'DEBT'))
);

CREATE TABLE cashback_debt_movements (
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    customer_id BIGINT NOT NULL,
    currency CHAR(3) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    order_id BIGINT NOT NULL,
    generation BIGINT NOT NULL,
    source_ref DECIMAL(19,4) NOT NULL,
    amount DECIMAL(19,4) NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    PRIMARY KEY (client_id, store_id, customer_id, currency, kind, order_id, source_ref),
    CHECK (customer_id > 0),
    CHECK ((kind = 'REVERSAL' AND amount > 0) OR (kind = 'OFFSET' AND amount < 0))
);
