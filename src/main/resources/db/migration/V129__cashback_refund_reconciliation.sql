ALTER TABLE cashback_credits
    ADD COLUMN captured_amount DECIMAL(19,4) NULL,
    ADD UNIQUE KEY uq_cashback_credit_generation (client_id, store_id, generation, order_id),
    ADD CONSTRAINT chk_cashback_credit_capture CHECK (captured_amount IS NULL OR captured_amount >= eligible_base);

CREATE TABLE cashback_redemptions (
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    generation BIGINT NOT NULL,
    reservation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    order_id BIGINT NULL,
    customer_id BIGINT NOT NULL,
    currency CHAR(3) NOT NULL,
    state VARCHAR(16) NOT NULL,
    captured_amount DECIMAL(19,4) NULL,
    merchandise_only BOOLEAN NOT NULL DEFAULT FALSE,
    invalidated_at DATETIME(6) NULL,
    invalidated_by_order_id BIGINT NULL,
    PRIMARY KEY (client_id, store_id, generation, reservation_id),
    UNIQUE KEY uq_cashback_redemption_order (client_id, store_id, generation, order_id),
    CONSTRAINT fk_cashback_redemption_installation FOREIGN KEY (client_id, store_id)
        REFERENCES cashback_installations (client_id, store_id),
    CHECK (captured_amount IS NULL OR captured_amount > 0)
);

CREATE TABLE cashback_redemption_allocations (
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    generation BIGINT NOT NULL,
    reservation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    credit_order_id BIGINT NOT NULL,
    amount DECIMAL(19,4) NOT NULL,
    refund_accounted DECIMAL(19,4) NOT NULL DEFAULT 0,
    PRIMARY KEY (client_id, store_id, generation, reservation_id, credit_order_id),
    KEY idx_cashback_redemption_allocation_credit (client_id, store_id, generation, credit_order_id),
    CONSTRAINT fk_cashback_allocation_redemption FOREIGN KEY (client_id, store_id, generation, reservation_id)
        REFERENCES cashback_redemptions (client_id, store_id, generation, reservation_id),
    CONSTRAINT fk_cashback_allocation_credit FOREIGN KEY (client_id, store_id, generation, credit_order_id)
        REFERENCES cashback_credits (client_id, store_id, generation, order_id),
    CHECK (amount > 0 AND refund_accounted BETWEEN 0 AND amount)
);

CREATE TABLE cashback_refund_adjustments (
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    generation BIGINT NOT NULL,
    refund_order_id BIGINT NOT NULL,
    credit_order_id BIGINT NOT NULL,
    kind VARCHAR(16) NOT NULL,
    refunded_cash DECIMAL(19,4) NOT NULL,
    requested_amount DECIMAL(19,4) NOT NULL,
    balance_delta DECIMAL(19,4) NOT NULL,
    already_consumed DECIMAL(19,4) NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    PRIMARY KEY (client_id, store_id, generation, refund_order_id, kind, credit_order_id, refunded_cash),
    CONSTRAINT fk_cashback_refund_credit FOREIGN KEY (client_id, store_id, generation, credit_order_id)
        REFERENCES cashback_credits (client_id, store_id, generation, order_id),
    CHECK (kind IN ('REVERSAL', 'RESTORATION')),
    CHECK (refunded_cash > 0 AND requested_amount >= 0 AND already_consumed >= 0),
    CHECK ((kind = 'REVERSAL' AND balance_delta <= 0 AND already_consumed - balance_delta <= requested_amount)
        OR (kind = 'RESTORATION' AND balance_delta BETWEEN 0 AND requested_amount AND already_consumed = 0))
);

ALTER TABLE cashback_credit_movements
    DROP CHECK chk_cashback_credit_movement_amount,
    ADD CONSTRAINT chk_cashback_credit_movement_refund_amount CHECK (
           (kind IN ('GRANT', 'RESTORATION') AND amount > 0)
        OR (kind IN ('REVERSAL', 'EXPIRATION') AND amount < 0)
        OR (kind = 'ADJUSTMENT' AND amount <> 0)
        OR (kind = 'RELEASE' AND amount = 0)
    );
