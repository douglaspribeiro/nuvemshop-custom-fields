ALTER TABLE conversion_campaigns
    ADD COLUMN draft_complement_id BIGINT NULL,
    ADD COLUMN published_complement_id BIGINT NULL;
