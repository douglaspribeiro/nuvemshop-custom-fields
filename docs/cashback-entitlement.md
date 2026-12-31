# Cashback · Entitlement persistido (etapa 3a, sem billing)

O acesso ao Nuvem Cashback deixou de depender de configuração sintética por
loja/geração (`cashback.panel.test-subscriptions` / `test-cycles`, aposentadas
e ignoradas se ainda estiverem no ambiente). Quem concede é a tabela
`cashback_entitlements` (migração `V153`), com trilha em
`cashback_entitlement_events`.

> **Numeração Flyway (escolha de 2026-12-31):** a base RC-3.0.2 termina em
> `V150`; `V151` já está ocupada pela RC-3.2.0 (resgate no checkout) **e**
> pela RC-3.2.1-cashback-emails (conflito entre elas a resolver na
> integração), e `V152` pelo BAL-01 (RC-3.4.0-bal01). Esta etapa usa
> **`V153`**. Não aplicar a `V153` num banco antes de as `V151`/`V152`
> definitivas existirem nele: sem `out-of-order`, o Flyway recusa versão
> tardia menor. Na integração, se a ordem de merge mudar, renumerar esta
> migração (arquivo, referências em testes/docs e o actor `flyway:V153`)
> para a próxima versão livre **antes** de aplicar em qualquer banco.

## Modelo

- Chave `(client_id, store_id)`: o entitlement é **da loja, não da geração**.
  `granted_generation` é só registro da geração em que foi concedido.
  Reinstalar (`generation + 1`) não derruba nem reinicia o entitlement.
- Estados gravados: `TRIAL`, `ACTIVE`, `COURTESY`, `REVOKED`. Vencimento é
  derivado de `valid_until`: trial/cortesia/ativo vencido vira `EXPIRED`
  efetivo. Sem linha é `NONE`.
- Campos para o billing futuro (etapa 3b): `plan` (`START`/`PRO`/`ESCALA`),
  `credit_limit` e ciclo (`cycle_start`/`cycle_end`) que alimentam o
  dashboard e a franquia de emissão. Nenhum gateway cobra nesta etapa;
  `CashbackEntitlements.activate(...)` é o ponto que o billing vai chamar.
- Sem FK para `payment_subscriptions`: cancelar/revogar o Cashback não toca
  o plano principal, e vice-versa.
- `wallet_adjustments` habilita o ajuste nominal de carteira; as credenciais
  dos operadores continuam provisionadas por configuração, agora em
  `cashback.panel.operators.<storeId>.credentials.<operador>.digest` /
  `.valid-until` (só o resumo SHA-256), e só valem com entitlement ativo,
  ajustes habilitados e geração vigente.

## Gates (fail-closed)

- **Painel:** sessão da loja ou sessão própria + instalação vigente com
  leitura de pedidos + entitlement ativo. Instalada sem entitlement
  (nunca concedido, vencido ou revogado) vê **paywall** (estado distinto de
  acesso negado), inclusive no menu de apps. Sem instalação/sessão, negado
  sem expor dados da loja.
- **Emissão:** `CashbackLedger.grant` exige entitlement ativo **no instante
  do pagamento do pedido** e respeita `credit_limit` do ciclo quando
  configurado. A flag global `cashback.credits.enabled` sozinha não concede
  mais cashback grátis para toda instalação.
- **Resgate:** cotação/reserva novas exigem entitlement ativo. Baixa e
  liberação de reserva já existente, estorno e liberação/expiração de
  crédito já emitido **não** são bloqueados pelo vencimento — saldo vivo
  segue as regras de validade.
- Falha de banco na consulta do entitlement nega a operação (painel mostra
  erro temporário; emissão não acontece e o job pode ser reprocessado).

## Trial e desinstalação

- Primeira instalação abre trial único de `CASHBACK_TRIAL_DAYS` dias
  (padrão 14; `0` desliga a concessão automática e a loja nasce no paywall).
  Reinstalar nunca reinicia o trial, inclusive depois de vencido.
