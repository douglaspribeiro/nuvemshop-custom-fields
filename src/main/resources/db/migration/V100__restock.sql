CREATE TABLE restock_installations (
    store_id BIGINT PRIMARY KEY,
    access_token TEXT NOT NULL,
    scope TEXT,
    CONSTRAINT fk_restock_store FOREIGN KEY (store_id) REFERENCES stores(store_id) ON DELETE CASCADE
);

CREATE TABLE restock_requests (
    id CHAR(36) PRIMARY KEY,
    store_id BIGINT NOT NULL,
    product_id BIGINT NOT NULL,
    variant_id BIGINT NOT NULL,
    label VARCHAR(255) NOT NULL,
    product_url TEXT NOT NULL,
    email VARCHAR(254) NOT NULL,
    active TINYINT DEFAULT 1,
    email_state VARCHAR(16) NOT NULL DEFAULT 'WAITING',
    push_state VARCHAR(16) NOT NULL DEFAULT 'OFF',
    push_endpoint TEXT,
    email_attempts INT NOT NULL DEFAULT 0,
    push_attempts INT NOT NULL DEFAULT 0,
    bind_token CHAR(36),
    cancel_token CHAR(36) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    next_check TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (store_id, variant_id, email, active),
    UNIQUE (bind_token),
    UNIQUE (cancel_token),
    INDEX idx_restock_due (active, next_check),
    CONSTRAINT fk_restock_request_store FOREIGN KEY (store_id) REFERENCES stores(store_id) ON DELETE CASCADE
);

CREATE TABLE restock_data_requests (
    store_id BIGINT NOT NULL,
    request_id BIGINT NOT NULL,
    email VARCHAR(254) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (store_id, request_id),
    CONSTRAINT fk_restock_data_store FOREIGN KEY (store_id) REFERENCES stores(store_id) ON DELETE CASCADE
);
