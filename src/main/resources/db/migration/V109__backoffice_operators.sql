CREATE TABLE backoffice_operators (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    username VARCHAR(100) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    role VARCHAR(16) NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    access_version BIGINT NOT NULL DEFAULT 1
);

CREATE TABLE backoffice_login_limits (
    bucket CHAR(64) NOT NULL PRIMARY KEY,
    failures INT NOT NULL DEFAULT 0,
    next_attempt_at BIGINT NOT NULL DEFAULT 0,
    expires_at BIGINT NOT NULL,
    INDEX backoffice_login_expiry (expires_at)
);

CREATE TABLE backoffice_operator_audit (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    operator_id BIGINT NULL,
    occurred_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    action VARCHAR(180) NOT NULL,
    target VARCHAR(180) NULL,
    outcome VARCHAR(24) NOT NULL,
    INDEX backoffice_operator_audit_target (target, id)
);
