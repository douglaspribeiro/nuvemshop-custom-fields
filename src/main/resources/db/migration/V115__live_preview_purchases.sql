CREATE TABLE live_preview_purchases (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    store_id BIGINT NOT NULL,
    product_id BIGINT NOT NULL,
    variant_id BIGINT NOT NULL,
    order_id BIGINT NULL,
    item_id BIGINT NULL,
    snapshot JSON NOT NULL,
    created_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_live_preview_order_item (store_id,order_id,item_id),
    KEY ix_live_preview_store_created (store_id,created_at),
    KEY ix_live_preview_expiry (expires_at),
    CONSTRAINT fk_live_preview_purchase_store FOREIGN KEY (store_id) REFERENCES stores(store_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
