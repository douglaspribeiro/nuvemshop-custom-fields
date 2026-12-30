CREATE TABLE conversion_information_components (
    installation_id VARCHAR(36) NOT NULL,
    product_id BIGINT NOT NULL,
    kind VARCHAR(20) NOT NULL,
    revision BIGINT NOT NULL,
    draft_title VARCHAR(80) NOT NULL,
    draft_body VARCHAR(2000) NOT NULL,
    draft_url VARCHAR(512),
    draft_benefit VARCHAR(240),
    published_title VARCHAR(80),
    published_body VARCHAR(2000),
    published_url VARCHAR(512),
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY (installation_id, product_id, kind),
    CONSTRAINT fk_conversion_information_installation FOREIGN KEY (installation_id)
        REFERENCES conversion_installations(id) ON DELETE CASCADE
);
