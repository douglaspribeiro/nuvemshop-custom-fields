ALTER TABLE conversion_campaigns
    ADD COLUMN draft_banner_starts_at DATETIME(6) NULL,
    ADD COLUMN draft_banner_ends_at DATETIME(6) NULL,
    ADD COLUMN draft_banner_link_url VARCHAR(512) NULL,
    ADD COLUMN draft_banner_link_label VARCHAR(60) NULL,
    ADD COLUMN draft_banner_countdown BOOLEAN NULL,
    ADD COLUMN draft_banner_shipping_condition VARCHAR(160) NULL,
    ADD COLUMN published_banner_starts_at DATETIME(6) NULL,
    ADD COLUMN published_banner_ends_at DATETIME(6) NULL,
    ADD COLUMN published_banner_link_url VARCHAR(512) NULL,
    ADD COLUMN published_banner_link_label VARCHAR(60) NULL,
    ADD COLUMN published_banner_countdown BOOLEAN NULL,
    ADD COLUMN published_banner_shipping_condition VARCHAR(160) NULL;
