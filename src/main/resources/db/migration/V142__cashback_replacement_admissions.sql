CREATE TABLE cashback_replacement_admissions (
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    generation BIGINT NOT NULL,
    reservation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    previous_reservation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    customer_id BIGINT NOT NULL,
    checkout_cart VARBINARY(512) NOT NULL,
    checkout_session VARBINARY(512) NOT NULL,
    currency CHAR(3) NOT NULL,
    discount_amount DECIMAL(19,4) NOT NULL,
    PRIMARY KEY (client_id, store_id, generation, reservation_id),
    CONSTRAINT fk_cashback_admission_previous FOREIGN KEY (client_id, store_id, generation, previous_reservation_id)
        REFERENCES cashback_redemptions (client_id, store_id, generation, reservation_id),
    CHECK (discount_amount > 0 AND reservation_id <> previous_reservation_id)
);
