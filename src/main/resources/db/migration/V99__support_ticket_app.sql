ALTER TABLE support_tickets
    ADD COLUMN app VARCHAR(20) NOT NULL DEFAULT 'CUSTOM_FIELDS',
    ADD INDEX idx_support_store_app_last_message (store_id, app, last_message_at);
