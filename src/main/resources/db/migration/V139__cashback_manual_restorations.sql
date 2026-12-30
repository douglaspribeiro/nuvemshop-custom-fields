CREATE TABLE cashback_manual_restorations (
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    generation BIGINT NOT NULL,
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    refund_order_id BIGINT NOT NULL,
    operator_name VARCHAR(64) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    currency CHAR(3) NOT NULL,
    amount DECIMAL(19,4) NOT NULL,
    verified_cash DECIMAL(19,4) NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    PRIMARY KEY (client_id, store_id, generation, request_id),
    CHECK (amount > 0 AND verified_cash > 0)
);

CREATE TABLE cashback_manual_restoration_items (
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    generation BIGINT NOT NULL,
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    refund_order_id BIGINT NOT NULL,
    credit_order_id BIGINT NOT NULL,
    amount DECIMAL(19,4) NOT NULL,
    PRIMARY KEY (client_id, store_id, generation, request_id, credit_order_id),
    KEY idx_cashback_manual_item_refund (client_id, store_id, generation, refund_order_id, credit_order_id),
    CONSTRAINT fk_cashback_manual_item_request FOREIGN KEY (client_id, store_id, generation, request_id)
        REFERENCES cashback_manual_restorations (client_id, store_id, generation, request_id),
    CONSTRAINT fk_cashback_manual_item_credit FOREIGN KEY (client_id, store_id, generation, credit_order_id)
        REFERENCES cashback_credits (client_id, store_id, generation, order_id),
    CHECK (amount > 0)
);

CREATE TRIGGER cashback_manual_restorations_no_update
BEFORE UPDATE ON cashback_manual_restorations FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Cashback restoration audit records are append-only';

CREATE TRIGGER cashback_manual_restorations_no_delete
BEFORE DELETE ON cashback_manual_restorations FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Cashback restoration audit records are append-only';

CREATE TRIGGER cashback_manual_restoration_items_no_update
BEFORE UPDATE ON cashback_manual_restoration_items FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Cashback restoration audit records are append-only';

CREATE TRIGGER cashback_manual_restoration_items_no_delete
BEFORE DELETE ON cashback_manual_restoration_items FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Cashback restoration audit records are append-only';
