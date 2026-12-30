CREATE TABLE cashback_rule_versions (
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    generation BIGINT NOT NULL,
    version BIGINT NOT NULL,
    effective_from DATETIME(6) NOT NULL,
    policy VARCHAR(40) NOT NULL,
    currency CHAR(3) NOT NULL,
    earn_percent DECIMAL(7,4) NOT NULL,
    minimum_products DECIMAL(19,4) NOT NULL,
    waiting_days INT NOT NULL,
    validity_days INT NOT NULL,
    redemption_cap_percent DECIMAL(7,4) NOT NULL,
    PRIMARY KEY (client_id, store_id, generation, version),
    UNIQUE KEY uq_cashback_rule_effective (client_id, store_id, generation, effective_from),
    CONSTRAINT fk_cashback_rule_installation FOREIGN KEY (client_id, store_id)
        REFERENCES cashback_installations (client_id, store_id),
    CHECK (version > 0 AND generation > 0),
    CHECK (earn_percent BETWEEN 0 AND 100),
    CHECK (minimum_products >= 0 AND waiting_days >= 0 AND validity_days > 0),
    CHECK (redemption_cap_percent BETWEEN 0 AND 100)
);
