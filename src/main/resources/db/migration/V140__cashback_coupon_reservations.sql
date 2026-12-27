ALTER TABLE cashback_redemptions
    ADD COLUMN checkout_cart VARBINARY(512) NULL,
    ADD COLUMN checkout_session VARBINARY(512) NULL,
    ADD COLUMN discount_amount DECIMAL(19,4) NULL,
    ADD COLUMN minimum_products DECIMAL(19,4) NULL,
    ADD COLUMN coupon_expires_at DATETIME(6) NULL,
    ADD COLUMN coupon_reference VARBINARY(512) NULL,
    ADD COLUMN coupon_closed_at DATETIME(6) NULL,
    ADD KEY idx_cashback_redemption_cart (client_id, store_id, generation, checkout_cart),
    ADD CONSTRAINT chk_cashback_checkout_reservation CHECK (
        (checkout_cart IS NULL AND checkout_session IS NULL AND discount_amount IS NULL
            AND minimum_products IS NULL AND coupon_expires_at IS NULL
            AND coupon_reference IS NULL AND coupon_closed_at IS NULL)
        OR (checkout_cart IS NOT NULL AND checkout_session IS NOT NULL AND discount_amount IS NOT NULL
            AND minimum_products IS NOT NULL AND coupon_expires_at IS NOT NULL
            AND discount_amount > 0 AND minimum_products >= discount_amount)
    );

ALTER TABLE cashback_credits
    ADD KEY idx_cashback_reservation_balance
        (client_id, store_id, generation, customer_id, currency, state, expires_at, order_id);
