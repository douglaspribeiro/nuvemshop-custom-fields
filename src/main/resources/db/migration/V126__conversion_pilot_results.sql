CREATE TABLE conversion_campaign_events (
    campaign_id BIGINT NOT NULL,
    event_type VARCHAR(24) NOT NULL,
    event_id CHAR(36) NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    PRIMARY KEY (campaign_id, event_type, event_id),
    INDEX idx_conversion_events_period (campaign_id, recorded_at, event_type),
    CONSTRAINT fk_conversion_events_campaign FOREIGN KEY (campaign_id)
        REFERENCES conversion_campaigns(id) ON DELETE CASCADE
);

ALTER TABLE conversion_installations
    ADD COLUMN pilot_subscription_status VARCHAR(16) NULL,
    ADD COLUMN pilot_period_end DATETIME(6) NULL;
