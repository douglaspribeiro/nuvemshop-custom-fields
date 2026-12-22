CREATE TABLE conversion_installations (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    store_id BIGINT NOT NULL UNIQUE,
    time_zone VARCHAR(64) NOT NULL,
    revoked_at DATETIME(6),
    CONSTRAINT fk_conversion_installation_store FOREIGN KEY (store_id) REFERENCES stores(store_id) ON DELETE CASCADE
);

CREATE TABLE conversion_campaigns (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    installation_id VARCHAR(36) NOT NULL,
    draft_revision BIGINT NOT NULL,
    draft_title VARCHAR(80) NOT NULL,
    draft_message VARCHAR(240) NOT NULL,
    draft_background VARCHAR(7) NOT NULL,
    draft_foreground VARCHAR(7) NOT NULL,
    published_title VARCHAR(80),
    published_message VARCHAR(240),
    published_background VARCHAR(7),
    published_foreground VARCHAR(7),
    published_at DATETIME(6),
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    CONSTRAINT fk_conversion_campaign_installation FOREIGN KEY (installation_id)
        REFERENCES conversion_installations(id) ON DELETE CASCADE,
    INDEX idx_conversion_campaign_installation (installation_id, enabled, id)
);

CREATE TABLE conversion_draft_products (
    campaign_id BIGINT NOT NULL,
    product_id BIGINT NOT NULL,
    PRIMARY KEY (campaign_id, product_id),
    CONSTRAINT fk_conversion_draft_product FOREIGN KEY (campaign_id) REFERENCES conversion_campaigns(id) ON DELETE CASCADE
);

CREATE TABLE conversion_published_products (
    campaign_id BIGINT NOT NULL,
    product_id BIGINT NOT NULL,
    PRIMARY KEY (campaign_id, product_id),
    CONSTRAINT fk_conversion_published_product FOREIGN KEY (campaign_id) REFERENCES conversion_campaigns(id) ON DELETE CASCADE
);
