ALTER TABLE cashback_credits
    ADD COLUMN available_at DATETIME(6) NULL,
    ADD COLUMN expires_at DATETIME(6) NULL;

UPDATE cashback_credits c
JOIN cashback_rule_versions r ON r.client_id = c.client_id AND r.store_id = c.store_id
    AND r.generation = c.generation AND r.version = c.rule_version
SET c.available_at = TIMESTAMPADD(DAY, r.waiting_days, c.paid_at),
    c.expires_at = TIMESTAMPADD(DAY, r.validity_days, TIMESTAMPADD(DAY, r.waiting_days, c.paid_at));

ALTER TABLE cashback_credits
    MODIFY COLUMN available_at DATETIME(6) NOT NULL,
    MODIFY COLUMN expires_at DATETIME(6) NOT NULL,
    ADD CONSTRAINT chk_cashback_credit_lifecycle_dates CHECK (paid_at <= available_at AND available_at < expires_at),
    ADD COLUMN lifecycle_due_at DATETIME(6) GENERATED ALWAYS AS (
        CASE
            WHEN remaining_amount > 0 AND state = 'PENDING' THEN available_at
            WHEN remaining_amount > 0 AND state = 'AVAILABLE' THEN expires_at
        END
    ) STORED,
    ADD KEY idx_cashback_credit_lifecycle (client_id, lifecycle_due_at, store_id, order_id);

ALTER TABLE cashback_credit_movements
    DROP CHECK cashback_credit_movements_chk_1,
    DROP CHECK cashback_credit_movements_chk_2,
    ADD CONSTRAINT chk_cashback_credit_movement_amount CHECK (
           (kind = 'GRANT' AND amount > 0)
        OR (kind IN ('REVERSAL', 'EXPIRATION') AND amount < 0)
        OR (kind = 'ADJUSTMENT' AND amount <> 0)
        OR (kind = 'RELEASE' AND amount = 0)
    );
