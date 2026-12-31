-- Vitrine de Conversão em loja real: credencial OAuth própria (app separado) e
-- índice para o expurgo de retenção da telemetria. Aditivo; rollback é por flag.
ALTER TABLE conversion_installations
    ADD COLUMN access_token TEXT NULL,
    ADD COLUMN scope TEXT NULL;

CREATE INDEX idx_conversion_events_recorded
    ON conversion_campaign_events (recorded_at);