- `app/uninstalled` (webhook assinado, registrado pelo provisionador junto
  aos eventos de pedido) revoga instalação e entitlement na mesma transação.
  Reinstalar depois **não** restaura: é preciso nova concessão
  (cortesia/ativação). Instalações antigas só ganham a inscrição
  `app/uninstalled` na próxima reinstalação/provisionamento.
- Saldo e regras continuam escopados por geração: reinstalar preserva o
  acesso, mas créditos da geração anterior seguem invisíveis até a decisão
  de produto sobre restauração de saldo entre gerações.

## Migração das lojas existentes (fail-safe)

A `V153` migra quem já tinha instalação, sem conceder gratuidade eterna nem
derrubar o piloto:

- Instalação vigente → `COURTESY` com `source = LEGACY_INSTALLATION`,
  válida por **90 dias a partir da aplicação da migração**. É o prazo para
  decidir cortesia definitiva, trial ou cobrança (etapa 3b) e converter
  essas lojas; vencido o prazo sem conversão, elas caem no paywall e param
  de emitir — nenhum crédito novo nasce sem concessão explícita.
- Instalação já revogada → `REVOKED`, sem acesso.
- Loja sem instalação → nenhuma linha (paywall / sem emissão).
- Cada linha migrada gera evento `LEGACY_MIGRATION` em
  `cashback_entitlement_events`.

Antes de ligar `CASHBACK_PANEL_ENABLED`/`CASHBACK_CREDITS_ENABLED` num
ambiente, conferir as linhas legadas e o vencimento:

```sql
SELECT store_id, state, source, valid_until, granted_generation
FROM cashback_entitlements WHERE source = 'LEGACY_INSTALLATION';
```

## Concessão manual (sem billing)

Não há tela de concessão nesta etapa. Cortesia/ativação são feitas pelo
serviço (`grantCourtesy` / `activate` / `revoke` /
`setWalletAdjustments`, sempre com evento de auditoria) ou, em operação
assistida, por SQL equivalente registrando também o evento:

```sql
-- Exemplo fictício: cortesia de 30 dias para a loja 991 do app 721.
INSERT INTO cashback_entitlements
  (client_id, store_id, state, valid_from, valid_until, source,
   granted_generation, created_at, updated_at)
VALUES ('721', 991, 'COURTESY', UTC_TIMESTAMP(6),
        UTC_TIMESTAMP(6) + INTERVAL 30 DAY, 'MANUAL_COURTESY', NULL,
        UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
ON DUPLICATE KEY UPDATE state = 'COURTESY', valid_from = UTC_TIMESTAMP(6),
  valid_until = UTC_TIMESTAMP(6) + INTERVAL 30 DAY, revoked_at = NULL,
  revocation_reason = NULL, source = 'MANUAL_COURTESY',
  updated_at = UTC_TIMESTAMP(6);
INSERT INTO cashback_entitlement_events
  (client_id, store_id, kind, state, valid_until, source, actor, recorded_at)
SELECT client_id, store_id, 'COURTESY_GRANTED', state, valid_until, source,
       'ops:<responsavel>', UTC_TIMESTAMP(6)
FROM cashback_entitlements WHERE client_id = '721' AND store_id = 991;
```

## Rollback

Migração aditiva (duas tabelas novas; nada é apagado). Rollback é por flag
(`CASHBACK_PANEL_ENABLED=false`, `CASHBACK_CREDITS_ENABLED=false`) e, se
necessário, revogar entitlements — não dropar as tabelas nem restaurar a
configuração sintética, que o código não lê mais.

## Pedido pago com cashback gera novo cashback? (configuração do lojista)

Decisão do João (2026-12-31): é configuração do lojista no painel, com
padrão **sim**. A seção "Cashback sobre cashback" do painel grava versões em
`cashback_earn_on_redemption_policies` (mesma migração `V153`); sem linha,
vale sim. A concessão usa a versão vigente **no pagamento do pedido**:
ligada, concede normalmente sobre o valor dos produtos já com o desconto do
cashback usado; desligada, pedido com cupom de cashback não concede.
Atribuição de desconto desconhecida continua sem conceder nos dois casos.
