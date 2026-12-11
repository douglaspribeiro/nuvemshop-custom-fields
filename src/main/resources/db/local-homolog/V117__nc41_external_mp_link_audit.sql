CREATE TABLE nc41_external_mp_links (
    store_id BIGINT NOT NULL PRIMARY KEY,
    contract_id VARCHAR(80) NOT NULL UNIQUE,
    evidence VARCHAR(64) NOT NULL,
    linked_by VARCHAR(190) NOT NULL,
    linked_at TIMESTAMP(6) NOT NULL,
    unlinked_by VARCHAR(190) NULL,
    unlinked_at TIMESTAMP(6) NULL,
    CONSTRAINT fk_nc41_external_mp_store FOREIGN KEY (store_id) REFERENCES stores(store_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
