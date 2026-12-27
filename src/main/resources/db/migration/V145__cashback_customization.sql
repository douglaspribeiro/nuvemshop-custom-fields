CREATE TABLE cashback_widget_appearance (
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    generation BIGINT NOT NULL,
    color CHAR(7) CHARACTER SET ascii NOT NULL,
    PRIMARY KEY (client_id, store_id, generation),
    CONSTRAINT fk_cashback_appearance_installation FOREIGN KEY (client_id, store_id)
        REFERENCES cashback_installations (client_id, store_id)
);

CREATE TABLE cashback_notification_preferences (
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    generation BIGINT NOT NULL,
    event_type VARCHAR(16) NOT NULL,
    language CHAR(2) NOT NULL,
    selected BOOLEAN NOT NULL,
    subject VARCHAR(160) NOT NULL,
    body VARCHAR(2000) NOT NULL,
    PRIMARY KEY (client_id, store_id, generation, event_type, language),
    CONSTRAINT fk_cashback_notifications_installation FOREIGN KEY (client_id, store_id)
        REFERENCES cashback_installations (client_id, store_id)
);
