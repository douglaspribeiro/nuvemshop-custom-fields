-- Entitlement persistido do Cashback (etapa 3a), sem billing.
-- Numeracao escolhida em 2026-12-31: V151 ja esta ocupada pela RC-3.2.0
-- (resgate no checkout) e tambem pela RC-3.2.1-cashback-emails (conflito
-- entre elas a resolver na integracao), e V152 pelo BAL-01
-- (RC-3.4.0-bal01). Esta migracao usa V153. Nao aplicar V153 num banco
-- antes de V151/V152 definitivas existirem nele: o Flyway, sem
-- out-of-order, recusa versao tardia menor. Na integracao, se a ordem de
-- merge mudar, renumerar esta migracao (e o actor flyway:V153 abaixo) para
-- a proxima versao livre, antes de aplicar em qualquer banco.
--
-- A chave e (client_id, store_id): o entitlement e da loja, nao da geracao.
-- Reinstalar (generation + 1) nao derruba nem reinicia o entitlement;
-- granted_generation guarda apenas a geracao em que ele foi concedido.
-- Nao ha FK para cashback_installations nem para payment_subscriptions:
-- cancelar/revogar o Cashback nao toca o plano principal, e o historico do
-- entitlement sobrevive a desinstalacao (trial nao reinicia ao reinstalar).
CREATE TABLE cashback_entitlements (
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    state VARCHAR(16) NOT NULL,
    plan VARCHAR(16) NULL,
    credit_limit BIGINT NULL,
    cycle_start DATETIME(6) NULL,
    cycle_end DATETIME(6) NULL,
    wallet_adjustments BOOLEAN NOT NULL DEFAULT FALSE,
    valid_from DATETIME(6) NOT NULL,
    valid_until DATETIME(6) NULL,
    trial_started_at DATETIME(6) NULL,
    revoked_at DATETIME(6) NULL,
    revocation_reason VARCHAR(32) NULL,
    source VARCHAR(32) NOT NULL,
    granted_generation BIGINT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (client_id, store_id),
    KEY idx_cashback_entitlement_expiry (client_id, state, valid_until),
    CHECK (state IN ('TRIAL', 'ACTIVE', 'COURTESY', 'REVOKED')),
    CHECK (plan IS NULL OR plan IN ('START', 'PRO', 'ESCALA')),
    CHECK (credit_limit IS NULL OR credit_limit >= 0),
    CHECK (valid_until IS NULL OR valid_until > valid_from),
    CHECK (cycle_start IS NULL OR cycle_end IS NULL OR cycle_end > cycle_start),
    CHECK (state <> 'REVOKED' OR revoked_at IS NOT NULL)
);

CREATE TABLE cashback_entitlement_events (
    id BIGINT NOT NULL AUTO_INCREMENT,
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    kind VARCHAR(32) NOT NULL,
    state VARCHAR(16) NOT NULL,
    valid_until DATETIME(6) NULL,
    source VARCHAR(32) NOT NULL,
    actor VARCHAR(128) NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_cashback_entitlement_event_store (client_id, store_id, recorded_at, id)
);

-- Migracao das lojas existentes (fail-safe documentado em
-- docs/cashback-entitlement.md): instalacao vigente vira cortesia legada
-- limitada a 90 dias a partir da aplicacao desta migracao, para nao derrubar
-- o piloto nem conceder gratuidade eterna. Instalacao ja revogada entra como
-- REVOKED e nao ganha acesso. Loja sem instalacao nao ganha linha: sem
-- entitlement, painel mostra paywall e a emissao fica bloqueada.
INSERT INTO cashback_entitlements
    (client_id, store_id, state, plan, credit_limit, cycle_start, cycle_end,
     wallet_adjustments, valid_from, valid_until, trial_started_at, revoked_at,
     revocation_reason, source, granted_generation, created_at, updated_at)
SELECT client_id, store_id,
       CASE WHEN revoked_at IS NULL THEN 'COURTESY' ELSE 'REVOKED' END,
       NULL, NULL, NULL, NULL, FALSE,
       installed_at,
       CASE WHEN revoked_at IS NULL THEN UTC_TIMESTAMP(6) + INTERVAL '90' DAY ELSE NULL END,
       NULL, revoked_at,
       CASE WHEN revoked_at IS NULL THEN NULL ELSE 'UNINSTALLED' END,
       'LEGACY_INSTALLATION', generation, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
FROM cashback_installations;

INSERT INTO cashback_entitlement_events
    (client_id, store_id, kind, state, valid_until, source, actor, recorded_at)
SELECT client_id, store_id, 'LEGACY_MIGRATION', state, valid_until, source,
       'flyway:V153', UTC_TIMESTAMP(6)
FROM cashback_entitlements;

-- Configuracao do lojista (decisao do Joao, 2026-12-31): pedido pago com
-- cashback gerar novo cashback e opcional, com padrao SIM. Sem linha nesta
-- tabela, vale o padrao; cada troca grava uma versao com vigencia, e a
-- concessao usa a versao vigente no pagamento do pedido.
CREATE TABLE cashback_earn_on_redemption_policies (
    client_id VARCHAR(19) NOT NULL,
    store_id BIGINT NOT NULL,
    effective_at DATETIME(6) NOT NULL,
    generation BIGINT NOT NULL,
    earn_on_redemption BOOLEAN NOT NULL,
    PRIMARY KEY (client_id, store_id, effective_at)
);
