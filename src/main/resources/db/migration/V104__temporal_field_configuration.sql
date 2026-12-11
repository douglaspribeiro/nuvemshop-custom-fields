ALTER TABLE personalization_fields ADD COLUMN temporal_min VARCHAR(20);
ALTER TABLE personalization_fields ADD COLUMN temporal_max VARCHAR(20);
ALTER TABLE personalization_fields ADD COLUMN temporal_days VARCHAR(20);
ALTER TABLE personalization_fields ADD COLUMN temporal_zone VARCHAR(80);
