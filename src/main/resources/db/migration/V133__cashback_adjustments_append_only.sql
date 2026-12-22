CREATE TRIGGER cashback_manual_adjustments_no_update
BEFORE UPDATE ON cashback_manual_adjustments FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Cashback adjustment audit records are append-only';

CREATE TRIGGER cashback_manual_adjustments_no_delete
BEFORE DELETE ON cashback_manual_adjustments FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Cashback adjustment audit records are append-only';
