CREATE TABLE live_preview_artwork (
    purchase_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    face_index TINYINT UNSIGNED NOT NULL,
    width SMALLINT UNSIGNED NOT NULL,
    height SMALLINT UNSIGNED NOT NULL,
    presentation MEDIUMBLOB NOT NULL,
    overlay MEDIUMBLOB NULL,
    PRIMARY KEY (purchase_id, face_index),
    CONSTRAINT fk_live_preview_artwork_purchase FOREIGN KEY (purchase_id)
        REFERENCES live_preview_purchases(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
