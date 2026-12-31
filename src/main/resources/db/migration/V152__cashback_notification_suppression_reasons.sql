-- Etapa 2c: escrita da supressão de e-mails de cashback (bounce/complaint/unsubscribe).
-- A tabela de supressão (V146) só tinha destinatário + data; o motivo permite
-- auditar a origem sem expor o endereço em logs. Linhas legadas ficam NULL.
ALTER TABLE cashback_notification_suppressions
    ADD COLUMN reason VARCHAR(16) NULL AFTER recipient;

-- Tokens de descadastro (List-Unsubscribe one-click): só o SHA-256 do token é
-- guardado; o endereço nunca viaja na URL. Retenção: tokens antigos podem ser
-- expurgados operacionalmente sem reabilitar quem já se descadastrou, pois a
-- supressão é a fonte da verdade.
CREATE TABLE cashback_notification_unsubscribe_tokens (
    token_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    recipient VARCHAR(254) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (token_hash),
    KEY idx_cashback_unsubscribe_recipient (recipient)
);
