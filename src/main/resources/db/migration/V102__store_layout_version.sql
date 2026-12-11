ALTER TABLE stores ADD COLUMN layout_version INT NOT NULL DEFAULT 1,
    ADD COLUMN layout_invite_declined BOOLEAN NULL,
    ADD CONSTRAINT chk_store_layout_version CHECK (layout_version IN (1, 2));

UPDATE stores s
JOIN merchant_interface_preferences p ON p.store_id = s.store_id
SET s.layout_version = CASE WHEN p.interface_choice = 'PREVIEW' THEN 2 ELSE 1 END,
    s.layout_invite_declined = (p.interface_choice = 'DECLINE');
