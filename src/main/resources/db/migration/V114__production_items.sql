CREATE TABLE production_items (
    store_id BIGINT NOT NULL,
    order_id BIGINT NOT NULL,
    item_id BIGINT NOT NULL,
    order_created_at TIMESTAMP(6) NOT NULL,
    source_updated_at TIMESTAMP(6) NOT NULL,
    source_signature CHAR(64) NOT NULL,
    snapshot JSON NOT NULL,
    current_snapshot JSON NULL,
    review VARCHAR(20) NOT NULL,
    state VARCHAR(20) NOT NULL,
    priority VARCHAR(12) NOT NULL,
    due_date DATE NULL,
    notes VARCHAR(2000) NOT NULL,
    revision BIGINT NOT NULL,
    PRIMARY KEY (store_id, order_id, item_id),
    KEY idx_production_item_period (store_id, order_created_at),
    CONSTRAINT fk_production_item_store FOREIGN KEY (store_id) REFERENCES stores(store_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE production_item_history (
    store_id BIGINT NOT NULL,
    order_id BIGINT NOT NULL,
    item_id BIGINT NOT NULL,
    revision BIGINT NOT NULL,
    changed_at TIMESTAMP(6) NOT NULL,
    actor VARCHAR(100) NOT NULL,
    operation VARCHAR(20) NOT NULL,
    details JSON NOT NULL,
    PRIMARY KEY (store_id, order_id, item_id, revision),
    CONSTRAINT fk_production_history_item FOREIGN KEY (store_id, order_id, item_id)
        REFERENCES production_items(store_id, order_id, item_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE production_members (
    id CHAR(36) NOT NULL,
    store_id BIGINT NOT NULL,
    installation CHAR(64) NOT NULL,
    name VARCHAR(80) NOT NULL,
    role VARCHAR(12) NOT NULL,
    issuer VARCHAR(100) NOT NULL,
    support_ticket_id BIGINT NULL,
    verification VARCHAR(160) NULL,
    created_at TIMESTAMP(6) NOT NULL,
    invite_hash CHAR(64) NULL,
    invite_expires_at TIMESTAMP(6) NOT NULL,
    credential_hash CHAR(64) NULL,
    revoked_at TIMESTAMP(6) NULL,
    revoked_by VARCHAR(100) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_production_invite (invite_hash),
    UNIQUE KEY uq_production_credential (credential_hash),
    KEY idx_production_store_member (store_id, installation),
    CONSTRAINT fk_production_member_store FOREIGN KEY (store_id) REFERENCES stores(store_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

ALTER TABLE personalization_images
    ADD COLUMN production_retain_until TIMESTAMP(6) NULL;


-- Contract consumed by production once the approved mockup is bound to an order line by NC-28.
CREATE TABLE production_order_compositions (
    store_id BIGINT NOT NULL,
    order_id BIGINT NOT NULL,
    item_id BIGINT NOT NULL,
    artifact_id VARCHAR(36) NOT NULL,
    PRIMARY KEY (store_id, order_id, item_id),
    CONSTRAINT fk_production_composition_store FOREIGN KEY (store_id) REFERENCES stores(store_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
