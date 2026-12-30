ALTER TABLE cashback_credits
    ADD COLUMN customer_email VARCHAR(254) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL,
    ADD COLUMN manual_delta DECIMAL(19,4) NOT NULL DEFAULT 0,
    ADD KEY idx_cashback_credit_email (client_id, store_id, generation, customer_email, customer_id);

CREATE TABLE cashback_manual_adjustments (
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    generation BIGINT NOT NULL,
    request_ref CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    credit_order_id BIGINT NOT NULL,
    merchant_actor VARCHAR(64) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    currency CHAR(3) NOT NULL,
    amount DECIMAL(19,4) NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    PRIMARY KEY (client_id, store_id, generation, request_ref),
    CONSTRAINT fk_cashback_manual_credit FOREIGN KEY (client_id, store_id, generation, credit_order_id)
        REFERENCES cashback_credits (client_id, store_id, generation, order_id),
    CHECK (amount <> 0)
);
