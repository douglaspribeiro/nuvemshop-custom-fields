ALTER TABLE personalization_rules
    ADD COLUMN preview_image_id BIGINT NULL,
    ADD COLUMN preview_image_url VARCHAR(2048) NULL,
    ADD COLUMN preview_field_id BIGINT NULL,
    ADD COLUMN preview_area_left INT NULL,
    ADD COLUMN preview_area_top INT NULL,
    ADD COLUMN preview_area_width INT NULL,
    ADD COLUMN preview_area_height INT NULL;
