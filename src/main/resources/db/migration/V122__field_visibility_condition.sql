ALTER TABLE personalization_fields
    ADD COLUMN condition_source_id BIGINT NULL,
    ADD COLUMN condition_option TEXT NULL;
