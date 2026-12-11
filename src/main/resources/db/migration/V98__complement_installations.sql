CREATE TABLE complement_installations (
    store_id BIGINT PRIMARY KEY,
    access_token TEXT NOT NULL,
    scope TEXT,
    CONSTRAINT fk_complement_installation_store FOREIGN KEY (store_id) REFERENCES stores(store_id) ON DELETE CASCADE
);
