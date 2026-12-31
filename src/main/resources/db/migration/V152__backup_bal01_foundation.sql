-- BAL-01 foundation (RC-3.4.0-bal01, based on RC-3.0.2 where V150 was the last migration).
-- NUMBERING: V151 is already taken by RC-3.2.0 (cashback checkout redemption) in another
-- worktree, so this uses V152. Before merging, re-check every in-flight RC: if another
-- branch claimed V152 (or V151 never lands), renumber this file in the integration
-- commit -- never edit it after it has run anywhere. All tables are additive; rollback
-- is by flag (backup.capture.enabled / backup.restore.enabled, both default off).
-- store_id is the Nuvemshop store id (stores.store_id), kept without FK so erasure can
-- delete backup rows in its own order; source/target columns already allow the future
-- cross-store import (v1.1) without another schema change.

CREATE TABLE backup_store_settings (
    store_id BIGINT NOT NULL,
    capture_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    interval_hours INT NOT NULL DEFAULT 24,
    retention_days INT NOT NULL DEFAULT 30,
    next_capture_at DATETIME(6) NULL,
    last_complete_at DATETIME(6) NULL,
    lease_owner VARCHAR(64) NULL,
    lease_expires_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (store_id),
    KEY idx_backup_settings_due (capture_enabled, next_capture_at, lease_expires_at)
);

CREATE TABLE backup_best_effort_acceptances (
    id BIGINT NOT NULL AUTO_INCREMENT,
    store_id BIGINT NOT NULL,
    accepted_by VARCHAR(128) NOT NULL,
    terms_version VARCHAR(64) NOT NULL,
    source VARCHAR(32) NOT NULL,
    accepted_at DATETIME(6) NOT NULL,
    revoked_at DATETIME(6) NULL,
    PRIMARY KEY (id),
    KEY idx_backup_acceptance_store (store_id, revoked_at, accepted_at)
);

CREATE TABLE backup_snapshots (
    id VARCHAR(36) NOT NULL,
    store_id BIGINT NOT NULL,
    source_store_id BIGINT NOT NULL,
    target_store_id BIGINT NULL,
    mode VARCHAR(24) NOT NULL DEFAULT 'SAME_STORE',
    trigger_kind VARCHAR(24) NOT NULL,
    slot_key VARCHAR(128) NOT NULL,
    status VARCHAR(24) NOT NULL,
    coverage_json TEXT NULL,
    cursors_json TEXT NULL,
    item_count BIGINT NOT NULL DEFAULT 0,
    media_count BIGINT NOT NULL DEFAULT 0,
    manifest_key VARCHAR(512) NULL,
    manifest_sha256 CHAR(64) NULL,
    schema_version INT NOT NULL DEFAULT 1,
    currency CHAR(3) NULL,
    locale VARCHAR(16) NULL,
    started_at DATETIME(6) NOT NULL,
    finished_at DATETIME(6) NULL,
    expires_at DATETIME(6) NULL,
    next_attempt_at DATETIME(6) NULL,
    failure_code VARCHAR(64) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_backup_snapshot_slot (store_id, slot_key),
    KEY idx_backup_snapshots_store (store_id, started_at),
    KEY idx_backup_snapshots_status (status, next_attempt_at)
);

CREATE TABLE backup_snapshot_items (
    snapshot_id VARCHAR(36) NOT NULL,
    store_id BIGINT NOT NULL,
    entity VARCHAR(32) NOT NULL,
    external_id VARCHAR(128) NOT NULL,
    revision VARCHAR(256) NULL,
    url VARCHAR(1024) NULL,
    fields_json TEXT NOT NULL,
    links_json TEXT NOT NULL,
    media_sha256 CHAR(64) NULL,
    media_filename VARCHAR(255) NULL,
    PRIMARY KEY (snapshot_id, entity, external_id),
    KEY idx_backup_items_store (store_id, entity, external_id),
    CONSTRAINT fk_backup_items_snapshot FOREIGN KEY (snapshot_id)
        REFERENCES backup_snapshots (id) ON DELETE CASCADE
);

CREATE TABLE backup_media_objects (
    store_id BIGINT NOT NULL,
    sha256 CHAR(64) NOT NULL,
    object_key VARCHAR(512) NOT NULL,
    size_bytes BIGINT NOT NULL,
    content_type VARCHAR(128) NULL,
    first_seen_at DATETIME(6) NOT NULL,
    last_seen_at DATETIME(6) NOT NULL,
    PRIMARY KEY (store_id, sha256)
);

CREATE TABLE backup_restores (
    id VARCHAR(36) NOT NULL,
    store_id BIGINT NOT NULL,
    source_store_id BIGINT NOT NULL,
    target_store_id BIGINT NOT NULL,
    snapshot_id VARCHAR(36) NOT NULL,
    status VARCHAR(32) NOT NULL,
    acceptance_id BIGINT NULL,
    preview_hash CHAR(64) NULL,
    undo_snapshot_id VARCHAR(36) NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_backup_restores_store (store_id, created_at)
);

CREATE TABLE backup_restore_items (
    restore_id VARCHAR(36) NOT NULL,
    operation_id VARCHAR(160) NOT NULL,
    entity VARCHAR(32) NOT NULL,
    external_id VARCHAR(128) NOT NULL,
    action VARCHAR(16) NULL,
    status VARCHAR(32) NOT NULL,
    applied_external_id VARCHAR(128) NULL,
    detail_code VARCHAR(64) NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (restore_id, operation_id),
    UNIQUE KEY uq_backup_restore_operation (operation_id),
    CONSTRAINT fk_backup_restore_items_restore FOREIGN KEY (restore_id)
        REFERENCES backup_restores (id) ON DELETE CASCADE
);

CREATE TABLE backup_id_mappings (
    restore_id VARCHAR(36) NOT NULL,
    entity VARCHAR(32) NOT NULL,
    source_external_id VARCHAR(128) NOT NULL,
    target_external_id VARCHAR(128) NOT NULL,
    PRIMARY KEY (restore_id, entity, source_external_id)
);

CREATE TABLE backup_audit_events (
    id BIGINT NOT NULL AUTO_INCREMENT,
    store_id BIGINT NOT NULL,
    event VARCHAR(48) NOT NULL,
    snapshot_id VARCHAR(36) NULL,
    detail_code VARCHAR(64) NULL,
    item_count BIGINT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_backup_audit_store (store_id, created_at)
);
