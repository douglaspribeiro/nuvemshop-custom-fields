CREATE TABLE cashback_oauth_attempts (
    attempt_key BINARY(32) NOT NULL PRIMARY KEY,
    expires_at TIMESTAMP(6) NOT NULL,
    KEY idx_cashback_oauth_expiry (expires_at)
);

CREATE TABLE cashback_oauth_lock (
    id INT NOT NULL PRIMARY KEY
);

INSERT INTO cashback_oauth_lock (id) VALUES (1);

CREATE TABLE cashback_installations (
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    token_ciphertext TEXT NOT NULL,
    scopes VARCHAR(1024) NOT NULL,
    installed_at TIMESTAMP(6) NOT NULL,
    generation BIGINT NOT NULL DEFAULT 1,
    PRIMARY KEY (client_id, store_id)
);
