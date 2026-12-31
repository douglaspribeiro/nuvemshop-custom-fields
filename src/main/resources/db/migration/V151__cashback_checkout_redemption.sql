-- Etapa 2b: resgate de cashback no checkout (cupom absoluto de uso único, best-effort).
-- Aditiva: com cashback.checkout.enabled=false nenhuma instalação atual muda de comportamento.
ALTER TABLE cashback_redemptions
    ADD COLUMN created_at DATETIME(6) NULL,
    ADD COLUMN coupon_provider_id VARCHAR(64) NULL,
    ADD COLUMN buyer_email_hash BINARY(32) NULL,
    ADD COLUMN review_reason VARCHAR(64) NULL,
    ADD COLUMN review_since DATETIME(6) NULL,
    ADD COLUMN release_after DATETIME(6) NULL,
    ADD COLUMN linked_order_state VARCHAR(16) NULL,
    ADD KEY idx_cashback_redemption_expiry (client_id, coupon_closed_at, coupon_expires_at),
    ADD KEY idx_cashback_redemption_coupon_provider (client_id, store_id, coupon_provider_id),
    ADD KEY idx_cashback_redemption_review (client_id, review_since);

-- Cotação de uso único: o quoteId é consumido atomicamente na aplicação.
CREATE TABLE cashback_checkout_quotes (
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    generation BIGINT NOT NULL,
    quote_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    customer_id BIGINT NOT NULL,
    buyer_email_hash BINARY(32) NOT NULL,
    checkout_cart VARBINARY(512) NOT NULL,
    checkout_session VARBINARY(512) NOT NULL,
    currency CHAR(3) NOT NULL,
    eligible_base DECIMAL(19,4) NOT NULL,
    available_amount DECIMAL(19,4) NOT NULL,
    applicable_amount DECIMAL(19,4) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    consumed_at DATETIME(6) NULL,
    consumed_by_request VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (client_id, store_id, generation, quote_id),
    KEY idx_cashback_quote_expiry (expires_at),
    CONSTRAINT fk_cashback_quote_installation FOREIGN KEY (client_id, store_id)
        REFERENCES cashback_installations (client_id, store_id),
    CHECK (applicable_amount > 0 AND available_amount >= applicable_amount AND eligible_base >= applicable_amount)
);

-- Auditoria do resgate sem código do cupom e sem e-mail do comprador.
CREATE TABLE cashback_checkout_events (
    id BIGINT NOT NULL AUTO_INCREMENT,
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    generation BIGINT NOT NULL,
    reservation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    quote_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    event VARCHAR(48) NOT NULL,
    amount DECIMAL(19,4) NULL,
    currency CHAR(3) NULL,
    order_id BIGINT NULL,
    recorded_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_cashback_checkout_event_store (client_id, store_id, recorded_at),
    KEY idx_cashback_checkout_event_reservation (client_id, store_id, generation, reservation_id)
);
